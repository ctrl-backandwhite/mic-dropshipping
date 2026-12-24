package com.nx036.dropshipping.infrastructure.security.oauth;

import jakarta.servlet.ServletException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

class OAuthClientTargetFilterTest {

    private OAuthClientTargetFilter filter;
    private MockHttpServletResponse response;
    private MockFilterChain chain;

    @BeforeEach
    void setUp() {
        filter = new OAuthClientTargetFilter();
        response = new MockHttpServletResponse();
        chain = new MockFilterChain();
    }

    private MockHttpServletRequest peticion(String uri, String cliente) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setRequestURI(uri);
        if (cliente != null) {
            request.setParameter(OAuthClientTargetFilter.CLIENT_PARAMETER, cliente);
        }
        return request;
    }

    @Test
    void anotaLaAplicacionMovilAlArrancarElFlujo() throws ServletException, IOException {
        MockHttpServletRequest request = peticion("/oauth2/authorization/google", "mobile");

        filter.doFilter(request, response, chain);

        assertThat(OAuthClientTargetFilter.resolve(request)).isEqualTo(OAuthClientTarget.MOBILE);
    }

    /**
     * La sesión viaja a Redis serializada con sus clases. Con una nuestra dentro, el cambio de paquete del 24-dic-2026
     * daba 500 a quien estuviera entrando con Google durante el despliegue.
     */
    @Test
    void theSessionOnlyHoldsJdkTypes() throws ServletException, IOException {
        MockHttpServletRequest request = peticion("/oauth2/authorization/google", "mobile");
        request.setParameter(OAuthClientTargetFilter.NONCE_PARAMETER, "abc");

        filter.doFilter(request, response, chain);

        assertThat(Collections.list(request.getSession().getAttributeNames())).hasSize(2)
                .allSatisfy(name -> assertThat(request.getSession().getAttribute(name)).isInstanceOf(String.class));
    }

    @Test
    void sinParametroElClienteEsLaWeb() throws ServletException, IOException {
        MockHttpServletRequest request = peticion("/oauth2/authorization/google", null);

        filter.doFilter(request, response, chain);

        assertThat(OAuthClientTargetFilter.resolve(request)).isEqualTo(OAuthClientTarget.WEB);
    }

    @Test
    void unValorInventadoNoCambiaElDestino() throws ServletException, IOException {
        MockHttpServletRequest request = peticion("/oauth2/authorization/google", "https://atacante.example");

        filter.doFilter(request, response, chain);

        assertThat(OAuthClientTargetFilter.resolve(request)).isEqualTo(OAuthClientTarget.WEB);
    }

    @Test
    void elCallbackDelProveedorNoPuedeCambiarElDestinoDeUnFlujoEnMarcha() throws ServletException, IOException {
        // Un flujo arrancado desde la web debe terminar en la web. Si el parámetro se admitiera también
        // en la vuelta, bastaría con manipular esa URL para desviar los tokens a la aplicación.
        MockHttpServletRequest arranque = peticion("/oauth2/authorization/google", null);
        filter.doFilter(arranque, response, chain);

        MockHttpServletRequest vuelta = peticion("/login/oauth2/code/google", "mobile");
        vuelta.setSession(arranque.getSession());
        filter.doFilter(vuelta, response, new MockFilterChain());

        assertThat(OAuthClientTargetFilter.resolve(vuelta)).isEqualTo(OAuthClientTarget.WEB);
    }

    @Test
    void dejaPasarLaPeticionSiempre() throws ServletException, IOException {
        MockHttpServletRequest request = peticion("/api/me", null);
        MockFilterChain cadena = new MockFilterChain();

        filter.doFilter(request, response, cadena);

        assertThat(cadena.getRequest()).isSameAs(request);
    }

    @Test
    void desdeUnAndroidNoSeDevuelvenTestigosAlEsquemaDeLaApp() throws ServletException, IOException {
        // La app de Android usa el selector nativo; cualquier otra app del teléfono puede registrar nx036:// y
        // quedarse con los testigos de un flujo que ella misma abrió en el navegador.
        MockHttpServletRequest request = peticion("/oauth2/authorization/google", "mobile");
        request.addHeader("User-Agent",
                "Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 Chrome/140 Mobile");

        filter.doFilter(request, response, chain);

        assertThat(OAuthClientTargetFilter.resolve(request)).isEqualTo(OAuthClientTarget.WEB);
    }

    @Test
    void desdeUnIphoneElAccesoWebDeLaAppSigueValiendo() throws ServletException, IOException {
        MockHttpServletRequest request = peticion("/oauth2/authorization/google", "mobile");
        request.addHeader("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 26_0 like Mac OS X) Safari/604.1");

        filter.doFilter(request, response, chain);

        assertThat(OAuthClientTargetFilter.resolve(request)).isEqualTo(OAuthClientTarget.MOBILE);
    }
}
