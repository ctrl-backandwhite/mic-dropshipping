package com.nx036.dropshipping.infrastructure.security;

import com.nx036.dropshipping.common.infrastructure.security.IdiomaDeLaPeticion;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.application.service.DeviceSessionService;
import com.nx036.dropshipping.infrastructure.security.jwt.UserTokenService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Aplica la revocación de dispositivos: si la sesión autenticada actual corresponde a un dispositivo
 * REVOCADO por su dueño, rechaza la petición con 401.
 * Solo actúa sobre peticiones ya autenticadas; las anónimas pasan sin coste.
 */
@Component
@RequiredArgsConstructor
public class DeviceSessionRevocationFilter extends OncePerRequestFilter {

    private final DeviceSessionService deviceSessionService;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean authenticated = auth != null && auth.isAuthenticated()
                && !(auth instanceof AnonymousAuthenticationToken);
        if (authenticated && estaRevocado(auth, request)) {
            // NO se invalida la sesión aquí. Se hacía, y rompía cualquier OTRA petición que la
            // compartiera: una ficha de producto lanza cinco a la vez, y las que ya estaban en vuelo
            // reventaban al terminar con «Session was invalidated». El daño no acababa ahí — el
            // manejador global de errores tampoco podía escribir su JSON sobre una sesión muerta, así
            // que el navegador recibía una respuesta corrupta y enseñaba «no se ha podido cargar este
            // producto» en lugar de mandar a identificarse.
            //
            // Rechazar con 401 y limpiar el contexto basta: este filtro corta TODAS las peticiones
            // mientras el dispositivo siga revocado, así que invalidar no añadía seguridad. La sesión
            // caduca sola por su tiempo de vida.
            SecurityContextHolder.clearContext();
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType("application/json;charset=UTF-8");
            String code = ErrorCode.SESSION_REVOKED.name();
            response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\""
                    + ErrorCode.localize(code, IdiomaDeLaPeticion.de(request)) + "\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    /**
     * Manda el dispositivo que va FIRMADO en el testigo. La cookie y la cabecera las pone el cliente, así que solo se
     * miran con los testigos que no lo llevan: los emitidos antes del 22-dic-2026, que caducan a los 14 días.
     */
    private boolean estaRevocado(Authentication auth, HttpServletRequest request) {
        UUID dispositivo = UserTokenService.dispositivoDe(auth);
        return dispositivo == null
                ? deviceSessionService.isRevoked(request)
                : deviceSessionService.estaCerrado(dispositivo);
    }
}
