package com.checkout.backend.whatsapp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * La firma X-Twilio-Signature: HMAC-SHA1, con el Auth Token de la cuenta, de la
 * URL que Twilio llamo seguida de cada parametro del formulario (ordenados por
 * nombre, nombre y valor pegados), en base64.
 *
 * Sin esta validacion cualquiera podria hacerse pasar por Twilio y anotar
 * gastos en la cuenta de otro con solo saber su numero.
 */
final class TwilioSignature {

    private TwilioSignature() {
    }

    static String sign(String authToken, String url, Map<String, String> params) {
        StringBuilder data = new StringBuilder(url);
        new TreeMap<>(params).forEach((key, value) -> data.append(key).append(value));
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(authToken.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(data.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("No se pudo calcular la firma de Twilio.", e);
        }
    }

    /** Comparacion en tiempo constante: no deja adivinar la firma por cuanto tarda en fallar. */
    static boolean valid(String authToken, String url, Map<String, String> params, String signature) {
        if (signature == null || signature.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(sign(authToken, url, params).getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8));
    }

}
