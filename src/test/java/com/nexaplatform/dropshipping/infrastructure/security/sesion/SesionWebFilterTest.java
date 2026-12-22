package com.nexaplatform.dropshipping.infrastructure.security.sesion;

import com.nexaplatform.dropshipping.application.service.SesionWebService;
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
class SesionWebFilterTest {

    private static final String ID = "A".repeat(43);

    @Mock
    private SesionWebService sesiones;

    private SesionWebFilter filtro;
    private MockHttpServletResponse res;
    private MockFilterChain cadena;

    @BeforeEach
    void prepara() {
        filtro = new SesionWebFilter(sesiones, "https://nx036.com, https://otro.nx036.com", "https://nx036.com/");
        res = new MockHttpServletResponse();
        cadena = new MockFilterChain();
        lenient().when(sesiones.accesoDe(ID)).thenReturn(Optional.of("testigo"));
    }

    private static MockHttpServletRequest peticion(String metodo, String ruta, String id) {
        MockHttpServletRequest req = new MockHttpServletRequest(metodo, ruta);
        req.setCookies(new Cookie(CookiesDeSesionWeb.SESION, id));
        return req;
    }

    private String autorizacionQueLlega() {
        return ((HttpServletRequest) cadena.getRequest()).getHeader("authorization");
    }

    @Test
    @DisplayName("una lectura con cookie llega con el Bearer puesto, por cualquiera de las formas de leerlo")
    void ponElBearer() throws Exception {
        filtro.doFilter(peticion("GET", "/api/me/orders", ID), res, cadena);

        HttpServletRequest llega = (HttpServletRequest) cadena.getRequest();
        assertThat(llega.getHeader("Authorization")).isEqualTo("Bearer testigo");
        assertThat(Collections.list(llega.getHeaders("Authorization"))).containsExactly("Bearer testigo");
        assertThat(Collections.list(llega.getHeaderNames())).contains("Authorization");
    }

