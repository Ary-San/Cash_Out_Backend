package com.checkout.backend.game;

import com.checkout.backend.token_wallet.service.TokenWalletService;
import com.checkout.backend.token_wallet.tktransaction.model.TokenReason;
import com.checkout.backend.user.repository.UserRepository;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * El premio de las salas que se juegan por puntos ("¿Sube o baja?" y "Arma tu
 * portafolio"): fichas para el podio al terminar.
 *
 * Las fichas salen de la casa, no de un pozo, porque estas salas no cobran
 * entrada. Por eso hace falta al menos otro jugador: solo, cualquiera podria
 * abrir salas en bucle y quedar primero siempre.
 */
@Component
public class RoomPrizes {

    /** Fichas del 1.er, 2.do y 3.er puesto. */
    static final List<BigDecimal> PODIUM = List.of(new BigDecimal("30"), new BigDecimal("20"), new BigDecimal("10"));
    public static final int MIN_PLAYERS = 2;

    private final TokenWalletService wallet;
    private final UserRepository users;

    public RoomPrizes(TokenWalletService wallet, UserRepository users) {
        this.wallet = wallet;
        this.users = users;
    }

    /** Las fichas de un puesto (1 es el primero) en una sala con tantos jugadores. */
    public static int prizeFor(int rank, int players) {
        return players >= MIN_PLAYERS && rank >= 1 && rank <= PODIUM.size() ? PODIUM.get(rank - 1).intValue() : 0;
    }

    /**
     * Paga el podio de una sala terminada.
     *
     * Cada pago va en su propia transaccion (la de record): si uno falla, los
     * demas igual cobran. No llevan referencia porque la sala vive en memoria y
     * no tiene id; que no se pague dos veces lo asegura el motor, que solo
     * devuelve el podio en el paso que termina la partida.
     *
     * @param ranking los usuarios de la sala, del primero al ultimo
     */
    public void pay(List<Long> ranking) {
        for (int i = 0; i < ranking.size(); i++) {
            int prize = prizeFor(i + 1, ranking.size());
            if (prize > 0) {
                wallet.record(users.getReferenceById(ranking.get(i)), BigDecimal.valueOf(prize),
                        TokenReason.ROOM_PRIZE, null);
            }
        }
    }

}
