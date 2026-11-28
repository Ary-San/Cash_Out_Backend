package com.checkout.backend.assistant.service;

import com.checkout.backend.assistant.classifier.Classification;
import com.checkout.backend.assistant.classifier.Classification.Kind;
import com.checkout.backend.assistant.classifier.ClassificationInput;
import com.checkout.backend.assistant.classifier.ClassificationService;
import com.checkout.backend.assistant.dto.Draft;
import com.checkout.backend.assistant.dto.DraftRequest;
import com.checkout.backend.assistant.dto.DraftsResponse;
import com.checkout.backend.assistant.classifier.UserRuleClassifier;
import com.checkout.backend.assistant.parser.LlmMovementParser;
import com.checkout.backend.assistant.parser.LlmMovementParser.Reading;
import com.checkout.backend.assistant.parser.MovementTextParser;
import com.checkout.backend.assistant.parser.ParsedMovement;
import com.checkout.backend.assistant.parser.ParsedMovement.Hint;
import com.checkout.backend.assistant.receipt.ReceiptFingerprint;
import com.checkout.backend.assistant.receipt.ScannedReceipt;
import com.checkout.backend.assistant.receipt.ScannedReceiptRepository;
import com.checkout.backend.assistant.receipt.SunatQrParser;
import com.checkout.backend.assistant.receipt.SunatReceipt;
import com.checkout.backend.assistant.receipt.SunatReceipt.DocumentType;
import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.savings.exchange.ExchangeRateService;
import com.checkout.backend.user.model.User;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Convierte un mensaje o el QR de una boleta en tarjetas para confirmar: el
 * parser saca montos y fechas, el clasificador sugiere tipo y categoria, y una
 * boleta ya registrada se avisa. No guarda nada: eso pasa al confirmar.
 *
 * Un mensaje lo lee primero Claude Haiku (monto, fecha, tipo y categoria en una
 * llamada); si no esta disponible, o no encontro nada, lo lee el parser de
 * reglas como siempre. Las reglas que el usuario enseno ganan a Claude.
 *
 * Ni el mensaje ni el QR se registran en el log: pueden decir donde compra el
 * usuario y en que gasta.
 */
@Service
public class AssistantService {

    private static final Map<DocumentType, String> DOCUMENT_NAMES = Map.of(
            DocumentType.INVOICE, "Factura",
            DocumentType.RECEIPT, "Boleta",
            DocumentType.CREDIT_NOTE, "Nota de crédito",
            DocumentType.DEBIT_NOTE, "Nota de débito",
            DocumentType.UTILITY_BILL, "Recibo");

    /** Cuantas reglas del usuario se le cuentan a Claude: alcanza y no infla cada llamada. */
    private static final int MAX_PREFERENCES = 40;

    private final MovementTextParser textParser;
    private final LlmMovementParser llmParser;
    private final UserRuleClassifier userRules;
    private final SunatQrParser qrParser;
    private final ClassificationService classifier;
    private final ReceiptFingerprint fingerprints;
    private final ScannedReceiptRepository scannedReceipts;
    private final ExchangeRateService exchange;

    public AssistantService(MovementTextParser textParser, LlmMovementParser llmParser, UserRuleClassifier userRules,
                            SunatQrParser qrParser, ClassificationService classifier,
                            ReceiptFingerprint fingerprints, ScannedReceiptRepository scannedReceipts,
                            ExchangeRateService exchange) {
        this.textParser = textParser;
        this.llmParser = llmParser;
        this.userRules = userRules;
        this.qrParser = qrParser;
        this.classifier = classifier;
        this.fingerprints = fingerprints;
        this.scannedReceipts = scannedReceipts;
        this.exchange = exchange;
    }

    /**
     * Sin transaccion propia a proposito: la llamada a Claude puede tardar unos
     * segundos y no debe tener tomada una conexion de la base mientras tanto.
     * Cada consulta (reglas, boletas) abre la suya.
     */
    public DraftsResponse drafts(User user, DraftRequest request) {
        boolean hasText = request.text() != null && !request.text().isBlank();
        boolean hasQr = request.qr() != null && !request.qr().isBlank();
        if (hasText == hasQr) {
            throw new InvalidRequestException("Manda un mensaje o el texto del QR de una boleta, uno de los dos.");
        }
        if (hasQr) {
            return new DraftsResponse(List.of(fromReceipt(user, qrParser.parse(request.qr()))));
        }
        Optional<List<Reading>> read = llmParser.parse(user.getId(), request.text(),
                userRules.preferences(user.getId(), MAX_PREFERENCES));
        if (read.isPresent() && !read.get().isEmpty()) {
            return new DraftsResponse(read.get().stream().map(reading -> fromReading(user, reading)).toList());
        }
        return new DraftsResponse(textParser.parse(request.text()).stream()
                .map(movement -> fromText(user, movement))
                .toList());
    }

    /**
     * Lo que leyo Claude, salvo que el usuario ya haya clasificado exactamente
     * esa descripcion: eso es certeza y gana. Las reglas parciales ya le
     * llegaron a Claude como preferencias.
     */
    private Draft fromReading(User user, Reading reading) {
        ParsedMovement movement = reading.movement();
        Classification suggestion = userRules
                .exact(new ClassificationInput(user.getId(), movement.description(), movement.hint(), null, null))
                .orElseGet(() -> new Classification(reading.kind(), reading.category(), reading.confidence(), List.of(),
                        Classification.Source.CLAUDE));
        List<String> warnings = movement.warnings().stream().map(Enum::name).toList();
        return draft(suggestion, suggestion.kind(), movement, warnings, null, null, null);
    }

