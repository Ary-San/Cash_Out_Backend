package com.checkout.backend.assistant.detected;

import com.checkout.backend.assistant.classifier.Classification;
import com.checkout.backend.assistant.classifier.Classification.Kind;
import com.checkout.backend.assistant.classifier.ClassificationInput;
import com.checkout.backend.assistant.classifier.ClassificationService;
import com.checkout.backend.assistant.detected.DetectedDtos.IngestRequest;
import com.checkout.backend.assistant.detected.DetectedDtos.IngestResponse;
import com.checkout.backend.assistant.detected.DetectedMovement.Status;
import com.checkout.backend.assistant.parser.MovementTextParser;
import com.checkout.backend.assistant.parser.ParsedMovement;
import com.checkout.backend.exceptions.ForbiddenException;
import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.exceptions.UnauthenticatedException;
import com.checkout.backend.assistant.parser.ParsedMovement.Currency;
import com.checkout.backend.savings.exchange.ExchangeRateService;
import com.checkout.backend.savings.expense.repository.ExpenseRepository;
import com.checkout.backend.savings.income.repository.IncomeRepository;
import com.checkout.backend.savings.repository.SavingsRepository;
import com.checkout.backend.user.model.Role;
import com.checkout.backend.user.model.User;
import com.checkout.backend.user.model.UserStatus;
import com.checkout.backend.user.repository.UserRepository;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Recibe los avisos de pago que llegan solos y los registra como gasto o ingreso
 * ({@link AutoRegistration}); lo que podria duplicar algo queda en la bandeja para revisar.
 *
 * Contra duplicados, tres capas (de la mas segura a la mas dificil):
 * 1. El mismo aviso repetido por la misma fuente: misma huella, se ignora en silencio.
 * 2. El mismo pago por dos fuentes: mismo monto al centimo, horas cercanas y comercio
 *    compatible. Si hay un solo candidato, se une a el; si hay varios, se pregunta.
 * 3. Contra lo registrado a mano: mismo monto el mismo dia, se avisa y decide el usuario.
 */
@Service
public class IngestService {

    /** Ventana para considerar que dos avisos son el mismo pago; ajustable con ejemplos reales. */
    static final Duration PAIR_WINDOW = Duration.ofMinutes(15);
    private static final int MAX_DESCRIPTION = 255;

    private final IngestTokenRepository tokens;
    private final UserRepository users;
    private final DetectedMovementRepository detected;
    private final IngestFingerprint fingerprints;
    private final MovementTextParser parser;
    private final ClassificationService classifier;
    private final ExpenseRepository expenses;
    private final IncomeRepository incomes;
    private final SavingsRepository savings;
    private final ExchangeRateService exchange;
    private final com.checkout.backend.assistant.classifier.MerchantService merchants;
    private final Clock clock;
    private AutoRegistration autoRegistration;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAutoRegistration(AutoRegistration autoRegistration) {
        this.autoRegistration = autoRegistration;
    }

    public IngestService(IngestTokenRepository tokens, UserRepository users, DetectedMovementRepository detected,
                         IngestFingerprint fingerprints, MovementTextParser parser, ClassificationService classifier,
                         ExpenseRepository expenses, IncomeRepository incomes, SavingsRepository savings,
                         ExchangeRateService exchange, com.checkout.backend.assistant.classifier.MerchantService merchants,
                         Clock clock) {
        this.merchants = merchants;
        this.tokens = tokens;
        this.users = users;
        this.detected = detected;
        this.fingerprints = fingerprints;
        this.parser = parser;
        this.classifier = classifier;
        this.expenses = expenses;
        this.incomes = incomes;
        this.savings = savings;
        this.exchange = exchange;
        this.clock = clock;
    }

