package com.nx036.dropshipping.identity.infrastructure.security.sesion;

import com.nx036.dropshipping.identity.application.service.WebSessionService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Collections;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** La cookie de la web se convierte en Bearer dentro del servidor, y nadie de fuera puede aprovecharla. */
@ExtendWith(MockitoExtension.class)
class WebSessionFilterTest {

    private static final String ID = "A".repeat(43);

    @Mock
    private WebSessionService sessions;

    private WebSessionFilter filter;
    private MockHttpServletResponse res;
    private MockFilterChain chain;

    @BeforeEach
    void setUp() {
        filter = new WebSessionFilter(sessions, "https://nx036.com, https://otro.nx036.com", "https://nx036.com/");
        res = new MockHttpServletResponse();
        chain = new MockFilterChain();
        lenient().when(sessions.accessTokenOf(ID)).thenReturn(Optional.of("testigo"));
    }

    private static MockHttpServletRequest peticion(String method, String path, String id) {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.setCookies(new Cookie(WebSessionCookies.SESION, id));
        return req;
    }

    private String incomingAuthorization() {
        return ((HttpServletRequest) chain.getRequest()).getHeader("authorization");
    }

    @Test
    @DisplayName("una lectura con cookie llega con el Bearer puesto, por cualquiera de las formas de leerlo")
    void setsTheBearer() throws Exception {
        filter.doFilter(peticion("GET", "/api/me/orders", ID), res, chain);

        HttpServletRequest incoming = (HttpServletRequest) chain.getRequest();
        assertThat(incoming.getHeader("Authorization")).isEqualTo("Bearer testigo");
        assertThat(Collections.list(incoming.getHeaders("Authorization"))).containsExactly("Bearer testigo");
        assertThat(Collections.list(incoming.getHeaderNames())).contains("Authorization");
    }

