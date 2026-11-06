package com.checkout.backend.assistant.detected;

import com.checkout.backend.security.JwtProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Huellas del registro automatico.
 *
 * La del aviso es HMAC-SHA256 del usuario, la fuente y el id que trae la fuente (id del
 * correo, id que genera el atajo en cada ejecucion): asi el id original no queda en la base
 * y la misma ejecucion repetida se reconoce. La clave sale de INGEST_HASH_KEY o, si no esta,
 * se deriva de JWT_SECRET, igual que la de las boletas.
 *
 * La del token es un SHA-256 simple: el token ya es aleatorio y largo, no se puede adivinar
 * probando, y se busca por esa huella en cada aviso.
 */
@Component
public class IngestFingerprint {

    private static final String ALGORITHM = "HmacSHA256";

    private final SecretKeySpec key;

    public IngestFingerprint(@Value("${assistant.ingest-key:}") String configured, JwtProperties jwt) {
        byte[] material = configured.isBlank()
                ? hmac(jwt.secret().getBytes(StandardCharsets.UTF_8), "cash-out/ingest-fingerprint")
                : configured.getBytes(StandardCharsets.UTF_8);
        this.key = new SecretKeySpec(material, ALGORITHM);
    }

    public String ofNotice(long userId, DetectedMovement.Source source, String externalId) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            return HexFormat.of().formatHex(mac.doFinal((userId + "|" + source + "|" + externalId.strip())
                    .getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 no esta disponible en esta JVM", e);
        }
    }

    public static String ofToken(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 no esta disponible en esta JVM", e);
        }
    }

    private static byte[] hmac(byte[] secret, String label) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret, ALGORITHM));
            return mac.doFinal(label.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 no esta disponible en esta JVM", e);
        }
    }
}