    @Transactional
    public IngestResponse ingest(String rawToken, IngestRequest request) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new UnauthenticatedException("Falta el token de Cash-Out.");
        }
        IngestToken token = tokens.findByTokenHashForUpdate(IngestFingerprint.ofToken(rawToken.strip()))
                .orElseThrow(() -> new UnauthenticatedException("El token de Cash-Out no es válido o fue revocado."));
        token.setLastUsedAt(LocalDateTime.now(clock));
        return ingestFor(token.getUserId(), request);
    }

    /**
     * Para las fuentes que ya saben de quien es el aviso (la lectura de Gmail). Bloquea el ahorro
     * del usuario, igual que un gasto: dos avisos del mismo pago que llegan a la vez por el atajo y
     * por el correo se emparejan uno despues del otro y no crean dos movimientos.
     */
    @Transactional
    public IngestResponse ingestFor(long userId, IngestRequest request) {
        requireCanRecord(userId);
        savings.findByUserIdForUpdate(userId);

        // Capa 1: el mismo aviso otra vez.
        String fingerprint = fingerprints.ofNotice(userId, request.source(), request.externalId());
        var repeated = detected.findByUserIdAndSourceAndFingerprint(userId, request.source(), fingerprint);
        if (repeated.isPresent()) {
            return new IngestResponse(repeated.get().getId(), "DUPLICATE");
        }

        ParsedMovement movement = parser.parse(request.text()).stream()
                .filter(m -> m.amount() != null)
                .findFirst()
                .orElseGet(() -> parser.parse(request.text()).stream().findFirst()
                        .orElseThrow(() -> new InvalidRequestException("No encontramos un pago en ese aviso.")));
        // Si quien manda el aviso ya leyo el comercio (el lector de correos), ese manda sobre el parser.
        String description = request.description() == null || request.description().isBlank()
                ? movement.description() : request.description().strip();
        // El comercio del aviso va tambien como comercio: asi se identifica el negocio y no se adivina por palabras.
        Classification suggestion = classifier.classify(
                new ClassificationInput(userId, description, movement.hint(), description, null));
        // Lo que se muestra: "Listo (minimarket)" en vez de "LISTO UTEC", si se sabe que negocio es.
        boolean described = description != null && (description.startsWith("Pago de ") || description.startsWith("Transferencia"));
        String shown = suggestion.kind() == com.checkout.backend.assistant.classifier.Classification.Kind.EXPENSE && description != null && !described
                ? merchants.known(description).map(com.checkout.backend.assistant.classifier.MerchantService.Resolved::display).orElse(description)
                : description;
        LocalDateTime occurredAt = request.occurredAt() == null
                ? LocalDateTime.now(clock)
                : request.occurredAt().atZoneSameInstant(clock.getZone()).toLocalDateTime();

        DetectedMovement notice = new DetectedMovement();
        notice.setUserId(userId);
        notice.setSource(request.source());
        notice.setFingerprint(fingerprint);
        notice.setKind(suggestion.kind().name());
        notice.setDescription(trim(shown));
        notice.setAmount(movement.amount());
        notice.setCurrency(movement.currency().name());
        if (movement.currency() == Currency.USD && movement.amount() != null) {
            // En soles con el tipo oficial del BCRP de ese dia; si no hay ninguno, queda en dolares y se convierte a mano.
            exchange.usdPen(occurredAt.toLocalDate()).ifPresent(rate -> {
                notice.setAmountPen(rate.toSoles(movement.amount()));
                notice.setExchangeRate(rate.usdPen());
                notice.setRateDate(rate.date());
            });
        }
        notice.setOccurredAt(occurredAt);
        notice.setPaymentMethod(movement.paymentMethod() == null ? null : movement.paymentMethod().name());
        notice.setCategory(suggestion.kind() == Kind.INCOME || suggestion.category() == null
                ? null : suggestion.category().name());
        notice.setConfidence(Math.round(suggestion.confidence() * 100) / 100.0);
        notice.setStatus(Status.PENDING);
        List<String> warnings = new ArrayList<>(movement.warnings().stream().map(Enum::name).toList());

        if (movement.amount() != null) {
            // Capa 2: el mismo pago por otra fuente.
            List<DetectedMovement> candidates = detected.findPairCandidates(userId, request.source(), movement.amount(),
                            occurredAt.minus(PAIR_WINDOW), occurredAt.plus(PAIR_WINDOW)).stream()
                    .filter(c -> compatible(c.getDescription(), description))
                    .toList();
            if (candidates.size() == 1) {
                DetectedMovement first = candidates.getFirst();
                first.setAlsoFrom(request.source());
                notice.setStatus(Status.MERGED);
                notice.setMergedIntoId(first.getId());
                notice.setWarnings(String.join(",", warnings));
                return new IngestResponse(detected.save(notice).getId(), "MERGED");
            }
            if (candidates.size() > 1) {
                warnings.add("POSSIBLE_SAME_PAYMENT");
            }
            // Capa 3: lo que el usuario ya registro a mano ese dia.
            // Lo registrado esta en soles: un aviso en dolares se compara por su equivalente.
            BigDecimal inSoles = notice.getAmountPen() != null ? notice.getAmountPen() : movement.amount();
            boolean manual = suggestion.kind() == Kind.INCOME
                    ? incomes.existsByUserIdAndAmountAndDate(userId, inSoles, occurredAt.toLocalDate())
                    : expenses.existsByUserIdAndAmountAndDate(userId, inSoles, occurredAt.toLocalDate());
            if (manual) {
                warnings.add("POSSIBLE_MANUAL_DUPLICATE");
            }
        }
        notice.setWarnings(warnings.isEmpty() ? null : String.join(",", warnings));
        DetectedMovement saved = detected.save(notice);
        // Se registra solo como gasto o ingreso; la persona lo edita o elimina si hace falta.
        if (autoRegistration != null) autoRegistration.register(saved);
        return new IngestResponse(saved.getId(), "CREATED");
    }

    /**
     * Comercio compatible: si a uno le falta, no se puede descartar; si los dos lo traen, tienen
     * que compartir alguna palabra ("TOTTUS LA MOLINA" y "Tottus").
     */
    static boolean compatible(String a, String b) {
        Set<String> left = words(a);
        Set<String> right = words(b);
        if (left.isEmpty() || right.isEmpty()) {
            return true;
        }
        return left.stream().anyMatch(right::contains);
    }

    private static Set<String> words(String text) {
        if (text == null) {
            return Set.of();
        }
        String plain = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
        return Arrays.stream(plain.split("[^a-z0-9]+"))
                .filter(w -> w.length() >= 3)
                .collect(Collectors.toSet());
    }

    /**
     * Una cuenta bloqueada o dada de baja no registra nada, ni por el atajo del
     * telefono ni por el correo.
     *
     * Va aqui, y no en el controller, porque estos avisos no llegan con una sesion
     * que la seguridad por ruta pueda revisar: el atajo trae un token personal y la
     * lectura de Gmail corre sola en el servidor. Las dos cosas siguen existiendo
     * despues de bloquear una cuenta, asi que sin esta comprobacion serian dos
     * puertas que nadie se acordo de cerrar.
     */
    private void requireCanRecord(long userId) {
        User user = users.findById(userId)
                .orElseThrow(() -> new UnauthenticatedException("Esta cuenta ya no existe."));
        if (user.getStatus() != UserStatus.ACTIVE || user.getRoles().contains(Role.GUEST)) {
            throw new ForbiddenException("Esta cuenta no puede registrar movimientos.");
        }
    }

    private static String trim(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String clean = text.strip();
        return clean.length() > MAX_DESCRIPTION ? clean.substring(0, MAX_DESCRIPTION) : clean;
    }
}
