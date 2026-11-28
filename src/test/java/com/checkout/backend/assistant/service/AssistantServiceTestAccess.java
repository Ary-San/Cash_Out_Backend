package com.checkout.backend.assistant.service;

/** Deja a las pruebas de otro paquete usar el detector de tipo de imagen. */
public final class AssistantServiceTestAccess {

    private AssistantServiceTestAccess() {
    }

    public static String type(byte[] bytes) {
        return AssistantService.imageType(bytes);
    }
}
