package com.checkout.backend.assistant.detected.gmail;

import com.checkout.backend.assistant.detected.DetectedDtos.IngestRequest;
import com.checkout.backend.assistant.detected.DetectedMovement.Source;
import com.checkout.backend.assistant.detected.DetectedMovementRepository;
import com.checkout.backend.assistant.detected.IngestFingerprint;
import com.checkout.backend.assistant.detected.IngestService;
import com.checkout.backend.exceptions.ForbiddenException;
import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.exceptions.TooManyRequestsException;
import com.checkout.backend.security.JwtProperties;
import com.checkout.backend.user.model.User;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Conecta el Gmail de un usuario y lee, cada pocos minutos, solo los correos de los
 * remitentes de los bancos. Cada correo reconocido entra a la bandeja de detectados por el
 * mismo camino que el atajo de iPhone (IngestService), con el id del correo como externalId.
 */
@Service
public class GmailService {

    private static final Logger log = LoggerFactory.getLogger(GmailService.class);
    static final String SCOPE = "https://www.googleapis.com/auth/gmail.readonly";
    /** Cuanto vale el "state" del permiso: si el usuario tarda mas, vuelve a empezar. */
    private static final long STATE_SECONDS = 600;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final GmailProperties properties;
    private final GmailClient google;
    private final GmailConnectionRepository connections;
    private final TokenCipher cipher;
    private final IngestService ingest;
    private final DetectedMovementRepository detected;
    private final IngestFingerprint fingerprints;
    private final BankNoticeReader notices;
    private final ReceiptEnricher receipts;
    private final com.checkout.backend.assistant.classifier.MerchantService merchants;

    private com.checkout.backend.assistant.detected.AutoRegistration autoRegistration;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAutoRegistration(com.checkout.backend.assistant.detected.AutoRegistration autoRegistration) {
        this.autoRegistration = autoRegistration;
    }

    /** Lo que se averiguo despues: al aviso y, si ya se registro solo, al gasto. Sin el componente (pruebas), solo al aviso. */
    private void refine(com.checkout.backend.assistant.detected.DetectedMovement notice, String description, String category) {
        if (autoRegistration != null) {
            autoRegistration.refine(notice, description, category);
            return;
        }
        if (description != null) notice.setDescription(description);
        if (category != null) notice.setCategory(category);
    }
    private final com.checkout.backend.notification.center.NotificationService notifications;
    private final java.util.concurrent.Executor background;
    /** En las pruebas va en el mismo hilo (gmail.background=false). */
    @Value("${gmail.background:true}")
    private boolean inBackground = true;
    /** Correos ya bajados que no eran un movimiento (promociones, estados de cuenta): no se vuelven a pedir. */
    private final Set<String> notMovements = ConcurrentHashMap.newKeySet();
    /** Cuentas con una lectura del mes en curso: dos a la vez solo gastan el doble de cuota. */
    private final Set<Long> scanning = ConcurrentHashMap.newKeySet();
    private static final int NOT_MOVEMENTS_MAX = 50_000;
    private final GmailPendingGrants pending;
    private final GmailReturnTargets returnTargets;
    private final Clock clock;
    private final String frontendUrl;
    private final byte[] stateKey;

    public GmailService(GmailProperties properties, GmailClient google, GmailConnectionRepository connections,
                        TokenCipher cipher, IngestService ingest, DetectedMovementRepository detected,
                        GmailPendingGrants pending, GmailReturnTargets returnTargets, Clock clock, JwtProperties jwt,
                        IngestFingerprint fingerprints, BankNoticeReader notices, ReceiptEnricher receipts,
                        com.checkout.backend.notification.center.NotificationService notifications,
                        com.checkout.backend.assistant.classifier.MerchantService merchants,
                        @org.springframework.beans.factory.annotation.Qualifier("mailExecutor") java.util.concurrent.Executor background,
                        @Value("${app.frontend-url}") String frontendUrl) {
        this.notifications = notifications;
        this.merchants = merchants;
        this.background = background;
        this.fingerprints = fingerprints;
        this.notices = notices;
        this.receipts = receipts;
        this.pending = pending;
        this.returnTargets = returnTargets;
        this.properties = properties;
        this.google = google;
        this.connections = connections;
        this.cipher = cipher;
        this.ingest = ingest;
        this.detected = detected;
        this.clock = clock;
        this.frontendUrl = frontendUrl.endsWith("/") ? frontendUrl.substring(0, frontendUrl.length() - 1) : frontendUrl;
        this.stateKey = hmac(jwt.secret().getBytes(StandardCharsets.UTF_8), "cash-out/gmail-state");
    }