    @Test
    @DisplayName("quien ya trae Authorization (la app, un script) no pasa por la cookie")
    void theAppBearerTakesPrecedence() throws Exception {
        MockHttpServletRequest req = peticion("POST", "/api/me/orders", ID);
        req.addHeader("Authorization", "Bearer de-la-app");

        filter.doFilter(req, res, chain);

        assertThat(incomingAuthorization()).isEqualTo("Bearer de-la-app");
        verify(sessions, never()).accessTokenOf(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/partner/orders", "/api/auth/login", "/api/auth/refresh", "/oauth2/token"})
    @DisplayName("socios, acceso y servidor de autorización no usan la cookie")
    void routesThatDoNotUseIt(String path) throws Exception {
        filter.doFilter(peticion("POST", path, ID), res, chain);

        assertThat(incomingAuthorization()).isNull();
    }

    @Test
    @DisplayName("una escritura desde nuestra web con su testigo pasa")
    void legitimateWrite() throws Exception {
        MockHttpServletRequest req = peticion("POST", "/api/me/orders", ID);
        req.addHeader("Sec-Fetch-Site", "same-origin");
        req.addHeader(WebSessionCookies.CSRF_HEADER, WebSessionCookies.csrfDe(ID));

        filter.doFilter(req, res, chain);

        assertThat(incomingAuthorization()).isEqualTo("Bearer testigo");
    }

    @Test
    @DisplayName("sin el testigo CSRF, o con el de otra sesión, la escritura se rechaza en el idioma de quien mira")
    void writeWithoutToken() throws Exception {
        MockHttpServletRequest req = peticion("DELETE", "/api/me/addresses/1", ID);
        req.addHeader("Sec-Fetch-Site", "same-origin");
        req.addHeader("X-Lang", "en");
        req.addHeader(WebSessionCookies.CSRF_HEADER, WebSessionCookies.csrfDe("B".repeat(43)));

        filter.doFilter(req, res, chain);

        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("CSRF_REJECTED").contains("Reload the page");
        assertThat(chain.getRequest()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"cross-site", "same-site", "none"})
    @DisplayName("una escritura que no sale de nuestro origen se rechaza aunque traiga el testigo")
    void crossSiteWrite(String site) throws Exception {
        MockHttpServletRequest req = peticion("POST", "/api/me/orders", ID);
        req.addHeader("Sec-Fetch-Site", site);
        req.addHeader(WebSessionCookies.CSRF_HEADER, WebSessionCookies.csrfDe(ID));

        filter.doFilter(req, res, chain);

        assertThat(res.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("sin Sec-Fetch-Site decide Origin, y sin ninguna de las dos se rechaza")
    void oldBrowser() throws Exception {
        MockHttpServletRequest withOrigin = peticion("PUT", "/api/me", ID);
        withOrigin.addHeader("Origin", "https://nx036.com");
        withOrigin.addHeader(WebSessionCookies.CSRF_HEADER, WebSessionCookies.csrfDe(ID));
        filter.doFilter(withOrigin, res, chain);
        assertThat(incomingAuthorization()).isEqualTo("Bearer testigo");

        MockHttpServletRequest withNothing = peticion("PUT", "/api/me", ID);
        withNothing.addHeader(WebSessionCookies.CSRF_HEADER, WebSessionCookies.csrfDe(ID));
        filter.doFilter(withNothing, res, new MockFilterChain());
        assertThat(res.getStatus()).isEqualTo(403);
    }

    /** Si cualquier respuesta retirara las cookies, una petición lenta borraría la sesión recién abierta. */
    @Test
    @DisplayName("una sesión muerta sigue como anónima, y solo /api/me retira las cookies")
    void deadSession() throws Exception {
        String dead = "C".repeat(43);
        lenient().when(sessions.accessTokenOf(dead)).thenReturn(Optional.empty());

        filter.doFilter(peticion("GET", "/api/catalog/home/sections", dead), res, chain);
        assertThat(incomingAuthorization()).isNull();
        assertThat(res.getHeaders("Set-Cookie")).isEmpty();

        filter.doFilter(peticion("GET", "/api/me", dead), res, new MockFilterChain());
        assertThat(res.getHeaders("Set-Cookie")).hasSize(2).allMatch(c -> c.contains("Max-Age=0"));
    }

    /**
     * Hubo un tope de cookies muertas por IP que, al agotarse, dejaba fuera también a las buenas: en una oficina, un
     * navegador con la sesión caducada desconectaba a los demás. Lo encontró sec_sesion.py el 22-dic-2026.
     */
    @Test
    @DisplayName("cien cookies muertas desde una IP no dejan fuera a quien sí tiene sesión en ella")
    void deadOnesDoNotEvictLiveOnes() throws Exception {
        String dead = "D".repeat(43);
        lenient().when(sessions.accessTokenOf(dead)).thenReturn(Optional.empty());
        for (int i = 0; i < 100; i++) {
            filter.doFilter(peticion("GET", "/api/me", dead), res, new MockFilterChain());
        }

        filter.doFilter(peticion("GET", "/api/me", ID), res, chain);

        assertThat(incomingAuthorization()).isEqualTo("Bearer testigo");
    }

    @Test
    @DisplayName("lo que no tiene forma de identificador no llega a la base")
    void unusualShape() throws Exception {
        filter.doFilter(peticion("GET", "/api/me", "x' or 1=1"), res, chain);

        verify(sessions, never()).accessTokenOf(any());
    }

    @Test
    @DisplayName("la cookie de sesión no la puede leer un script, y las dos quedan atadas a este dominio")
    void cookieAttributes() {
        WebSessionCookies.put(res, ID);

        assertThat(res.getHeaders("Set-Cookie")).hasSize(2)
                .allMatch(c -> c.startsWith("__Host-") && c.contains("Secure") && c.contains("SameSite=Strict")
                        && c.contains("Path=/") && !c.contains("Domain") && c.contains("Max-Age=604800"));
        assertThat(res.getHeaders("Set-Cookie").get(0)).contains("HttpOnly");
        assertThat(res.getHeaders("Set-Cookie").get(1)).doesNotContain("HttpOnly").doesNotContain(ID);
    }
}
