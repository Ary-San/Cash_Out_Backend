package com.checkout.backend.user.twofactor;

import com.checkout.backend.user.model.User;
import com.checkout.backend.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Comprueba los codigos de la verificacion en dos pasos: el de la app autenticadora
 * (6 digitos) o uno de recuperacion (XXXXX-XXXXX), y maneja estos ultimos.
 *
 * Es la pieza de abajo, sin dependencias de servicios: la usan el login (el
 * desafio), la reautenticacion (eliminar la cuenta, cambiar la contrasena) y la
 * activacion. Asi ninguna depende de las otras.
 */
@Component
public class TwoFactorCodes {

    static final int RECOVERY_CODES = 10;
    /** Sin 0/O ni 1/I/L: se copian a mano de un papel. */
    private static final String RECOVERY_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final JdbcTemplate jdbc;
    private final TotpKeyCipher cipher;
    private final Clock clock;

    public TwoFactorCodes(UserRepository users, JdbcTemplate jdbc, TotpKeyCipher cipher, Clock clock) {
        this.users = users;
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.clock = clock;
    }

    public boolean enabled(User user) {
        return user.getTotpEnabledAt() != null && user.getTotpSecret() != null;
    }

    /**
     * true si el codigo es valido para entrar o confirmar: el de la app (y entonces
     * ese paso queda gastado) o uno de recuperacion sin usar (y queda usado).
     */
    @Transactional
    public boolean verify(User user, String code) {
        if (!enabled(user) || code == null) {
            return false;
        }
        String clean = code.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (clean.matches("\\d{6}")) {
            return acceptTotp(user, clean);
        }
        if (clean.length() != 10) {
            return false;
        }
        int used = jdbc.update("UPDATE totp_recovery_codes SET used_at = ? WHERE user_id = ? AND code_hash = ? AND used_at IS NULL",
                LocalDateTime.now(clock), user.getId(), hash(clean));
        return used == 1;
    }

    /**
     * El codigo de la app contra el secreto guardado, aunque la activacion no este
     * confirmada todavia (es justo lo que la confirma). Un paso ya aceptado no vale
     * de nuevo: quien vio el codigo por encima del hombro no puede reusarlo.
     */
    @Transactional
    boolean acceptTotp(User user, String code) {
        if (user.getTotpSecret() == null) {
            return false;
        }
        OptionalLong step = Totp.match(cipher.decrypt(user.getTotpSecret()), code, Instant.now(clock));
        if (step.isEmpty() || (user.getTotpLastStep() != null && step.getAsLong() <= user.getTotpLastStep())) {
            return false;
        }
        user.setTotpLastStep(step.getAsLong());
        users.save(user);
        return true;
    }

    /** Diez codigos nuevos; los anteriores dejan de servir. Se devuelven en claro una sola vez. */
    @Transactional
    public List<String> newRecoveryCodes(User user) {
        jdbc.update("DELETE FROM totp_recovery_codes WHERE user_id = ?", user.getId());
        List<String> codes = new ArrayList<>(RECOVERY_CODES);
        for (int i = 0; i < RECOVERY_CODES; i++) {
            StringBuilder code = new StringBuilder();
            for (int j = 0; j < 10; j++) {
                code.append(RECOVERY_ALPHABET.charAt(RANDOM.nextInt(RECOVERY_ALPHABET.length())));
            }
            jdbc.update("INSERT INTO totp_recovery_codes (user_id, code_hash, created_at) VALUES (?, ?, ?)",
                    user.getId(), hash(code.toString()), LocalDateTime.now(clock));
            codes.add(code.substring(0, 5) + "-" + code.substring(5));
        }
        return codes;
    }

    public int recoveryCodesLeft(User user) {
        Integer left = jdbc.queryForObject("SELECT COUNT(*) FROM totp_recovery_codes WHERE user_id = ? AND used_at IS NULL",
                Integer.class, user.getId());
        return left == null ? 0 : left;
    }

    /** Apaga todo: el secreto, la activacion y los codigos de recuperacion. */
    @Transactional
    public void clear(User user) {
        jdbc.update("DELETE FROM totp_recovery_codes WHERE user_id = ?", user.getId());
        user.setTotpSecret(null);
        user.setTotpEnabledAt(null);
        user.setTotpLastStep(null);
        users.save(user);
    }

    /** SHA-256 alcanza: son 50 bits al azar, no una contrasena que alguien eligio. */
    private static String hash(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

}
