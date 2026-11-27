package com.checkout.backend.user.dto;

/**
 * La prueba de identidad para eliminar la cuenta.
 *
 * Borrar la cuenta destruye todo y no se puede deshacer, asi que pide lo mismo
 * que cambiar la contrasena: demostrar que quien pide es el dueno y no alguien
 * con un token de acceso prestado. Una cuenta con contrasena manda
 * {@code password}; una creada con Google manda {@code googleCredential}, el ID
 * token que devuelve "Continuar con Google" en ese momento.
 *
 * Los dos campos son opcionales en el esquema porque cual hace falta depende de
 * la cuenta: lo exige ReauthenticationService, que es quien sabe si la cuenta
 * tiene contrasena.
 *
 * @param password         la contrasena actual, si la cuenta tiene una
 * @param googleCredential el ID token de Google, si la cuenta entra con Google
 * @param twoFactorCode    el codigo de la app autenticadora, si la cuenta lo tiene activado
 */
public record DeleteAccountRequest(String password, String googleCredential, String twoFactorCode) {
}