    public record Status(boolean available, boolean connected, String email, String status, LocalDateTime lastCheckedAt) {
    }

    /** Cuantos correos del banco se revisaron y cuantos movimientos nuevos entraron a la bandeja. */
    /** @param background seguimos con otros avisos y recibos en segundo plano (se avisa en la campanita) */
    public record ScanResult(int read, int added, boolean background) {
    }

    @Transactional(readOnly = true)
    public Status status(User user) {
        return connections.findByUserId(user.getId())
                .map(c -> new Status(properties.configured(), true, c.getEmail(), c.getStatus().name(), c.getLastCheckedAt()))
                .orElse(new Status(properties.configured(), false, null, null, null));
    }

    /** La direccion de Google para dar el permiso de solo lectura, con la vuelta a la web. */
    public String connectUrl(User user) {
        return connectUrl(user, null);
    }

    /**
     * Igual, pero si lo pide la app, la vuelta va a la app (validada en
     * GmailReturnTargets) y viaja firmada dentro del "state": Google la devuelve
     * tal cual y nadie la puede cambiar en el camino.
     */
    public String connectUrl(User user, String returnTo) {
        requireConfigured();
        String target = returnTargets.validate(returnTo);
        return "https://accounts.google.com/o/oauth2/v2/auth?response_type=code&access_type=offline&prompt=consent"
                + "&include_granted_scopes=true"
                + "&client_id=" + encode(properties.clientId())
                + "&redirect_uri=" + encode(properties.redirectUri())
                + "&scope=" + encode(SCOPE)
                + "&state=" + encode(state(user.getId(), target));
    }

    /**
     * Google vuelve aqui con el codigo. Devuelve a donde redirigir: Perfil, con un
     * ticket que la web confirma enseguida.
     *
     * No guarda nada todavia, y eso es justamente el punto. Esta peticion llega sin
     * sesion —Google redirige el navegador— asi que lo unico que dice de quien es
     * el permiso es el "state" firmado, y una direccion se puede compartir: quien
     * pedia conectar su propio Gmail podia mandarle esa direccion a otra persona y,
     * si ella aceptaba, quedarse con el permiso de leer su correo. El codigo queda
     * en espera (GmailPendingGrants) y la conexion se completa en {@link #confirm},
     * donde si hay una sesion con la que comparar.
     */
    public String callback(String code, String state, String error) {
        Optional<StateData> data = readState(state);
        // Sin un state valido no se sabe si lo pidio la app: el error vuelve a la web.
        String back = data.map(StateData::returnTo).orElse(null);
        String base = back != null ? back : frontendUrl + "/perfil";
        String join = base.contains("?") ? "&" : "?";
        if (error != null || code == null || data.isEmpty()) {
            return base + join + "gmail=" + (error != null ? "cancelado" : "error");
        }
        return base + join + "gmail=confirmar&ticket=" + encode(pending.remember(data.get().userId(), code));
    }

