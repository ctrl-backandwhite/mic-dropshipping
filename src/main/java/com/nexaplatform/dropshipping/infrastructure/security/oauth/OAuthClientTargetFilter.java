package com.nexaplatform.dropshipping.infrastructure.security.oauth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Recuerda qué cliente inició el login social.
 *
 * <p>El flujo sale del servidor hacia el proveedor y vuelve por otra petición distinta, así que el
 * parámetro {@code ?client=} de la llamada inicial se habría perdido para cuando hay que decidir a dónde
 * devolver los tokens. Se guarda en la sesión del flujo OAuth2, que es la misma que ya usa el manejador de
 * éxito para el enlace de cuentas pendiente.
 *
 * <p>Solo actúa al <b>arrancar</b> la autorización. En el callback del proveedor no se toca nada: si un
 * atacante añadiera el parámetro allí, cambiaría el destino de un flujo ya en marcha.
 */
@Slf4j
public class OAuthClientTargetFilter extends OncePerRequestFilter {

    /** Atributo de sesión donde viaja el cliente de origen durante el flujo. */
    public static final String CLIENT_TARGET_ATTRIBUTE = "OAUTH_CLIENT_TARGET";

    /** Parámetro con el que el cliente se identifica al arrancar el flujo. */
    public static final String CLIENT_PARAMETER = "client";

    /**
     * Atributo de sesión donde viaja el testigo de un solo uso del flujo.
     *
     * <p>Lo genera el CLIENTE antes de salir hacia el proveedor y lo guarda en su propia pestaña; aquí
     * solo se recuerda para devolvérselo al terminar. Es lo que le permite distinguir «vengo de un flujo
     * que yo empecé» de «alguien me ha mandado un enlace con unos tokens dentro», que antes no podía:
     * la única comprobación posible era que los tokens tuvieran FORMA de JWT.
     */
    public static final String NONCE_ATTRIBUTE = "OAUTH_FLOW_NONCE";

    /** Atributo de sesión: la web que arrancó el flujo espera la sesión en una cookie. */
    static final String COOKIE_ATTRIBUTE = "OAUTH_SESION_EN_COOKIE";

    /** Parámetro con el que el cliente aporta su testigo al arrancar el flujo. */
    public static final String NONCE_PARAMETER = "nonce";

    private static final String AUTHORIZATION_PATH = "/oauth2/authorization/";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getRequestURI().contains(AUTHORIZATION_PATH)) {
            OAuthClientTarget target = destino(request);
            request.getSession(true).setAttribute(CLIENT_TARGET_ATTRIBUTE, target);
            // La web nueva se identifica (`client=web`) y recibe la sesión en una cookie. La que aún no lo hace la
            // recibe en la dirección, como antes: las dos conviven mientras se despliega.
            request.getSession(true).setAttribute(COOKIE_ATTRIBUTE,
                    OAuthClientTarget.WEB.code().equals(request.getParameter(CLIENT_PARAMETER)));
            // El testigo se anota SOLO aquí, al arrancar, por el mismo motivo que el cliente de origen:
            // aceptarlo en el callback dejaría que un tercero fijara el de un flujo ya en marcha.
            String nonce = request.getParameter(NONCE_PARAMETER);
            if (nonce != null && !nonce.isBlank()) {
                request.getSession(true).setAttribute(NONCE_ATTRIBUTE, nonce);
            }
            log.debug("::> [OAUTH2] Inicio de login social desde el cliente {}", target.code());
        }
        chain.doFilter(request, response);
    }

    /**
     * El destino que pide el cliente, salvo que un Android pida volver a la app: la de Android entra con el selector
     * nativo, y {@code nx036://} lo puede registrar cualquier otra app del teléfono, que recibiría los testigos. El
     * flujo web de la app queda para iOS y Expo Go.
     */
    private static OAuthClientTarget destino(HttpServletRequest request) {
        OAuthClientTarget pedido = OAuthClientTarget.from(request.getParameter(CLIENT_PARAMETER));
        String agente = request.getHeader(HttpHeaders.USER_AGENT);
        return pedido == OAuthClientTarget.MOBILE && agente != null && agente.contains("Android")
                ? OAuthClientTarget.WEB
                : pedido;
    }

    /**
     * Testigo guardado al arrancar el flujo, y lo CONSUME: un testigo vale una vez.
     *
     * <p>Dejarlo en la sesión permitiría reutilizar un destino de éxito ya emitido.
     */
    public static String consumeNonce(HttpServletRequest request) {
        if (request.getSession(false) == null) {
            return null;
        }
        Object stored = request.getSession(false).getAttribute(NONCE_ATTRIBUTE);
        request.getSession(false).removeAttribute(NONCE_ATTRIBUTE);
        return stored instanceof String nonce ? nonce : null;
    }

    /** ¿Quiere la web que arrancó el flujo la sesión en una cookie, sin testigos en la dirección? */
    public static boolean quiereCookie(HttpServletRequest request) {
        return request.getSession(false) != null
                && Boolean.TRUE.equals(request.getSession(false).getAttribute(COOKIE_ATTRIBUTE));
    }

    /** Cliente guardado al arrancar el flujo; {@link OAuthClientTarget#WEB} si no hay nada anotado. */
    public static OAuthClientTarget resolve(HttpServletRequest request) {
        if (request.getSession(false) == null) {
            return OAuthClientTarget.WEB;
        }
        Object stored = request.getSession(false).getAttribute(CLIENT_TARGET_ATTRIBUTE);
        return stored instanceof OAuthClientTarget target ? target : OAuthClientTarget.WEB;
    }
}
