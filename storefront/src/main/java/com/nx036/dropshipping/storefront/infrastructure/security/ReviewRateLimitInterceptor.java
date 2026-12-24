package com.nx036.dropshipping.storefront.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Aplica {@link ReviewRateLimiter} al POST de reseñas. Se registra por patrón de ruta en {@code WebMvcConfig};
 * ese patrón se casa contra la ruta ya decodificada, igual que el controlador, así que no hay forma de llegar
 * al controlador sin pasar por aquí. Corre ANTES de resolver los argumentos del controlador: ni se leen
 * las fotos ni se decodifica nada de una petición limitada.
 */
@RequiredArgsConstructor
public class ReviewRateLimitInterceptor implements HandlerInterceptor {

    private final ReviewRateLimiter limiter;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean authenticated = auth != null && auth.isAuthenticated()
                && !(auth instanceof AnonymousAuthenticationToken);
        limiter.check(request, authenticated ? auth.getName() : null);
        return true;
    }
}
