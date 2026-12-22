package com.nexaplatform.dropshipping.infrastructure.security;

import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Una ruta que no se puede decodificar no se puede juzgar: 400 antes de que la mire nadie. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class RutaIndescifrableFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        try {
            RutaDeLaPeticion.normaliza(req.getRequestURI());
        } catch (IllegalArgumentException e) {
            String codigo = ErrorCode.INVALID_PATH.name();
            res.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            res.setCharacterEncoding(StandardCharsets.UTF_8.name());
            res.setContentType(MediaType.APPLICATION_JSON_VALUE);
            // Los mensajes de ErrorCode son constantes nuestras y ninguno lleva comillas dobles.
            res.getWriter().write("{\"code\":\"" + codigo + "\",\"message\":\""
                    + ErrorCode.localize(codigo, IdiomaDeLaPeticion.de(req)) + "\"}");
            return;
        }
        chain.doFilter(req, res);
    }
}
