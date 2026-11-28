package com.checkout.backend.subscription.engine;

import java.time.LocalDate;

/**
 * Un correo tal como lo ve el motor: remitente, asunto, fecha y el texto. Vive solo
 * en memoria mientras se lee; no se guarda.
 */
public record MailText(String id, String from, String subject, LocalDate date, String text) {
}
