package com.nx036.dropshipping.identity.infrastructure.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * La exención de la COMPILACIÓN del front.
 *
 * <p>Prerenderizar fichas es, visto desde el limitador, exactamente lo que la regla del escaparate
 * existe para frenar: un volcado del catálogo a toda velocidad. Con 100 peticiones por minuto no
 * cabían más de unas quince fichas, y las demás se escribían con una página de error dentro mientras
 * la compilación terminaba en verde.
 *
 * <p>Lo que se certifica aquí no es solo que la exención funcione, sino DÓNDE deja de funcionar: es
 * una puerta en la defensa contra el volcado del catálogo y solo puede abrirse en un sitio.
 */
class RateLimitBuildExemptionTest {

    private static final String TOKEN = "testigo-de-compilacion-0123456789";
    private static final String HEADER = "X-Prerender-Token";
    private static final String PRODUCT_SHEET = "/api/catalog/products/gorro-de-lana";

    private RateLimitFilter filter;

    @BeforeEach
    void setUp() {
        filter = new RateLimitFilter();
        ReflectionTestUtils.setField(filter, "buildToken", TOKEN);
        ReflectionTestUtils.setField(filter, "buildCapacity", 1200L);
    }

    /** Devuelve el estado de la respuesta tras pasar la petición por el filtro. */
    private MockHttpServletResponse passes(String method, String path, String token) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr("10.9.9.9");
        if (token != null) {
            request.addHeader(HEADER, token);
        }
        MockHttpServletResponse reply = new MockHttpServletResponse();
        filter.doFilter(request, reply, mock(FilterChain.class));
        return reply;
    }

    @Test
    @DisplayName("con el testigo correcto la compilación pasa de las 100 del escaparate")
    void with_token_goes_beyond_the_storefront_quota() throws Exception {
        for (int i = 0; i < 150; i++) {
            assertThat(passes("GET", PRODUCT_SHEET, TOKEN).getStatus())
                    .as("cortada en la petición %d, que es justo lo que se venía a arreglar", i).isEqualTo(200);
        }
        assertThat(passes("GET", PRODUCT_SHEET, TOKEN).getHeader("X-RateLimit-Policy")).isEqualTo("build.prerender");
    }

    /** Sigue siendo un cupo, no la ausencia de límite: el día que el testigo se filtre, eso es lo que queda. */
    @Test
    @DisplayName("el cupo de la compilación también se acaba")
    void the_build_quota_also_runs_out() throws Exception {
        ReflectionTestUtils.setField(filter, "buildCapacity", 3L);

        for (int i = 0; i < 3; i++) {
            assertThat(passes("GET", PRODUCT_SHEET, TOKEN).getStatus()).isEqualTo(200);
        }

        assertThat(passes("GET", PRODUCT_SHEET, TOKEN).getStatus()).isEqualTo(429);
    }

    @Test
    @DisplayName("sin testigo se sigue aplicando el límite del escaparate")
    void without_token_the_storefront_applies() throws Exception {
        for (int i = 0; i < 100; i++) {
            assertThat(passes("GET", PRODUCT_SHEET, null).getStatus()).isEqualTo(200);
        }

        MockHttpServletResponse throttled = passes("GET", PRODUCT_SHEET, null);
        assertThat(throttled.getStatus()).isEqualTo(429);
        assertThat(throttled.getHeader("X-RateLimit-Policy")).isEqualTo("storefront.web");
    }

    @Test
    @DisplayName("un testigo que no es el bueno no exime de nada")
    void wrong_token_does_not_exempt() throws Exception {
        for (int i = 0; i < 100; i++) {
            passes("GET", PRODUCT_SHEET, "no-es-este");
        }

        assertThat(passes("GET", PRODUCT_SHEET, "no-es-este").getStatus()).isEqualTo(429);
    }

    /**
     * El testigo no puede abrir un camino que ESCRIBA. Si abriera, dejaría de ser una palanca de cupo
     * para convertirse en una llave: cualquiera con él podría crear cuentas sin freno.
     */
    @Test
    @DisplayName("el testigo no sirve para nada que no sea un GET")
    void the_token_is_not_valid_for_writing() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertThat(passes("POST", "/api/auth/register", TOKEN).getStatus()).isEqualTo(200);
        }

        MockHttpServletResponse throttled = passes("POST", "/api/auth/register", TOKEN);
        assertThat(throttled.getStatus()).isEqualTo(429);
        assertThat(throttled.getHeader("X-RateLimit-Policy")).isEqualTo("auth.register");
    }

    /** Y tampoco un camino fuera del escaparate: la autenticación conserva sus propias reglas. */
    @Test
    @DisplayName("el testigo no toca las reglas de autenticación")
    void the_token_does_not_touch_authentication() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertThat(passes("GET", "/api/auth/login", TOKEN).getStatus()).isEqualTo(200);
        }

        assertThat(passes("GET", "/api/auth/login", TOKEN).getStatus()).isEqualTo(429);
    }

    /** Sin testigo configurado la puerta ni existe: es el estado de cualquier entorno que no compile. */
    @Test
    @DisplayName("con el testigo sin configurar, la cabecera no vale nada")
    void without_configuration_the_header_is_not_valid() throws Exception {
        ReflectionTestUtils.setField(filter, "buildToken", "");

        for (int i = 0; i < 100; i++) {
            passes("GET", PRODUCT_SHEET, "");
        }

        assertThat(passes("GET", PRODUCT_SHEET, "").getStatus()).isEqualTo(429);
    }
}
