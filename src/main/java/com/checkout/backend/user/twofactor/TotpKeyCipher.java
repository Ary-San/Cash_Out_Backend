package com.checkout.backend.user.twofactor;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Cifra el secreto TOTP en la base (AES-256-GCM).
 *
 * Con una clave propia, TOTP_KEY, a proposito: TokenCipher (el de Gmail) cae en
 * JWT_SECRET si no hay otra, y aqui eso seria peligroso. Rotar el JWT es lo que se
 * hace cuando se sospecha una filtracion; si ademas cambiara la clave de estos
 * secretos, nadie con verificacion en dos pasos podria volver a entrar.
 *
 * Sin TOTP_KEY la funcion queda apagada: no se puede activar, y el estado lo dice.
 */
@Component
public class TotpKeyCipher {

    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;

    public TotpKeyCipher(@Value("${security.totp.key:}") String configured) {
        this.key = configured.isBlank() ? null
                : new SecretKeySpec(hmac(configured.getBytes(StandardCharsets.UTF_8)), "AES");
    }

    public boolean available() {
        return key != null;
    }

    String encrypt(byte[] secret) {
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, require(), new GCMParameterSpec(TAG_BITS, iv));
            byte[] sealed = cipher.doFinal(secret);
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + sealed.length).put(iv).put(sealed).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("No se pudo cifrar el secreto TOTP", e);
        }
    }

    byte[] decrypt(String encoded) {
        try {
            byte[] all = Base64.getDecoder().decode(encoded);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, require(), new GCMParameterSpec(TAG_BITS, all, 0, IV_BYTES));
            return cipher.doFinal(all, IV_BYTES, all.length - IV_BYTES);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("No se pudo descifrar el secreto TOTP", e);
        }
    }

    private SecretKeySpec require() {
        if (key == null) {
            throw new IllegalStateException("Falta TOTP_KEY: la verificacion en dos pasos no esta disponible.");
        }
        return key;
    }

    private static byte[] hmac(byte[] secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal("cash-out/totp-secret".getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

}
