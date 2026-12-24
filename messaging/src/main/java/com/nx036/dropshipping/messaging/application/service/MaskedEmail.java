package com.nx036.dropshipping.messaging.application.service;

/** Un correo tal y como puede escribirse en un registro o enseñarse en pantalla: {@code a***@dominio}. */
public final class MaskedEmail {

    private MaskedEmail() {
    }

    public static String de(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        int atSign = email.indexOf('@');
        return atSign <= 0 ? "***" : email.charAt(0) + "***" + email.substring(atSign);
    }
}
