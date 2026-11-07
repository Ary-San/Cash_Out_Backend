package com.checkout.backend.assistant.detected;

import com.checkout.backend.assistant.classifier.Classification.Kind;
import com.checkout.backend.assistant.detected.DetectedDtos.DetectedResponse;
import com.checkout.backend.assistant.detected.DetectedDtos.NewTokenResponse;
import com.checkout.backend.assistant.detected.DetectedDtos.TokenStatusResponse;
import com.checkout.backend.assistant.detected.DetectedMovement.Status;
import com.checkout.backend.assistant.dto.ConfirmDraftRequest;
import com.checkout.backend.assistant.dto.ConfirmDraftResponse;
import com.checkout.backend.assistant.service.DraftConfirmationService;
import com.checkout.backend.exceptions.DuplicateResourceException;
import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.savings.exchange.ExchangeRateService;
import com.checkout.backend.savings.expense.repository.ExpenseRepository;
import com.checkout.backend.user.model.User;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** La bandeja de detectados del usuario y su token personal. */
@Service
public class DetectedService {

    private static final SecureRandom RANDOM = new SecureRandom();
    /** Prefijo para reconocer el token si aparece en un log o en un repositorio. */
    static final String TOKEN_PREFIX = "cot_";

    private final DetectedMovementRepository detected;
    private final IngestTokenRepository tokens;
    private final DraftConfirmationService confirmations;
    private final ExpenseRepository expenses;
    private final ExchangeRateService exchange;

    public DetectedService(DetectedMovementRepository detected, IngestTokenRepository tokens,
                           DraftConfirmationService confirmations, ExpenseRepository expenses,
                           ExchangeRateService exchange) {
        this.detected = detected;
        this.tokens = tokens;
        this.confirmations = confirmations;
        this.expenses = expenses;
        this.exchange = exchange;
    }

    /** Un pago en dolares que llego cuando el BCRP no respondia se convierte la siguiente vez que se mira. */
    @Transactional
    public List<DetectedResponse> pending(User user) {
        List<DetectedMovement> items = detected.findByUserIdAndStatusInOrderByOccurredAtDesc(user.getId(), List.of(Status.PENDING));
        for (DetectedMovement d : items) {
            if ("USD".equals(d.getCurrency()) && d.getAmount() != null && d.getAmountPen() == null) {
                exchange.usdPen(d.getOccurredAt().toLocalDate()).ifPresent(rate -> {
                    d.setAmountPen(rate.toSoles(d.getAmount()));
                    d.setExchangeRate(rate.usdPen());
                    d.setRateDate(rate.date());
                });
            }
        }
        return items.stream().map(DetectedResponse::of).toList();
    }

    /** Confirmar crea el gasto o el ingreso con lo que el usuario dejo en la tarjeta, como el asistente. */
    @Transactional
    public ConfirmDraftResponse confirm(User user, long id, ConfirmDraftRequest request) {
        DetectedMovement notice = pendingOf(user, id);
        ConfirmDraftResponse created = confirmations.confirm(user, request);
        notice.setStatus(Status.CONFIRMED);
        if (request.kind() == Kind.EXPENSE) {
            notice.setExpenseId(created.id());
            if ("USD".equals(notice.getCurrency()) && notice.getAmount() != null) {
                // El gasto queda en soles (lo que mando el usuario); se guarda lo pagado en dolares y el tipo usado.
                expenses.findById(created.id()).ifPresent(expense -> {
                    expense.setOriginalCurrency("USD");
                    expense.setOriginalAmount(notice.getAmount());
                    expense.setExchangeRate(notice.getExchangeRate());
                });
            }
        } else {
            notice.setIncomeId(created.id());
        }
        return created;
    }

    @Transactional
    public void discard(User user, long id) {
        pendingOf(user, id).setStatus(Status.DISCARDED);
    }

    @Transactional(readOnly = true)
    public TokenStatusResponse tokenStatus(User user) {
        return tokens.findByUserId(user.getId())
                .map(t -> new TokenStatusResponse(true, t.getCreatedAt(), t.getLastUsedAt()))
                .orElse(new TokenStatusResponse(false, null, null));
    }

    /** Crea el token o lo cambia por uno nuevo: el anterior deja de funcionar. Se devuelve una sola vez. */
    @Transactional
    public NewTokenResponse newToken(User user) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        IngestToken saved = tokens.findByUserId(user.getId()).orElseGet(() -> {
            IngestToken fresh = new IngestToken();
            fresh.setUserId(user.getId());
            return fresh;
        });
        saved.setTokenHash(IngestFingerprint.ofToken(token));
        saved.setLastUsedAt(null);
        saved = tokens.saveAndFlush(saved);
        return new NewTokenResponse(token, saved.getCreatedAt());
    }

    @Transactional
    public void revokeToken(User user) {
        tokens.deleteByUserId(user.getId());
    }

    private DetectedMovement pendingOf(User user, long id) {
        DetectedMovement notice = detected.findByIdAndUserId(id, user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Movimiento detectado", id));
        if (notice.getStatus() != Status.PENDING) {
            throw new DuplicateResourceException("Ese movimiento detectado ya fue revisado.");
        }
        return notice;
    }
}
