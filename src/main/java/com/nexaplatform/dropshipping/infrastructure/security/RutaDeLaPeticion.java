package com.nexaplatform.dropshipping.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * La ruta tal como la va a casar Spring: DECODIFICADA y normalizada. Todo filtro que decida algo por la ruta la pide
 * aquí; comparar {@code getRequestURI()} en crudo se saltaba con solo codificar una letra
 * ({@code /api/auth/%6cogin}).
 */
public final class RutaDeLaPeticion {

    private RutaDeLaPeticion() {
    }

    /** La ruta normalizada; la indescifrable se devuelve tal cual, que {@link RutaIndescifrableFilter} ya la corta. */
    public static String de(HttpServletRequest req) {
        String cruda = req.getRequestURI();
        if (cruda == null) {
            return "";
        }
        try {
            return normaliza(cruda);
        } catch (IllegalArgumentException e) {
            return cruda;
        }
    }

    /**
     * Quita los parámetros de ruta ({@code ;…}), decodifica, colapsa barras y resuelve {@code .}/{@code ..}.
     *
     * @throws IllegalArgumentException si un {@code %} no va seguido de dos cifras hexadecimales
     */
    static String normaliza(String cruda) {
        List<String> segmentos = new ArrayList<>();
        for (String segmento : cruda.split("/", -1)) {
            int punto = segmento.indexOf(';');
            String limpio = URLDecoder.decode(punto >= 0 ? segmento.substring(0, punto) : segmento,
                    StandardCharsets.UTF_8);
            if (limpio.isEmpty() || ".".equals(limpio)) {
                continue;
            }
            if ("..".equals(limpio)) {
                if (!segmentos.isEmpty()) {
                    segmentos.remove(segmentos.size() - 1);
                }
                continue;
            }
            segmentos.add(limpio);
        }
        return "/" + String.join("/", segmentos);
    }
}
