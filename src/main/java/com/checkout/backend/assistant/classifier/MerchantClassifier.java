package com.checkout.backend.assistant.classifier;

import com.checkout.backend.assistant.classifier.Classification.Kind;
import com.checkout.backend.assistant.classifier.Classification.Source;
import com.checkout.backend.assistant.parser.ParsedMovement.Hint;
import java.util.List;
import java.util.Optional;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Cuando se sabe el comercio (un aviso del banco, una notificacion): que negocio es.
 * Va despues de las reglas del usuario (su correccion manda) y antes de las palabras
 * sueltas, que confundian "LISTO UTEC" con educacion.
 */
@Component
@Order(10)
public class MerchantClassifier implements MovementClassifier {

    private final MerchantService merchants;

    public MerchantClassifier(MerchantService merchants) {
        this.merchants = merchants;
    }

    @Override
    public Optional<Classification> classify(ClassificationInput input) {
        if (input.hint() == Hint.INCOME || input.merchantName() == null || input.merchantName().isBlank()) {
            return Optional.empty();
        }
        return merchants.resolve(input.userId(), input.merchantName())
                .filter(r -> r.fromDirectory() || r.confidence() >= 0.5)
                .map(r -> new Classification(Kind.EXPENSE, r.category(), r.confidence(), List.of(),
                        r.fromDirectory() ? Source.KEYWORDS : Source.CLAUDE));
    }
}