    /**
     * Completa la conexion: canjea el codigo que quedo esperando y guarda el
     * permiso cifrado.
     *
     * Comprueba lo que el callback no podia: que quien confirma es el mismo usuario
     * que pidio conectar. Si no coinciden, el codigo se descarta sin canjearlo y
     * caduca solo en Google, asi que del intento no queda ningun permiso.
     */
    @Transactional
    public Status confirm(User user, String ticket) {
        GmailPendingGrants.Pending waiting = pending.take(ticket)
                .orElseThrow(() -> new InvalidRequestException("La conexión con Gmail venció. Vuelve a conectarlo."));
        if (waiting.userId() != user.getId()) {
            log.warn("Un permiso de Gmail pedido por el usuario {} lo confirmo el usuario {}: se descarta.",
                    waiting.userId(), user.getId());
            throw new ForbiddenException("Ese permiso de Gmail se pidió desde otra cuenta.");
        }
        try {
            GmailClient.Grant grant = google.exchangeCode(waiting.code());
            GmailConnection connection = connections.findByUserId(user.getId()).orElseGet(GmailConnection::new);
            connection.setUserId(user.getId());
            connection.setEmail(grant.email());
            connection.setRefreshToken(cipher.encrypt(grant.refreshToken()));
            connection.setStatus(GmailConnection.Status.ACTIVE);
            // Se lee desde ahora; traer lo anterior del mes lo decide el usuario (scanMonth).
            connection.setLastCheckedAt(LocalDateTime.now(clock));
            connections.save(connection);
            return new Status(properties.configured(), true, connection.getEmail(), connection.getStatus().name(),
                    connection.getLastCheckedAt());
        } catch (RuntimeException e) {
            log.warn("No se pudo conectar Gmail: {}", e.getMessage());
            throw new InvalidRequestException("No pudimos conectar Gmail. Inténtalo de nuevo.");
        }
    }

    @Transactional
    public void disconnect(User user) {
        connections.findByUserId(user.getId()).ifPresent(c -> {
            google.revoke(cipher.decrypt(c.getRefreshToken()));
            connections.delete(c);
        });
    }

    /** Solo avisa a Google que suelte el permiso; quien llama borra la fila (al eliminar la cuenta). */
    @Transactional(readOnly = true)
    public void revokeAtGoogle(User user) {
        connections.findByUserId(user.getId()).ifPresent(c -> google.revoke(cipher.decrypt(c.getRefreshToken())));
    }

    /** Cada 5 minutos, para cada conexion activa, los correos nuevos de los bancos. */
    @Scheduled(fixedDelayString = "${gmail.poll-ms:300000}", initialDelayString = "${gmail.poll-delay-ms:60000}")
    public void pollAll() {
        if (!properties.configured() || properties.senders().isEmpty()) {
            return;
        }
        for (GmailConnection connection : connections.findByStatus(GmailConnection.Status.ACTIVE)) {
            try {
                poll(connection.getId());
            } catch (RuntimeException e) {
                log.warn("Lectura de Gmail fallida para la conexion {}: {}", connection.getId(), e.getMessage());
            }
        }
    }

    /**
     * Lee una conexion: devuelve cuantos correos entraron a la bandeja. Sin transaccion propia
     * a proposito: cada correo entra en la suya (IngestService) y la llamada a Google no deja
     * una conexion de la base esperando. Por eso la conexion se guarda a mano.
     */
    public int poll(long connectionId) {
        GmailConnection connection = connections.findById(connectionId).orElseThrow();
        LocalDateTime now = LocalDateTime.now(clock);
        Instant since = connection.getLastCheckedAt() == null
                ? now.atZone(clock.getZone()).toInstant()
                // Un minuto de solape: un correo que llego justo durante la lectura anterior no se pierde (y si se lee dos veces, la huella lo descarta).
                : connection.getLastCheckedAt().minusMinutes(1).atZone(clock.getZone()).toInstant();
        return read(connection, since, false).added();
    }

