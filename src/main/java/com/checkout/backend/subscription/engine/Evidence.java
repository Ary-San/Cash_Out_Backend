package com.checkout.backend.subscription.engine;

import java.time.LocalDate;

/**
 * Una prueba con su origen: de que correo (o movimiento) sale y, si es una cita,
 * el texto tal cual aparece. Sin el correo completo.
 *
 * @param source    EMAIL, MOVEMENT o RULE (calculada por el backend)
 * @param messageId el id del correo en Gmail, o null
 */
public record Evidence(EvidenceType type, String quote, String source, String messageId, LocalDate date) {

    public static Evidence rule(EvidenceType type, String detail, LocalDate date) {
        return new Evidence(type, detail, "RULE", null, date);
    }
}
