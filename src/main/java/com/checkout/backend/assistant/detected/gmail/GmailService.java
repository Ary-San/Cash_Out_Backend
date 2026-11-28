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
import java.util.Base64;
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
                        IngestFingerprint fingerprints, @Value("${app.frontend-url}") String frontendUrl) {
        this.fingerprints = fingerprints;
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
    public record ScanResult(int read, int added) {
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
        return read(connection, since).added();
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
                // "Volver a revisar" mira todo de nuevo, tambien lo que la vez anterior no parecio un movimiento.
                notMovements.removeIf(key -> key.startsWith(user.getId() + ":"));
            }
            return read(connection, monthStart.atZone(clock.getZone()).toInstant());
        } catch (GmailClient.RateLimited e) {
            throw new TooManyRequestsException("Google limita cuántos correos se leen por minuto. Lo que ya leímos quedó en tu bandeja: "
                    + "vuelve a intentarlo en un minuto y seguimos desde ahí.");
        } finally {
            scanning.remove(user.getId());
        }
    }

    private ScanResult read(GmailConnection connection, Instant since) {
        String access;
        try {
            access = google.accessToken(cipher.decrypt(connection.getRefreshToken()));
        } catch (GmailClient.Revoked e) {
            connection.setStatus(GmailConnection.Status.EXPIRED);
            connections.save(connection);
            return new ScanResult(0, 0);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        int read = 0;
        int added = 0;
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
                if (notMovements.size() >= NOT_MOVEMENTS_MAX) {
                    notMovements.clear();
                }
                notMovements.add(seenKey);
                continue;
            }
            read++;
            var result = ingest.ingestFor(connection.getUserId(), new IngestRequest(Source.EMAIL, reading.get().text(), message.id(),
                    message.receivedAt().atOffset(ZoneOffset.UTC), reading.get().description()));
            if ("CREATED".equals(result.result()) || "MERGED".equals(result.result())) {
                added++;
            }
        }
        connection.setLastCheckedAt(now);
        connections.save(connection);
        return new ScanResult(read, added);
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
