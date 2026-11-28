package com.checkout.backend.user.service;

import com.checkout.backend.assistant.detected.gmail.GmailService;
import com.checkout.backend.user.model.User;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Elimina la cuenta y todo lo suyo: movimientos, metas, ahorro, fichas, portafolio, ordenes,
 * juegos, detectados y conexiones. No se puede deshacer, y el correo queda libre para
 * registrarse de nuevo desde cero.
 *
 * Se borra con SQL y en orden (de las tablas hijas hacia el usuario) porque varias claves
 * foraneas no tienen ON DELETE CASCADE, y asi el orden es el mismo en Postgres y en las
 * pruebas. Una tabla nueva con user_id tiene que sumarse aqui: AccountDeletionApiTest revisa
 * que no quede ninguna fila con el id del usuario en ninguna tabla.
 */
@Service
public class AccountDeletionService {

    private static final Logger log = LoggerFactory.getLogger(AccountDeletionService.class);

    /** De lo mas dependiente a lo menos; cada sentencia recibe el id del usuario las veces que lo use. */
    private static final List<String> STATEMENTS = List.of(
            // Registro automatico y asistente.
            "DELETE FROM detected_movements WHERE user_id = ?",
            "DELETE FROM scanned_receipts WHERE user_id = ?",
            "DELETE FROM classification_rules WHERE user_id = ?",
            "DELETE FROM ingest_tokens WHERE user_id = ?",
            "DELETE FROM gmail_connections WHERE user_id = ?",
            "DELETE FROM whatsapp_links WHERE user_id = ?",
            // Mercado y juegos. Las salas que hospedaba se van con sus jugadores.
            "DELETE FROM watchlist_items WHERE user_id = ?",
            "DELETE FROM race_players WHERE user_id = ? OR room_id IN (SELECT id FROM race_rooms WHERE host_id = ?)",
            "DELETE FROM race_rooms WHERE host_id = ?",
            "DELETE FROM minigame_sessions WHERE user_id = ?",
            "DELETE FROM orders WHERE user_id = ?",
            "DELETE FROM portfolio_positions WHERE portfolio_id IN (SELECT id FROM investment_portfolios WHERE user_id = ?)",
            "DELETE FROM investment_portfolios WHERE user_id = ?",
            "DELETE FROM token_transactions WHERE token_wallet_id IN (SELECT id FROM token_wallets WHERE user_id = ?)",
            "DELETE FROM token_wallets WHERE user_id = ?",
            // Finanzas.
            "DELETE FROM projections WHERE user_id = ? OR savings_goal_id IN (SELECT id FROM savings_goals WHERE user_id = ?)",
            "DELETE FROM savings_goal_contributions WHERE savings_goal_id IN (SELECT id FROM savings_goals WHERE user_id = ?)",
            "DELETE FROM savings_goals WHERE user_id = ?",
            // Las cuentas compartidas apuntan a gastos e ingresos: se van antes.
            "UPDATE split_parts SET friend_user_id = NULL WHERE friend_user_id = ?",
            "DELETE FROM split_parts WHERE bill_id IN (SELECT id FROM split_bills WHERE user_id = ?)",
            "DELETE FROM split_bills WHERE user_id = ?",
            "DELETE FROM expenses WHERE user_id = ?",
            "DELETE FROM incomes WHERE user_id = ?",
            "DELETE FROM savings WHERE user_id = ?",
            // La cuenta.
            "DELETE FROM totp_recovery_codes WHERE user_id = ?",
            "DELETE FROM notifications WHERE user_id = ?",
            "DELETE FROM push_tokens WHERE user_id = ?",
            "DELETE FROM monthly_recaps WHERE user_id = ?",
            "DELETE FROM subscription_feedback WHERE user_id = ?",
            "DELETE FROM subscription_decisions WHERE user_id = ?",
            "DELETE FROM subscription_email_readings WHERE user_id = ?",
            "DELETE FROM subscriptions WHERE user_id = ?",
            "DELETE FROM friendships WHERE user_low = ? OR user_high = ?",
            "DELETE FROM updown_challenges WHERE challenger_id = ? OR opponent_id = ?",
            "DELETE FROM savings_challenge_members WHERE user_id = ? OR challenge_id IN (SELECT id FROM savings_challenges WHERE creator_id = ?)",
            "DELETE FROM savings_challenges WHERE creator_id = ?",
            "DELETE FROM user_badges WHERE user_id = ?",
            "DELETE FROM budgets WHERE user_id = ?",
            "DELETE FROM refresh_tokens WHERE user_id = ?",
            "DELETE FROM email_verification_tokens WHERE user_id = ?",
            "DELETE FROM user_avatars WHERE user_id = ?",
            "DELETE FROM user_roles WHERE user_id = ?",
            "DELETE FROM users WHERE id = ?");

    private final JdbcTemplate jdbc;
    private final GmailService gmail;

    public AccountDeletionService(JdbcTemplate jdbc, GmailService gmail) {
        this.jdbc = jdbc;
        this.gmail = gmail;
    }

    @Transactional
    public void delete(User user) {
        long id = user.getId();
        try {
            // Que Google suelte el permiso de leer su correo; si falla, igual se borra de la base.
            gmail.revokeAtGoogle(user);
        } catch (RuntimeException e) {
            log.warn("No se pudo revocar el permiso de Gmail del usuario {}: {}", id, e.getMessage());
        }
        for (String sql : STATEMENTS) {
            int uses = sql.length() - sql.replace("?", "").length();
            Object[] args = new Object[uses];
            Arrays.fill(args, id);
            jdbc.update(sql, args);
        }
    }
}