    /**
     * La foto de una boleta sin QR, un voucher o una captura de Yape: la lee Claude y
     * salen las mismas tarjetas que con una frase, para revisar antes de guardar.
     * La imagen no se guarda. Solo JPEG, PNG o WEBP (se reconoce por su contenido).
     */
    public DraftsResponse photo(User user, byte[] image) {
        if (image == null || image.length == 0) {
            throw new InvalidRequestException("Falta la foto.");
        }
        if (image.length > MAX_PHOTO_BYTES) {
            throw new InvalidRequestException("La foto pesa demasiado: hasta 5 MB.");
        }
        String mediaType = imageType(image);
        if (mediaType == null) {
            throw new InvalidRequestException("La foto tiene que ser JPG, PNG o WEBP.");
        }
        List<Reading> readings;
        try {
            readings = llmParser.parsePhoto(user.getId(), image, mediaType);
        } catch (LlmMovementParser.PhotoUnavailable e) {
            if (e.quota()) throw new com.checkout.backend.exceptions.TooManyRequestsException(e.getMessage());
            throw new com.checkout.backend.ai.AiUnavailableException(e.getMessage());
        }
        return new DraftsResponse(readings.stream().map(reading -> {
            Draft draft = fromReading(user, cleaned(reading));
            List<String> warnings = new ArrayList<>(draft.warnings());
            warnings.add("FROM_PHOTO");
            return new Draft(draft.kind(), draft.description(), draft.amount(), draft.currency(), draft.date(), draft.paymentMethod(),
                    draft.category(), draft.confidence(), draft.alternatives(), draft.source(), warnings, draft.ruc(), draft.receiptRef(),
                    draft.alreadyRegisteredAt(), draft.amountPen(), draft.exchangeRate(), draft.rateDate());
        }).toList());
    }

    /** Lo que se leyo de la imagen es texto de terceros: sin enlaces ni correos. */
    private static Reading cleaned(Reading reading) {
        ParsedMovement m = reading.movement();
        String description = m.description() == null ? null : com.checkout.backend.ai.assistant.UntrustedText.clean(m.description(), 255);
        return new Reading(new ParsedMovement(description == null || description.isBlank() ? null : description, m.amount(), m.currency(),
                m.date(), m.paymentMethod(), m.hint(), m.warnings()), reading.kind(), reading.category(), reading.confidence());
    }

    private static final int MAX_PHOTO_BYTES = 5 * 1024 * 1024;

    /** El tipo por los primeros bytes: el nombre o el Content-Type del archivo se pueden falsear. */
    static String imageType(byte[] b) {
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    private Draft fromText(User user, ParsedMovement movement) {
        Classification suggestion = classifier.classify(
                new ClassificationInput(user.getId(), movement.description(), movement.hint(), null, null));
        List<String> warnings = movement.warnings().stream().map(Enum::name).toList();
        return draft(suggestion, suggestion.kind(), movement, warnings, null, null, null);
    }

    /**
     * La boleta trae monto y fecha exactos, pero no el nombre del comercio: la
     * descripcion queda como "Boleta B001-12345" hasta que el usuario la cambie
     * o haya una regla para ese RUC. Una nota de credito devuelve plata, asi que
     * es un ingreso aunque la regla del comercio diga gasto.
     */
    private Draft fromReceipt(User user, SunatReceipt receipt) {
        boolean credit = receipt.type() == DocumentType.CREDIT_NOTE;
        Classification suggestion = classifier.classify(new ClassificationInput(user.getId(), null,
                credit ? Hint.INCOME : Hint.EXPENSE, null, receipt.ruc()));
        Kind kind = credit ? Kind.INCOME : suggestion.kind();

        String fingerprint = fingerprints.of(user.getId(), receipt);
        LocalDateTime registeredAt = scannedReceipts.findByUserIdAndFingerprint(user.getId(), fingerprint)
                .map(ScannedReceipt::getCreatedAt)
                .orElse(null);
        List<String> warnings = new ArrayList<>();
        if (credit) {
            warnings.add("CREDIT_NOTE");
        }
        if (registeredAt != null) {
            warnings.add("DUPLICATE_RECEIPT");
        }

        String description = DOCUMENT_NAMES.get(receipt.type()) + " " + receipt.series() + "-"
                + Long.parseLong(receipt.number());
        ParsedMovement movement = new ParsedMovement(description, receipt.total(), ParsedMovement.Currency.PEN,
                receipt.issueDate(), null, null, List.of());
        return draft(suggestion, kind, movement, warnings, receipt.ruc(), fingerprint, registeredAt);
    }

    private Draft draft(Classification suggestion, Kind kind, ParsedMovement movement, List<String> warnings,
                               String ruc, String receiptRef, LocalDateTime registeredAt) {
        boolean income = kind == Kind.INCOME;
        // En dolares: el equivalente en soles con el tipo del BCRP del dia del gasto (la app guarda soles).
        ExchangeRateService.Rate inSoles = movement.currency() == ParsedMovement.Currency.USD && movement.amount() != null
                ? exchange.usdPen(movement.date() == null ? LocalDate.now() : movement.date()).orElse(null)
                : null;
        List<Draft.Option> alternatives = income ? List.of() : suggestion.alternatives().stream()
                .map(option -> new Draft.Option(option.category().name(), round(option.probability())))
                .toList();
        return new Draft(kind.name(), movement.description(), movement.amount(), movement.currency().name(), movement.date(),
                movement.paymentMethod() == null ? null : movement.paymentMethod().name(),
                income || suggestion.category() == null ? null : suggestion.category().name(),
                round(suggestion.confidence()), alternatives, suggestion.source().name(), warnings, ruc, receiptRef,
                registeredAt, inSoles == null ? null : inSoles.toSoles(movement.amount()),
                inSoles == null ? null : inSoles.usdPen(), inSoles == null ? null : inSoles.date());
    }

    private static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }

}
