package com.checkout.backend.assistant.detected.gmail;

import java.math.BigDecimal;

/** Deja a las pruebas de otro paquete usar la verificacion de los avisos. */
public final class BankNoticeReaderTestAccess {

    private BankNoticeReaderTestAccess() {
    }

    /** "frase|descripcion", o null si se descarto. */
    public static String read(boolean movement, String kind, double amount, String currency, String merchant, String mail) {
        return BankNoticeReader.verified(new BankNoticeReader.Notice(movement, BankNoticeReader.Kind.valueOf(kind), amount, currency, merchant), mail)
                .map(r -> r.text() + "|" + r.description()).orElse(null);
    }

    public static boolean amount(BigDecimal amount, String text) {
        return BankNoticeReader.amountAppears(amount, text);
    }
}
