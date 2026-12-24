package com.nx036.dropshipping.identity.infrastructure.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentCaptor.forClass;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * El filtro esconde la cookie de sesión a las rutas sin estado, que es lo que evitaba el
 * {@code IllegalStateException: Session was invalidated} al cerrar la respuesta.
 */
class CookielessApiFilterTest {

    private final CookielessApiFilter subject = new CookielessApiFilter();

    /** Deja pasar la petición y devuelve la que de verdad ha visto el resto de la cadena. */
    private HttpServletRequest through(MockHttpServletRequest request) throws Exception {
        FilterChain chain = mock(FilterChain.class);
        subject.doFilter(request, new MockHttpServletResponse(), chain);
        var captor = forClass(HttpServletRequest.class);
        verify(chain).doFilter(captor.capture(), org.mockito.ArgumentMatchers.any());
        return captor.getValue();
    }

    private MockHttpServletRequest peticion(String uri, Cookie... cookies) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setRequestURI(uri);
        // setCookies ya deriva por su cuenta la cabecera Cookie; añadirla a mano la duplicaría.
        request.setCookies(cookies);
        return request;
    }

    @Test
    @DisplayName("en la API la cookie de sesión no llega: ni en getCookies, ni en la cabecera, ni como id pedido")
    void hidesTheCookieOnTheApi() throws Exception {
        HttpServletRequest seen = through(
                peticion("/api/catalog/products", new Cookie("SESSION", "abc"), new Cookie("XSRF-TOKEN", "xyz")));

        assertThat(seen.getCookies()).extracting(Cookie::getName).containsExactly("XSRF-TOKEN");
        assertThat(seen.getHeader("Cookie")).isEqualTo("XSRF-TOKEN=xyz");
        assertThat(Collections.list(seen.getHeaders("Cookie"))).containsExactly("XSRF-TOKEN=xyz");
        assertThat(seen.getRequestedSessionId()).isNull();
        assertThat(seen.isRequestedSessionIdValid()).isFalse();
    }

    @Test
    @DisplayName("si la sesión era la única cookie, no se manda una cabecera vacía")
    void noHeaderWhenOnlyTheSessionWasThere() throws Exception {
        HttpServletRequest seen = through(peticion("/api/me", new Cookie("SESSION", "abc")));

        assertThat(seen.getCookies()).isEmpty();
        assertThat(seen.getHeader("Cookie")).isNull();
        assertThat(Collections.list(seen.getHeaders("Cookie"))).isEmpty();
    }

    @Test
    @DisplayName("el acceso sí ve la sesión: ahí se cierra el enlace pendiente con Google")
    void loginKeepsTheSession() throws Exception {
        HttpServletRequest seen = through(peticion(CookielessApiFilter.LOGIN, new Cookie("SESSION", "abc")));

        assertThat(seen.getCookies()).extracting(Cookie::getName).containsExactly("SESSION");
        assertThat(seen.getHeader("Cookie")).isEqualTo("SESSION=abc");
    }

    @Test
    @DisplayName("fuera de la API no se toca nada: el flujo OAuth2 necesita su sesión")
    void outsideTheApiNothingIsTouched() throws Exception {
        HttpServletRequest seen = through(peticion("/oauth2/authorization/google", new Cookie("SESSION", "abc")));

        assertThat(seen.getCookies()).extracting(Cookie::getName).containsExactly("SESSION");
    }

    @Test
    @DisplayName("una petición de API sin cookies pasa sin romperse")
    void noCookiesDoesNotBreak() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/geo");
        request.setRequestURI("/api/geo");

        HttpServletRequest seen = through(request);

        assertThat(seen.getCookies()).isNull();
        assertThat(seen.getRequestedSessionId()).isNull();
    }
}
