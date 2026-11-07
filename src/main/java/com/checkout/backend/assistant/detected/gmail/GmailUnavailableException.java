package com.checkout.backend.assistant.detected.gmail;

import com.checkout.backend.exceptions.ApiException;
import org.springframework.http.HttpStatus;

/** 503: conectar Gmail existe, pero este servidor no tiene el secreto del cliente de Google configurado. */
public class GmailUnavailableException extends ApiException {

    public GmailUnavailableException() {
        super(HttpStatus.SERVICE_UNAVAILABLE, "La conexión con Gmail no está disponible por ahora.");
    }
}
