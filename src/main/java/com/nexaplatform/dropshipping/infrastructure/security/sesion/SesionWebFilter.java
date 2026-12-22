package com.nexaplatform.dropshipping.infrastructure.security.sesion;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.application.service.SesionWebService;
import com.nexaplatform.dropshipping.infrastructure.security.ClientIpResolver;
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
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Convierte la cookie de la web en el {@code Authorization: Bearer} que el resto del servidor ya entiende.
 *
 * <p>El testigo se recupera de la base ({@link SesionWebService}) y se añade a la petición DENTRO del servidor. Así la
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
public class SesionWebFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";
    /** Cookies desconocidas que se le consultan a la base por IP y minuto antes de dejar de consultarlas. */
    private static final int DESCONOCIDAS_POR_MINUTO = 60;
    /** Aquí todavía no hay sesión que usar, y un testigo de más haría fallar el acceso. */
    private static final Set<String> SIN_SESION = Set.of("/api/auth/login", "/api/auth/refresh", "/api/auth/register",
            "/api/auth/activate", "/api/auth/activate/resend", "/api/auth/google/id-token",
            "/api/auth/password-reset/request", "/api/auth/password-reset/confirm");
    /**
     * Donde se retiran las cookies de una sesión muerta. Solo aquí: si lo hiciera cualquier respuesta, una petición
     * lenta que salió antes de entrar borraría al volver la sesión recién abierta.
     */
    private static final Set<String> RETIRA_COOKIES = Set.of("/api/me", "/api/auth/logout");

    private final SesionWebService sesiones;
    /** Fallos por IP en el último minuto. En memoria a propósito: va en cada petición y no merece un viaje a Redis. */
    private final Cache<String, AtomicInteger> desconocidas = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(1)).maximumSize(10_000).build();
    private final Set<String> origenesPropios;
    private final int proxiesDeConfianza;

    public SesionWebFilter(SesionWebService sesiones, @Value("${nexadrop.cors.allowed-origins}") String origenes,
            @Value("${nexadrop.storefront.base-url}") String web,
            @Value("${nexadrop.security.trusted-proxy-count:1}") int proxiesDeConfianza) {
        this.sesiones = sesiones;
        this.proxiesDeConfianza = proxiesDeConfianza;
        this.origenesPropios = Arrays.stream((origenes + "," + web).split(",")).map(String::trim)
                .filter(o -> !o.isEmpty()).map(o -> o.replaceAll("/+$", "")).collect(Collectors.toUnmodifiableSet());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String ruta = req.getRequestURI();
        return !ruta.startsWith("/api/") || ruta.startsWith("/api/v1/") || SIN_SESION.contains(ruta)
                || req.getHeader(HttpHeaders.AUTHORIZATION) != null || CookiesDeSesionWeb.lee(req) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String id = CookiesDeSesionWeb.lee(req);
        Optional<String> acceso = accesoDe(id, req);
        if (acceso.isEmpty()) {
            if (RETIRA_COOKIES.contains(req.getRequestURI())) {
                CookiesDeSesionWeb.quita(res);
            }
            chain.doFilter(req, res);
            return;
        }
        if (OrigenDeLaPeticion.cambiaAlgo(req) && !esLegitima(req, id)) {
            rechaza(req, res);
            return;
        }
        chain.doFilter(new ConTestigo(req, BEARER + acceso.get()), res);
    }

    /** Con cookies inventadas se podría tener a la base buscando sin parar: pasado el cupo, ni se mira. */
    private Optional<String> accesoDe(String id, HttpServletRequest req) {
        if (!SesionWebService.pareceIdentificador(id)) {
            return Optional.empty();
        }
        String ip = ClientIpResolver.resolve(req, proxiesDeConfianza);
        AtomicInteger fallos = desconocidas.getIfPresent(ip);
        if (fallos != null && fallos.get() >= DESCONOCIDAS_POR_MINUTO) {
            return Optional.empty();
        }
        Optional<String> acceso = sesiones.accesoDe(id);
        if (acceso.isEmpty()) {
            desconocidas.get(ip, k -> new AtomicInteger()).incrementAndGet();
        }
        return acceso;
    }

    private boolean esLegitima(HttpServletRequest req, String id) {
        String recibido = req.getHeader(CookiesDeSesionWeb.CABECERA_CSRF);
        return recibido != null && OrigenDeLaPeticion.esNuestro(req, origenesPropios)
                && MessageDigest.isEqual(CookiesDeSesionWeb.csrfDe(id).getBytes(StandardCharsets.US_ASCII),
                        recibido.getBytes(StandardCharsets.US_ASCII));
    }

    private static void rechaza(HttpServletRequest req, HttpServletResponse res) throws IOException {
        String code = ErrorCode.CSRF_REJECTED.name();
        String idioma = req.getHeader("X-Lang") != null ? req.getHeader("X-Lang") : req.getHeader("Accept-Language");
        res.setStatus(HttpServletResponse.SC_FORBIDDEN);
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        // Los mensajes de ErrorCode son constantes nuestras y ninguno lleva comillas dobles.
        res.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + ErrorCode.localize(code, idioma) + "\"}");
    }

    /** La misma petición, con la cabecera que el navegador no conoce. */
    private static final class ConTestigo extends HttpServletRequestWrapper {

        private final String autorizacion;

        private ConTestigo(HttpServletRequest req, String autorizacion) {
            super(req);
            this.autorizacion = autorizacion;
        }

        @Override
        public String getHeader(String nombre) {
            return HttpHeaders.AUTHORIZATION.equalsIgnoreCase(nombre) ? autorizacion : super.getHeader(nombre);
        }

        @Override
        public Enumeration<String> getHeaders(String nombre) {
            return HttpHeaders.AUTHORIZATION.equalsIgnoreCase(nombre)
                    ? Collections.enumeration(List.of(autorizacion))
                    : super.getHeaders(nombre);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            Set<String> nombres = new LinkedHashSet<>(Collections.list(super.getHeaderNames()));
            nombres.add(HttpHeaders.AUTHORIZATION);
            return Collections.enumeration(nombres);
        }
    }
}
