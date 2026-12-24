package com.nx036.dropshipping.common.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;

/** El idioma en que hay que contestar desde un filtro, donde todavía no lo ha resuelto nadie. */
public final class IdiomaDeLaPeticion {

    private IdiomaDeLaPeticion() {
    }

    /** El elegido en la web ({@code X-Lang}) o, si no, el primero de {@code Accept-Language}. */
    public static String de(HttpServletRequest req) {
        String elegido = req.getHeader("X-Lang");
        String cabecera = elegido != null && !elegido.isBlank() ? elegido : req.getHeader("Accept-Language");
        if (cabecera == null || cabecera.isBlank()) {
            return "es";
        }
        return cabecera.split("[,;]")[0].trim();
    }
}
