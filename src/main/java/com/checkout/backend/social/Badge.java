package com.checkout.backend.social;

/** Las insignias: se ganan solas al cumplir algo y no se pierden. */
public enum Badge {
    FIRST_MOVEMENT("Primer paso", "Anotó su primer movimiento."),
    MOVEMENTS_100("Constancia", "Lleva 100 movimientos anotados."),
    STREAK_7("Una semana seguida", "Anotó algo 7 días seguidos."),
    STREAK_30("Un mes seguido", "Anotó algo 30 días seguidos."),
    FIRST_GOAL("Meta cumplida", "Cumplió su primera meta de ahorro."),
    FIRST_PODIUM("Al podio", "Quedó en el podio de una sala en vivo."),
    FIRST_RACE_WIN("Primero en la meta", "Ganó una carrera de trading."),
    FIRST_SPLIT_SETTLED("Cuentas claras", "Saldó por completo una cuenta compartida."),
    FIRST_FRIEND("En compañía", "Agregó a su primer amigo.");

    private final String title;
    private final String description;

    Badge(String title, String description) {
        this.title = title;
        this.description = description;
    }

    public String title() {
        return title;
    }

    public String description() {
        return description;
    }
}
