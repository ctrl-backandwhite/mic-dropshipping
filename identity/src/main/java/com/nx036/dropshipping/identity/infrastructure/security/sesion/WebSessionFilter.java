package com.nx036.dropshipping.identity.infrastructure.security.sesion;

import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.infrastructure.security.RequestLanguage;
import com.nx036.dropshipping.common.infrastructure.security.RequestPath;
import com.nx036.dropshipping.common.infrastructure.security.sesion.RequestOrigin;
import com.nx036.dropshipping.identity.application.service.WebSessionService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Convierte la cookie de la web en el {@code Authorization: Bearer} que el resto del servidor ya entiende.
 *
 * <p>El testigo se recupera de la base ({@link WebSessionService}) y se añade a la petición DENTRO del servidor. Así la
 * cadena de seguridad, los límites por cuenta y la revocación siguen siendo los mismos para la web, la app y los
 * scripts. Va antes que {@code RateLimitFilter}, que lee esa cabecera.
 *
 * <p>Quien ya trae {@code Authorization} no pasa por aquí: la app y los scripts no usan cookies.
 *
 * <p><b>CSRF.</b> Una cookie viaja sola, así que toda petición que cambie algo tiene que salir de nuestra web y traer
 * el testigo ligado a la sesión. Se comprueba aquí y no con el {@code CsrfFilter} de Spring porque el servidor de
 * recursos lo desactiva en cuanto ve un Bearer, y a partir de aquí todas lo llevan.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 15)
public class WebSessionFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";
    /** Aquí todavía no hay sesión que usar, y un testigo de más haría fallar el acceso. */
    private static final Set<String> NO_SESSION = Set.of("/api/auth/login", "/api/auth/refresh", "/api/auth/register",
            "/api/auth/activate", "/api/auth/activate/resend", "/api/auth/google/id-token",
            "/api/auth/password-reset/request", "/api/auth/password-reset/confirm");
    /**
     * Donde se retiran las cookies de una sesión muerta. Solo aquí: si lo hiciera cualquier respuesta, una petición
     * lenta que salió antes de entrar borraría al volver la sesión recién abierta.
     */
    private static final Set<String> RETIRA_COOKIES = Set.of("/api/me", "/api/auth/logout");

    private final WebSessionService sessions;
    private final Set<String> ownOrigins;

    public WebSessionFilter(WebSessionService sessions, @Value("${nexadrop.cors.allowed-origins}") String origenes,
            @Value("${nexadrop.storefront.base-url}") String web) {
        this.sessions = sessions;
        this.ownOrigins = Arrays.stream((origenes + "," + web).split(",")).map(String::trim).filter(o -> !o.isEmpty())
                .map(o -> o.replaceAll("/+$", "")).collect(Collectors.toUnmodifiableSet());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String path = RequestPath.de(req);
        return !path.startsWith("/api/") || path.startsWith("/api/v1/") || NO_SESSION.contains(path)
                || req.getHeader(HttpHeaders.AUTHORIZATION) != null || WebSessionCookies.read(req) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String id = WebSessionCookies.read(req);
        Optional<String> access = WebSessionService.looksLikeIdentifier(id)
                ? sessions.accessTokenOf(id)
                : Optional.empty();
        if (access.isEmpty()) {
            if (RETIRA_COOKIES.contains(RequestPath.de(req))) {
                WebSessionCookies.remove(res);
            }
            chain.doFilter(req, res);
            return;
        }
        if (RequestOrigin.changesSomething(req) && !isLegitimate(req, id)) {
            reject(req, res);
            return;
        }
        chain.doFilter(new WithToken(req, BEARER + access.get()), res);
    }

    private boolean isLegitimate(HttpServletRequest req, String id) {
        String received = req.getHeader(WebSessionCookies.CSRF_HEADER);
        return received != null && RequestOrigin.isOurs(req, ownOrigins)
                && MessageDigest.isEqual(WebSessionCookies.csrfOf(id).getBytes(StandardCharsets.US_ASCII),
                        received.getBytes(StandardCharsets.US_ASCII));
    }

    private static void reject(HttpServletRequest req, HttpServletResponse res) throws IOException {
        String code = ErrorCode.CSRF_REJECTED.name();
        res.setStatus(HttpServletResponse.SC_FORBIDDEN);
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        // Los mensajes de ErrorCode son constantes nuestras y ninguno lleva comillas dobles.
        res.getWriter().write("{\"code\":\"" + code + "\",\"message\":\""
                + ErrorCode.localize(code, RequestLanguage.de(req)) + "\"}");
    }

    /** La misma petición, con la cabecera que el navegador no conoce. */
    private static final class WithToken extends HttpServletRequestWrapper {

        private final String authorization;

        private WithToken(HttpServletRequest req, String authorization) {
            super(req);
            this.authorization = authorization;
        }

        @Override
        public String getHeader(String name) {
            return HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name) ? authorization : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name)
                    ? Collections.enumeration(List.of(authorization))
                    : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            Set<String> names = new LinkedHashSet<>(Collections.list(super.getHeaderNames()));
            names.add(HttpHeaders.AUTHORIZATION);
            return Collections.enumeration(names);
        }
    }
}
