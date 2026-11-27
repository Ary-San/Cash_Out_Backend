package com.checkout.backend.assistant.dto;

import java.math.BigDecimal;

/**
 * @param kind    INCOME o EXPENSE
 * @param id      el del gasto o ingreso creado
 * @param learned      true si se guardo una regla para la proxima vez
 * @param tokensEarned fichas que gano al anotarlo
 */
public record ConfirmDraftResponse(String kind, long id, boolean learned, BigDecimal tokensEarned) {
}
