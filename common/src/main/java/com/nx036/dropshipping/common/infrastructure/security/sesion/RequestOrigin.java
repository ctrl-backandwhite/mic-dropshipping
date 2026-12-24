package com.nx036.dropshipping.common.infrastructure.security.sesion;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;

import java.util.Set;

/**
 * ¿Sale esta petición de nuestra propia web? Se pregunta solo para las que cambian algo.
 *
 * <p>Manda {@code Sec-Fetch-Site}, que pone el navegador y una página no puede falsificar. Si falta —navegadores
 * antiguos— se mira {@code Origin}. Sin ninguna de las dos la respuesta es NO: una cabecera ausente no prueba nada.
 */
public final class RequestOrigin {

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private RequestOrigin() {
    }

    public static boolean changesSomething(HttpServletRequest req) {
        return !SAFE_METHODS.contains(req.getMethod());
    }

    public static boolean isOurs(HttpServletRequest req, Set<String> ownOrigins) {
        String site = req.getHeader("Sec-Fetch-Site");
        if (site != null) {
            // «same-site» también queda fuera: argo., grafana. o minio. no tienen por qué operar en nombre de nadie.
            return "same-origin".equals(site);
        }
        String origen = req.getHeader(HttpHeaders.ORIGIN);
        return origen != null && ownOrigins.contains(origen);
    }
}
