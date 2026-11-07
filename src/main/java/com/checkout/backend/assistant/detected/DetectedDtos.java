package com.checkout.backend.assistant.detected;

import com.checkout.backend.assistant.detected.DetectedMovement.Source;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;

/** Lo que entra y sale del registro automatico. */
public final class DetectedDtos {

    private DetectedDtos() {
    }

    /**
     * Un aviso de pago. El texto es el de la notificacion o el resumen que arma el atajo
     * ("Pagaste S/ 35.90 en TOTTUS"); no se guarda.
     *
     * @param externalId el id que da la fuente a este aviso: el mismo id repetido se ignora
     * @param occurredAt cuando fue el pago; si falta, ahora
     */
    public record IngestRequest(
            @NotNull Source source,
            @NotBlank @Size(max = 500) String text,
            @NotBlank @Size(max = 200) String externalId,
            OffsetDateTime occurredAt,
            /** Opcional: el comercio ya leido por quien manda el aviso (el lector de correos); si no, sale del texto. */
            @Size(max = 120) String description
    ) {

        public IngestRequest(Source source, String text, String externalId, OffsetDateTime occurredAt) {
            this(source, text, externalId, occurredAt, null);
        }
    }

    /**
     * Lo minimo para la fuente: no devuelve monto ni comercio, por si el token se filtra.
     *
     * @param result CREATED, DUPLICATE (el mismo aviso ya habia llegado) o MERGED (el mismo pago por otra fuente)
     */
    public record IngestResponse(long id, String result) {
    }

    /** Una tarjeta de la bandeja de detectados. */
    public record DetectedResponse(long id, String source, String status, String kind, String description,
                                   BigDecimal amount, String currency, LocalDateTime occurredAt,
                                   String paymentMethod, String category, double confidence,
                                   List<String> warnings, String alsoFrom,
                                   BigDecimal amountPen, BigDecimal exchangeRate, LocalDate rateDate) {

        static DetectedResponse of(DetectedMovement d) {
            return new DetectedResponse(d.getId(), d.getSource().name(), d.getStatus().name(), d.getKind(),
                    d.getDescription(), d.getAmount(), d.getCurrency(), d.getOccurredAt(), d.getPaymentMethod(),
                    d.getCategory(), d.getConfidence(),
                    d.getWarnings() == null || d.getWarnings().isBlank() ? List.of() : List.of(d.getWarnings().split(",")),
                    d.getAlsoFrom() == null ? null : d.getAlsoFrom().name(),
                    d.getAmountPen(), d.getExchangeRate(), d.getRateDate());
        }
    }

    /** Si el usuario ya tiene token: nunca se devuelve el token en si, solo al crearlo. */
    public record TokenStatusResponse(boolean active, LocalDateTime createdAt, LocalDateTime lastUsedAt) {
    }

    /** El token recien creado: se muestra una vez. */
    public record NewTokenResponse(String token, LocalDateTime createdAt) {
    }
}
