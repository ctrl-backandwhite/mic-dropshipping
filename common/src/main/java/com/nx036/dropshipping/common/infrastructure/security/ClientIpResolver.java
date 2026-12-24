package com.nx036.dropshipping.common.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;

/**
 * La IP real del cliente, resuelta UNA sola vez para todo lo que limita por IP ({@link RateLimitFilter} y el
 * límite de reseñas): dos copias acabarían discrepando y la que se quedara corta sería la evadible.
 */
public final class ClientIpResolver {

    private ClientIpResolver() {
    }

    public static String resolve(HttpServletRequest req, int trustedProxyCount, GeolocalizacionDelCdn cdn) {
        // CF-Connecting-IP es la IP real del cliente SOLO si la petición ha pasado por Cloudflare: al origen se
        // puede llamar directamente, y entonces la escribe quien llama. La prueba es el secreto del CDN. Sin
        // secreto configurado (local, o un entorno sin CDN) se sigue creyendo, como hasta ahora.
        String cf = req.getHeader("CF-Connecting-IP");
        if (cf != null && !cf.isBlank()) {
            if (cdn.vieneDelCdn(req)) {
                cdn.avisaSiNoHaySecreto();
                return cf.trim();
            }
            cdn.avisaDePeticionSinPrueba();
        }
        String xff = req.getHeader("X-Forwarded-For");
        if (xff == null || xff.isBlank()) {
            return req.getRemoteAddr();
        }
        String[] parts = xff.split(",");
        // Una cabecera de solo comas (",", ",,,") deja el array VACÍO: split descarta los trozos vacíos
        // finales. Sin este corte, el acceso por índice lanzaba ArrayIndexOutOfBoundsException.
        if (parts.length == 0) {
            return req.getRemoteAddr();
        }
        // Tomamos la IP que añadió el proxy de confianza (a `trustedProxyCount` desde el final),
        // NO la primera, que el cliente puede falsificar para evadir el rate limit por IP.
        int idx = parts.length - Math.max(1, trustedProxyCount);
        if (idx < 0) {
            idx = 0;
        }
        String ip = parts[idx].trim();
        return ip.isEmpty() ? req.getRemoteAddr() : ip;
    }
}
