package com.checkout.backend.ai;

import com.checkout.backend.exceptions.ApiException;
import org.springframework.http.HttpStatus;

/** Claude no esta configurado o no respondio: esa funcion queda apagada por ahora (503). */
public class AiUnavailableException extends ApiException {

    public AiUnavailableException(String message) {
        super(HttpStatus.SERVICE_UNAVAILABLE, message);
    }
}
