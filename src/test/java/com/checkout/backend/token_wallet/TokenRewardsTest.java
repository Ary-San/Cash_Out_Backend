package com.checkout.backend.token_wallet;

import com.checkout.backend.game.RoomPrizes;
import com.checkout.backend.savings.income.dto.IncomeRequest;
import com.checkout.backend.savings.income.service.IncomeService;
import com.checkout.backend.savings.service.SavingsService;
import com.checkout.backend.support.DatabaseCleaner;
import com.checkout.backend.token_wallet.service.TokenRewards;
import com.checkout.backend.token_wallet.service.TokenWalletService;
import com.checkout.backend.user.model.User;
import com.checkout.backend.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Las fichas que se ganan sin jugar: bienvenida, anotar movimientos con su tope
 * diario, y el podio de las salas.
 */
@SpringBootTest
class TokenRewardsTest {

    @Autowired private TokenRewards rewards;
    @Autowired private TokenWalletService wallet;
    @Autowired private IncomeService incomes;
    @Autowired private SavingsService savings;
    @Autowired private RoomPrizes prizes;
    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;

    private User ana;

    @BeforeEach
    void setUp() {
        ana = newUser("ana");
        savings.getOrCreate(ana);
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    @Test
    @DisplayName("La bienvenida paga 100 fichas una sola vez")
    void welcomeOnce() {
        rewards.welcome(ana);
        rewards.welcome(ana);

        assertThat(balance(ana)).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("El primer movimiento del dia paga el bono y 5 fichas; desde el 11.o ya no paga")
    void movementsPayUpToTheDailyCap() {
        List<BigDecimal> earned = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            earned.add(incomes.create(ana, new IncomeRequest(new BigDecimal("10.00"), "Propina", LocalDate.now(), null))
                    .getTokensEarned());
        }

        assertThat(earned.get(0)).isEqualByComparingTo("15");
        assertThat(earned.subList(1, 10)).allSatisfy(tokens -> assertThat(tokens).isEqualByComparingTo("5"));
        assertThat(earned.subList(10, 12)).allSatisfy(tokens -> assertThat(tokens).isEqualByComparingTo("0"));
        // 10 del bono + 10 movimientos de 5.
        assertThat(balance(ana)).isEqualByComparingTo("60");
    }

    @Test
    @DisplayName("El podio de una sala cobra 30/20/10, y quien juega solo no gana nada")
    void roomPodium() {
        User beto = newUser("beto");
        User caro = newUser("caro");
        User dani = newUser("dani");

        prizes.pay(List.of(ana.getId()));
        assertThat(balance(ana)).isEqualByComparingTo("0");

        prizes.pay(List.of(caro.getId(), ana.getId(), dani.getId(), beto.getId()));
        assertThat(balance(caro)).isEqualByComparingTo("30");
        assertThat(balance(ana)).isEqualByComparingTo("20");
        assertThat(balance(dani)).isEqualByComparingTo("10");
        assertThat(balance(beto)).isEqualByComparingTo("0");
    }

    private User newUser(String name) {
        User user = users.save(User.builder()
                .name(name)
                .email(name + "@utec.edu.pe")
                .passwordHash("$2a$10$hash")
                .build());
        wallet.getOrCreate(user);
        return user;
    }

    private BigDecimal balance(User user) {
        return wallet.getSummary(user).getTokenBalance();
    }

}
