package com.nx036.dropshipping.infrastructure.security;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nx036.dropshipping.common.infrastructure.security.ClientIpResolver;
import com.nx036.dropshipping.common.infrastructure.security.GeolocalizacionDelCdn;
import com.nx036.dropshipping.common.infrastructure.security.RutaIndescifrableFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class IpDelClienteYRutaTest {

    private static MockHttpServletRequest conCabeceras(String prueba) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/register");
        req.setRemoteAddr("10.0.0.1");
        req.addHeader("CF-Connecting-IP", "203.0.114.7");
        req.addHeader("X-Forwarded-For", "198.51.101.9, 172.70.1.1");
        if (prueba != null) {
            req.addHeader(GeolocalizacionDelCdn.HEADER_CDN, prueba);
        }
        return req;
    }

    private static GeolocalizacionDelCdn cdnCon(String secreto) {
        GeolocalizacionDelCdn cdn = new GeolocalizacionDelCdn();
        ReflectionTestUtils.setField(cdn, "secreto", secreto);
        return cdn;
    }

    @Test
    @DisplayName("sin la prueba del CDN no se cree CF-Connecting-IP: cuenta la IP que añade el proxy")
    void sinPrueba() {
        GeolocalizacionDelCdn cdn = cdnCon("secreto");

        assertThat(ClientIpResolver.resolve(conCabeceras(null), 1, cdn)).isEqualTo("172.70.1.1");
        assertThat(ClientIpResolver.resolve(conCabeceras("otro"), 1, cdn)).isEqualTo("172.70.1.1");
    }

    @Test
    @DisplayName("con la prueba del CDN manda CF-Connecting-IP")
    void conPrueba() {
        assertThat(ClientIpResolver.resolve(conCabeceras("secreto"), 1, cdnCon("secreto"))).isEqualTo("203.0.114.7");
    }

    @Test
    @DisplayName("sin secreto configurado todo sigue como antes")
    void sinSecreto() {
        assertThat(ClientIpResolver.resolve(conCabeceras(null), 1, cdnCon(""))).isEqualTo("203.0.114.7");
    }

    @Test
    @DisplayName("una ruta que no se puede decodificar responde 400 y no llega a nadie")
    void rutaIndescifrable() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/auth/login%zz");
        req.addHeader("Accept-Language", "en-GB");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain cadena = mock(FilterChain.class);

        new RutaIndescifrableFilter().doFilter(req, res, cadena);

        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(res.getContentAsString()).contains("INVALID_PATH").contains("not valid");
        verify(cadena, never()).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    @DisplayName("un socio con testigo verificado conserva su cupo aunque cambie de IP")
    void cupoPorSocioVerificado() throws Exception {
        RateLimitFilter filtro = new RateLimitFilter(null, () -> TestigosDePrueba.FIRMADOS, cdnCon(""));
        String bearer = "Bearer "
                + new PlainJWT(new JWTClaimsSet.Builder().subject("socio").claim("plan", "sandbox").build())
                        .serialize();
        MockHttpServletResponse ultima = null;
        for (String ip : new String[]{"10.1.1.1", "10.1.1.2"}) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/partner/orders");
            req.setRemoteAddr(ip);
            req.addHeader("Authorization", bearer);
            ultima = new MockHttpServletResponse();
            filtro.doFilter(req, ultima, mock(FilterChain.class));
        }

        assertThat(ultima.getStatus()).isEqualTo(429);
    }
}
