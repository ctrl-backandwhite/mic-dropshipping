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
public final class OrigenDeLaPeticion {

    private static final Set<String> METODOS_SEGUROS = Set.of("GET", "HEAD", "OPTIONS");

    private OrigenDeLaPeticion() {
    }

    public static boolean cambiaAlgo(HttpServletRequest req) {
        return !METODOS_SEGUROS.contains(req.getMethod());
    }

    public static boolean esNuestro(HttpServletRequest req, Set<String> origenesPropios) {
        String sitio = req.getHeader("Sec-Fetch-Site");
        if (sitio != null) {
            // «same-site» también queda fuera: argo., grafana. o minio. no tienen por qué operar en nombre de nadie.
            return "same-origin".equals(sitio);
        }
        String origen = req.getHeader(HttpHeaders.ORIGIN);
        return origen != null && origenesPropios.contains(origen);
    }
}
