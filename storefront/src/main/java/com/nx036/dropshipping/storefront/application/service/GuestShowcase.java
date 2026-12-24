package com.nx036.dropshipping.storefront.application.service;

import com.nx036.dropshipping.common.api.exception.SessionRequiredException;
import com.nx036.dropshipping.common.infrastructure.security.SecurityUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Cuánto catálogo se enseña sin cuenta. El listado completo exige sesión; los escaparates públicos (novedades,
 * más vendidos, categoría, etiqueta, búsqueda por imagen) dan al invitado SOLO la primera página y con un tope,
 * porque paginándolos se descargaba el catálogo entero.
 *
 * <p>El prerender de la web (testigo {@code X-Prerender-Token}, el mismo del limitador) recorre las páginas de
 * los más vendidos para saber qué fichas generar: se le trata como a una sesión.
 */
@Component
public class GuestShowcase {

    private static final String BUILD_HEADER = "X-Prerender-Token";
    private static final int LIMIT_WITH_SESSION = 100;

    private final String buildToken;

    public GuestShowcase(@Value("${nexadrop.ratelimit.build-token:}") String buildToken) {
        this.buildToken = buildToken;
    }

    /**
     * Página que se puede servir: con sesión, la pedida (hasta 100 filas); sin ella, solo la primera y hasta
     * {@code topeInvitado}.
     *
     * @throws SessionRequiredException si un invitado pide una página posterior a la primera
     */
    public PageRequest pagina(int page, int size, int guestLimit) {
        boolean guest = isGuest();
        if (guest && page > 0) {
            throw new SessionRequiredException();
        }
        int tope = guest ? guestLimit : LIMIT_WITH_SESSION;
        return PageRequest.of(Math.max(0, page), Math.clamp(size, 1, tope));
    }

    public boolean isGuest() {
        return SecurityUtils.currentSubject() == null && !isInternalBuild();
    }

    /** Comparación de tiempo constante, como la del limitador. */
    private boolean isInternalBuild() {
        if (buildToken == null || buildToken.isBlank()
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return false;
        }
        HttpServletRequest request = attributes.getRequest();
        String presented = request.getHeader(BUILD_HEADER);
        return presented != null && MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8),
                buildToken.getBytes(StandardCharsets.UTF_8));
    }
}
