package com.checkout.backend.exceptions;

import org.springframework.http.HttpStatus;

/**
 * 429: la peticion es valida pero llego demasiadas veces en poco tiempo.
 *
 * No es un error del usuario sino un limite de ritmo, asi que el mensaje dice
 * que espere en vez de que algo esta mal. Se usa para los intentos de inicio de
 * sesion, los registros y los codigos de WhatsApp: sin un limite, probar
 * contrasenas o codigos de seis digitos solo cuesta tiempo de red.
 */
public class TooManyRequestsException extends ApiException {

    public TooManyRequestsException(String message) {
        super(HttpStatus.TOO_MANY_REQUESTS, message);
    }

}
