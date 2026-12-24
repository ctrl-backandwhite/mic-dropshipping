package com.nx036.dropshipping.common.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;

/** El idioma en que hay que contestar desde un filtro, donde todavía no lo ha resuelto nadie. */
public final class RequestLanguage {

    private RequestLanguage() {
    }

    /** El elegido en la web ({@code X-Lang}) o, si no, el primero de {@code Accept-Language}. */
    public static String de(HttpServletRequest req) {
        String chosen = req.getHeader("X-Lang");
        String header = chosen != null && !chosen.isBlank() ? chosen : req.getHeader("Accept-Language");
        if (header == null || header.isBlank()) {
            return "es";
        }
        return header.split("[,;]")[0].trim();
    }
}
