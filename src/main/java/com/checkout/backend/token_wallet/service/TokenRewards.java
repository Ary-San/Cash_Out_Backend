package com.checkout.backend.token_wallet.service;

import com.checkout.backend.token_wallet.model.TokenWallet;
import com.checkout.backend.token_wallet.tktransaction.model.TokenReason;
import com.checkout.backend.token_wallet.tktransaction.repository.TokenTransactionRepository;
import com.checkout.backend.user.model.User;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Las fichas que se ganan por usar la app, no por jugar: la bienvenida y el
 * habito de anotar los movimientos.
 *
 * Cada premio tiene un tope, porque anotar un movimiento no cuesta nada: sin
 * tope, crear y borrar gastos de un sol seria una maquina de fichas. Con 10
 * movimientos pagados al dia y un bono diario, lo maximo que se saca asi son 60
 * fichas por dia, menos que una carrera ganada.
 */
@Service
public class TokenRewards {

    public static final BigDecimal WELCOME = new BigDecimal("100");
    public static final BigDecimal PER_MOVEMENT = new BigDecimal("5");
    public static final int PAID_MOVEMENTS_PER_DAY = 10;
    public static final BigDecimal DAILY_BONUS = new BigDecimal("10");

    private final TokenWalletService walletService;
    private final TokenTransactionRepository transactions;
    private final Clock clock;

    public TokenRewards(TokenWalletService walletService, TokenTransactionRepository transactions, Clock clock) {
        this.walletService = walletService;
        this.transactions = transactions;
        this.clock = clock;
    }

    /**
     * Las fichas de bienvenida, una sola vez por usuario: la referencia es el id
     * del usuario y el par (motivo, referencia) es UNIQUE en el libro.
     */
    @Transactional
    public void welcome(User user) {
        walletService.record(user, WELCOME, TokenReason.WELCOME, user.getId());
    }

    /**
     * Premia un movimiento recien anotado, en la misma transaccion que lo guarda:
     * si el gasto o el ingreso no llega a guardarse, tampoco se pagan fichas.
     *
     * @param referenceId el id del gasto, o el id negado del ingreso: los dos
     *                    comparten motivo y el par (motivo, referencia) es UNIQUE
     * @return las fichas que gano, cero si ya llego al tope del dia
     */
    @Transactional
    public BigDecimal movementRecorded(User user, long referenceId) {
        TokenWallet wallet = walletService.getOrCreate(user);
        LocalDateTime today = startOfToday();
        BigDecimal earned = BigDecimal.ZERO;

        // El bono va primero para contar el dia antes de asentar el movimiento.
        if (transactions.countByTokenWalletIdAndReasonAndCreatedAtGreaterThanEqual(
                wallet.getId(), TokenReason.DAILY_BONUS, today) == 0) {
            walletService.record(user, DAILY_BONUS, TokenReason.DAILY_BONUS, null);
            earned = earned.add(DAILY_BONUS);
        }
        if (transactions.countByTokenWalletIdAndReasonAndCreatedAtGreaterThanEqual(
                wallet.getId(), TokenReason.MOVEMENT, today) < PAID_MOVEMENTS_PER_DAY) {
            walletService.record(user, PER_MOVEMENT, TokenReason.MOVEMENT, referenceId);
            earned = earned.add(PER_MOVEMENT);
        }
        return earned;
    }

    /**
     * Medianoche de hoy en la hora de Lima, expresada como la guarda la base.
     *
     * createdAt la pone Hibernate con la hora local del servidor, que en AWS es
     * UTC; el dia en cambio es el de quien usa la app. Sin esta conversion el
     * tope se reiniciaria a las 7 de la noche en Lima.
     */
    private LocalDateTime startOfToday() {
        return LocalDate.now(clock).atStartOfDay(clock.getZone())
                .withZoneSameInstant(ZoneId.systemDefault())
                .toLocalDateTime();
    }

}