    /**
     * Lee todos los correos del banco desde el dia 1 del mes. Cada correo entra con su id como
     * externalId, asi que lo que ya esta en la bandeja (pendiente, confirmado o descartado) no se
     * repite. Con again=true, antes se borran los descartados del mes que vinieron por correo:
     * vuelven si el lector los reconoce, y lo confirmado no se toca.
     */
    public ScanResult scanMonth(User user, boolean again) {
        GmailConnection connection = connections.findByUserId(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Primero conecta tu Gmail."));
        if (connection.getStatus() != GmailConnection.Status.ACTIVE) {
            throw new InvalidRequestException("El permiso de Gmail venció: vuelve a conectar.");
        }
        if (!scanning.add(user.getId())) {
            throw new TooManyRequestsException("Ya estamos leyendo tus correos: espera a que termine.");
        }
        try {
            LocalDateTime monthStart = LocalDateTime.now(clock).toLocalDate().withDayOfMonth(1).atStartOfDay();
            if (again) {
                detected.deleteDiscardedSince(user.getId(), Source.EMAIL, monthStart);
                // Las constancias de pago de servicio que quedaron sin empresa vuelven a leerse (si siguen sin confirmar).
                detected.deletePendingGenericSince(user.getId(), Source.EMAIL, "Pago de servicio", monthStart);
                // "Volver a revisar" mira todo de nuevo, tambien lo que la vez anterior no parecio un movimiento.
                notMovements.removeIf(key -> key.startsWith(user.getId() + ":"));
            }
            return read(connection, monthStart.atZone(clock.getZone()).toInstant(), true);
        } catch (GmailClient.RateLimited e) {
            throw new TooManyRequestsException("Google limita cuántos correos se leen por minuto. Lo que ya leímos quedó en tu bandeja: "
                    + "vuelve a intentarlo en un minuto y seguimos desde ahí.");
        } finally {
            scanning.remove(user.getId());
        }
    }

    /**
     * Para buscar suscripciones: los correos que cumplen la busqueda, solo con remitente,
     * asunto, fecha y fragmento (nunca el correo entero, y nada se guarda). Hasta max.
     */
    /** Los remitentes de los bancos configurados (sus avisos de consumo prueban un cobro). */
    public java.util.List<String> bankSenders() {
        return properties.senders();
    }

    /**
     * Como searchMetadata, pero con el texto del correo (recortado por quien lo usa):
     * el monto y el "te cobramos" suelen estar en el cuerpo, no en el fragmento.
     */
    public java.util.List<GmailClient.Message> searchFull(User user, String query, int max) {
        return search(user, query, max, true);
    }

    public java.util.List<GmailClient.Message> searchMetadata(User user, String query, int max) {
        return search(user, query, max, false);
    }

    private java.util.List<GmailClient.Message> search(User user, String query, int max, boolean full) {
        requireConfigured();
        GmailConnection connection = connections.findByUserId(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Primero conecta tu Gmail."));
        if (connection.getStatus() != GmailConnection.Status.ACTIVE) {
            throw new InvalidRequestException("El permiso de Gmail venció: vuelve a conectar.");
        }
        String access;
        try {
            access = google.accessToken(cipher.decrypt(connection.getRefreshToken()));
        } catch (GmailClient.Revoked e) {
            connection.setStatus(GmailConnection.Status.EXPIRED);
            connections.save(connection);
            throw new InvalidRequestException("El permiso de Gmail venció: vuelve a conectar.");
        }
        java.util.List<String> ids;
        try {
            ids = google.search(access, query).stream().limit(max).toList();
        } catch (GmailClient.RateLimited e) {
            throw new TooManyRequestsException("Google limita cuántos correos se leen por minuto. Inténtalo en un minuto.");
        }
        // Uno por uno y sin apuro: Gmail tambien limita por segundo. Si igual corta, se
        // espera un poco y se reintenta una vez; si vuelve a cortar, se sigue con lo leido.
        java.util.List<GmailClient.Message> mails = new java.util.ArrayList<>();
        for (String id : ids) {
            GmailClient.Message mail = fetch(access, id, full);
            if (mail == null) {
                pause(PAUSE_AFTER_LIMIT_MS);
                mail = fetch(access, id, full);
            }
            if (mail == null) {
                break;
            }
            mails.add(mail);
            pause(PAUSE_BETWEEN_MS);
        }
        if (mails.isEmpty() && !ids.isEmpty()) {
            throw new TooManyRequestsException("Google limita cuántos correos se leen por minuto. Inténtalo en un minuto.");
        }
        return mails;
    }

    /** Recibos buscados por lectura: alcanza para el dia a dia y no dispara el costo. */
    private static final int MAX_ENRICHED = 30;

    /** Entre correo y correo (unos 12 por segundo, bajo el limite de Gmail). */
    private static final long PAUSE_BETWEEN_MS = 80;
    private static final long PAUSE_AFTER_LIMIT_MS = 3000;

    private GmailClient.Message fetch(String access, String id, boolean full) {
        try {
            return full ? google.message(access, id) : google.metadata(access, id);
        } catch (GmailClient.RateLimited e) {
            return null;
        }
    }

    /** Se puede apagar en las pruebas (gmail.pace=false). */
    @org.springframework.beans.factory.annotation.Value("${gmail.pace:true}")
    private boolean pace = true;

    private void pause(long ms) {
        if (!pace) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Lee los correos nuevos. Lo rapido (avisos con regla fija, como los del BCP) entra
     * al momento; lo lento (avisos de otros bancos que lee Claude y los recibos que dicen
     * que se compro) sigue en segundo plano y, si lo pidio la persona, avisa al terminar.
     */
    private ScanResult read(GmailConnection connection, Instant since, boolean askedByUser) {
        String access;
        try {
            access = google.accessToken(cipher.decrypt(connection.getRefreshToken()));
        } catch (GmailClient.Revoked e) {
            connection.setStatus(GmailConnection.Status.EXPIRED);
            connections.save(connection);
            return new ScanResult(0, 0, false);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        int read = 0;
        int added = 0;
        List<GmailClient.Message> forClaude = new ArrayList<>();
        List<Long> created = new ArrayList<>();
        java.util.Map<Long, GmailClient.Message> services = new java.util.LinkedHashMap<>();
        for (String id : google.search(access, query(since))) {
            // Lo que ya esta en la bandeja (o ya se vio que no era un movimiento) no se baja otra vez:
            // asi "volver a leer el mes" no gasta la cuota de Gmail en correos conocidos.
            String seenKey = connection.getUserId() + ":" + id;
            if (notMovements.contains(seenKey) || detected.findByUserIdAndSourceAndFingerprint(connection.getUserId(), Source.EMAIL,
                    fingerprints.ofNotice(connection.getUserId(), Source.EMAIL, id)).isPresent()) {
                continue;
            }
            GmailClient.Message message = google.message(access, id);
            Optional<BankEmailReader.Reading> reading = BankEmailReader.read(message.from(), message.subject(), message.text());
            if (reading.isEmpty()) {
                // Sin regla fija (otro banco u otro tipo de aviso): lo lee Claude despues, en segundo plano.
                forClaude.add(message);
                continue;
            }
            read++;
            var result = ingest.ingestFor(connection.getUserId(), new IngestRequest(Source.EMAIL, reading.get().text(), message.id(),
                    message.receivedAt().atOffset(ZoneOffset.UTC), reading.get().description()));
            if ("CREATED".equals(result.result()) || "MERGED".equals(result.result())) {
                added++;
            }
            if ("CREATED".equals(result.result())) {
                created.add(result.id());
                // La regla del BCP no siempre encuentra la empresa del pago de servicio: Claude la lee despues.
                if ("Pago de servicio".equals(reading.get().description())) services.put(result.id(), message);
            }
        }
        connection.setLastCheckedAt(now);
        connections.save(connection);
        boolean later = !forClaude.isEmpty() || !created.isEmpty();
        if (later) {
            long userId = connection.getUserId();
            Runnable rest = () -> finishLater(userId, access, forClaude, created, services, askedByUser);
            if (inBackground) background.execute(rest);
            else rest.run();
        }
        return new ScanResult(read, added, later && claudeAvailable());
    }

    /**
     * La parte lenta: los avisos sin regla (los lee Claude y se verifican contra el
     * correo) y los recibos de los consumos nuevos, para saber que se compro.
     */
    private void finishLater(long userId, String access, List<GmailClient.Message> forClaude, List<Long> created,
                             java.util.Map<Long, GmailClient.Message> services, boolean askedByUser) {
        int extra = 0;
        int enriched = 0;
        List<Long> all = new ArrayList<>(created);
        try {
            // Pagos de servicio: que empresa y que se pago ("Pago de Luz Del Sur · recibo de luz"), y su categoria.
            for (var entry : services.entrySet()) {
                Optional<BankNoticeReader.Service> service = notices.service(userId, entry.getValue());
                if (service.isEmpty()) continue;
                detected.findById(entry.getKey()).filter(com.checkout.backend.assistant.detected.AutoRegistration::refinable)
                        .ifPresent(d -> {
                            String category = merchants.resolve(userId, service.get().company()).map(m -> m.category().name())
                                    .orElse(com.checkout.backend.savings.expense.model.ExpenseCategory.SERVICES.name());
                            // Al aviso y, si ya se registro solo, al gasto (si la persona no lo cambio).
                            refine(d, service.get().description(), category);
                            detected.save(d);
                        });
                enriched++;
                all.remove(entry.getKey());
            }
            for (GmailClient.Message message : forClaude) {
                Optional<BankEmailReader.Reading> reading = notices.read(userId, message);
                if (reading.isEmpty()) {
                    if (notMovements.size() >= NOT_MOVEMENTS_MAX) notMovements.clear();
                    notMovements.add(userId + ":" + message.id());
                    continue;
                }
                var result = ingest.ingestFor(userId, new IngestRequest(Source.EMAIL, reading.get().text(), message.id(),
                        message.receivedAt().atOffset(ZoneOffset.UTC), reading.get().description()));
                if ("CREATED".equals(result.result())) {
                    extra++;
                    all.add(result.id());
                }
            }
            for (Long id : all.subList(0, Math.min(all.size(), MAX_ENRICHED))) {
                if (receipts.enrich(userId, access, id, properties.senders())) enriched++;
            }
        } catch (RuntimeException e) {
            log.warn("No se termino de leer los correos en segundo plano: {}", e.getMessage());
        }
        if (askedByUser && (extra > 0 || enriched > 0)) {
            String body = (extra > 0 ? (extra == 1 ? "Llegó 1 movimiento más" : "Llegaron " + extra + " movimientos más") + " de otros avisos. " : "")
                    + (enriched > 0 ? "Completamos " + enriched + (enriched == 1 ? " descripción" : " descripciones") + " con lo que compraste." : "");
            try {
                notifications.notify(userId, com.checkout.backend.notification.center.Notification.Type.GENERAL,
                        "Terminamos de leer tus correos", body.strip(), "/movimientos", null);
            } catch (RuntimeException e) {
                log.warn("No se pudo avisar el fin de la lectura: {}", e.getMessage());
            }
        }
    }

    private boolean claudeAvailable() {
        return receipts.available();
    }

    /** Solo los remitentes de los bancos, y solo lo posterior a la ultima lectura. */
    String query(Instant since) {
        String from = properties.senders().stream().collect(Collectors.joining(" OR ", "from:(", ")"));
        return from + " after:" + since.getEpochSecond();
    }

    /** Lo usan las pruebas: entre una y otra los ids de usuario se repiten. */
    void forgetSeen() {
        notMovements.clear();
    }

    private void requireConfigured() {
        if (!properties.configured()) {
            throw new GmailUnavailableException();
        }
    }

    /** De quien es el permiso y, si lo pidio la app, a donde vuelve. */
    record StateData(long userId, String returnTo) {
    }

    /**
     * "userId.vence.azar[.vuelta].firma": Google lo devuelve tal cual y prueba que el
     * permiso lo pidio ese usuario. La vuelta de la app va en base64 (lleva puntos).
     */
    private String state(long userId, String returnTo) {
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        String body = userId + "." + (Instant.now(clock).getEpochSecond() + STATE_SECONDS) + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(nonce)
                + (returnTo == null ? "" : "." + Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(returnTo.getBytes(StandardCharsets.UTF_8)));
        return body + "." + sign(body);
    }

    Optional<Long> userFromState(String state) {
        return readState(state).map(StateData::userId);
    }

    Optional<StateData> readState(String state) {
        if (state == null) return Optional.empty();
        int cut = state.lastIndexOf('.');
        if (cut < 0) return Optional.empty();
        String body = state.substring(0, cut);
        if (!MessageDigest.isEqual(sign(body).getBytes(StandardCharsets.UTF_8), state.substring(cut + 1).getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }
        String[] parts = body.split("\\.");
        try {
            if ((parts.length != 3 && parts.length != 4) || Long.parseLong(parts[1]) < Instant.now(clock).getEpochSecond()) {
                return Optional.empty();
            }
            String returnTo = parts.length == 4
                    ? new String(Base64.getUrlDecoder().decode(parts[3]), StandardCharsets.UTF_8) : null;
            return Optional.of(new StateData(Long.parseLong(parts[0]), returnTo));
        } catch (IllegalArgumentException e) {
            // Un numero o un base64 roto: el state no sirve.
            return Optional.empty();
        }
    }

    private String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(stateKey, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] hmac(byte[] secret, String label) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(label.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
