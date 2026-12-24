package com.nx036.dropshipping.common.infrastructure.security;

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
public final class RequestPath {

    private RequestPath() {
    }

    /** La ruta normalizada; la indescifrable se devuelve tal cual, que {@link UndecodablePathFilter} ya la corta. */
    public static String de(HttpServletRequest req) {
        String rawText = req.getRequestURI();
        if (rawText == null) {
            return "";
        }
        try {
            return normalize(rawText);
        } catch (IllegalArgumentException e) {
            return rawText;
        }
    }

    /**
     * Quita los parámetros de ruta ({@code ;…}), decodifica, colapsa barras y resuelve {@code .}/{@code ..}.
     *
     * @throws IllegalArgumentException si un {@code %} no va seguido de dos cifras hexadecimales
     */
    static String normalize(String rawText) {
        List<String> segments = new ArrayList<>();
        for (String segment : rawText.split("/", -1)) {
            int point = segment.indexOf(';');
            String cleaned = URLDecoder.decode(point >= 0 ? segment.substring(0, point) : segment,
                    StandardCharsets.UTF_8);
            if (cleaned.isEmpty() || ".".equals(cleaned)) {
                continue;
            }
            if ("..".equals(cleaned)) {
                if (!segments.isEmpty()) {
                    segments.remove(segments.size() - 1);
                }
                continue;
            }
            segments.add(cleaned);
        }
        return "/" + String.join("/", segments);
    }
}