    @Test
    @DisplayName("quien ya trae Authorization (la app, un script) no pasa por la cookie")
    void elBearerDeLaAppManda() throws Exception {
        MockHttpServletRequest req = peticion("POST", "/api/me/orders", ID);
        req.addHeader("Authorization", "Bearer de-la-app");

        filtro.doFilter(req, res, cadena);

        assertThat(autorizacionQueLlega()).isEqualTo("Bearer de-la-app");
        verify(sesiones, never()).accesoDe(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/partner/orders", "/api/auth/login", "/api/auth/refresh", "/oauth2/token"})
    @DisplayName("socios, acceso y servidor de autorización no usan la cookie")
    void rutasQueNoLaUsan(String ruta) throws Exception {
        filtro.doFilter(peticion("POST", ruta, ID), res, cadena);

        assertThat(autorizacionQueLlega()).isNull();
    }

    @Test
    @DisplayName("una escritura desde nuestra web con su testigo pasa")
    void escrituraLegitima() throws Exception {
        MockHttpServletRequest req = peticion("POST", "/api/me/orders", ID);
        req.addHeader("Sec-Fetch-Site", "same-origin");
        req.addHeader(CookiesDeSesionWeb.CABECERA_CSRF, CookiesDeSesionWeb.csrfDe(ID));

        filtro.doFilter(req, res, cadena);

        assertThat(autorizacionQueLlega()).isEqualTo("Bearer testigo");
    }

    @Test
    @DisplayName("sin el testigo CSRF, o con el de otra sesión, la escritura se rechaza en el idioma de quien mira")
    void escrituraSinTestigo() throws Exception {
        MockHttpServletRequest req = peticion("DELETE", "/api/me/addresses/1", ID);
        req.addHeader("Sec-Fetch-Site", "same-origin");
        req.addHeader("X-Lang", "en");
        req.addHeader(CookiesDeSesionWeb.CABECERA_CSRF, CookiesDeSesionWeb.csrfDe("B".repeat(43)));

        filtro.doFilter(req, res, cadena);

        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("CSRF_REJECTED").contains("Reload the page");
        assertThat(cadena.getRequest()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"cross-site", "same-site", "none"})
    @DisplayName("una escritura que no sale de nuestro origen se rechaza aunque traiga el testigo")
    void escrituraDeOtroSitio(String sitio) throws Exception {
        MockHttpServletRequest req = peticion("POST", "/api/me/orders", ID);
        req.addHeader("Sec-Fetch-Site", sitio);
        req.addHeader(CookiesDeSesionWeb.CABECERA_CSRF, CookiesDeSesionWeb.csrfDe(ID));

        filtro.doFilter(req, res, cadena);

        assertThat(res.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("sin Sec-Fetch-Site decide Origin, y sin ninguna de las dos se rechaza")
    void navegadorAntiguo() throws Exception {
        MockHttpServletRequest conOrigen = peticion("PUT", "/api/me", ID);
        conOrigen.addHeader("Origin", "https://nx036.com");
        conOrigen.addHeader(CookiesDeSesionWeb.CABECERA_CSRF, CookiesDeSesionWeb.csrfDe(ID));
        filtro.doFilter(conOrigen, res, cadena);
        assertThat(autorizacionQueLlega()).isEqualTo("Bearer testigo");

        MockHttpServletRequest sinNada = peticion("PUT", "/api/me", ID);
        sinNada.addHeader(CookiesDeSesionWeb.CABECERA_CSRF, CookiesDeSesionWeb.csrfDe(ID));
        filtro.doFilter(sinNada, res, new MockFilterChain());
        assertThat(res.getStatus()).isEqualTo(403);
    }

    /** Si cualquier respuesta retirara las cookies, una petición lenta borraría la sesión recién abierta. */
    @Test
    @DisplayName("una sesión muerta sigue como anónima, y solo /api/me retira las cookies")
    void sesionMuerta() throws Exception {
        String muerta = "C".repeat(43);
        lenient().when(sesiones.accesoDe(muerta)).thenReturn(Optional.empty());

        filtro.doFilter(peticion("GET", "/api/catalog/home/sections", muerta), res, cadena);
        assertThat(autorizacionQueLlega()).isNull();
        assertThat(res.getHeaders("Set-Cookie")).isEmpty();

        filtro.doFilter(peticion("GET", "/api/me", muerta), res, new MockFilterChain());
        assertThat(res.getHeaders("Set-Cookie")).hasSize(2).allMatch(c -> c.contains("Max-Age=0"));
    }

    /**
     * Hubo un tope de cookies muertas por IP que, al agotarse, dejaba fuera también a las buenas: en una oficina, un
     * navegador con la sesión caducada desconectaba a los demás. Lo encontró sec_sesion.py el 22-dic-2026.
     */
    @Test
    @DisplayName("cien cookies muertas desde una IP no dejan fuera a quien sí tiene sesión en ella")
    void lasMuertasNoEchanALasVivas() throws Exception {
        String muerta = "D".repeat(43);
        lenient().when(sesiones.accesoDe(muerta)).thenReturn(Optional.empty());
        for (int i = 0; i < 100; i++) {
            filtro.doFilter(peticion("GET", "/api/me", muerta), res, new MockFilterChain());
        }

        filtro.doFilter(peticion("GET", "/api/me", ID), res, cadena);

        assertThat(autorizacionQueLlega()).isEqualTo("Bearer testigo");
    }

    @Test
    @DisplayName("lo que no tiene forma de identificador no llega a la base")
    void formaExtrana() throws Exception {
        filtro.doFilter(peticion("GET", "/api/me", "x' or 1=1"), res, cadena);

        verify(sesiones, never()).accesoDe(any());
    }

    @Test
    @DisplayName("la cookie de sesión no la puede leer un script, y las dos quedan atadas a este dominio")
    void atributosDeLasCookies() {
        CookiesDeSesionWeb.pon(res, ID);

        assertThat(res.getHeaders("Set-Cookie")).hasSize(2)
                .allMatch(c -> c.startsWith("__Host-") && c.contains("Secure") && c.contains("SameSite=Strict")
                        && c.contains("Path=/") && !c.contains("Domain") && c.contains("Max-Age=604800"));
        assertThat(res.getHeaders("Set-Cookie").get(0)).contains("HttpOnly");
        assertThat(res.getHeaders("Set-Cookie").get(1)).doesNotContain("HttpOnly").doesNotContain(ID);
    }
}
