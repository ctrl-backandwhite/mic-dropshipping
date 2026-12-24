package com.nx036.dropshipping.identity.infrastructure.security;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nx036.dropshipping.common.infrastructure.security.CdnGeolocation;
import com.nx036.dropshipping.common.infrastructure.security.ClientIpResolver;
import com.nx036.dropshipping.common.infrastructure.security.UndecodablePathFilter;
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

class ClientIpAndPathTest {

    private static MockHttpServletRequest withHeaders(String testCopy) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/auth/register");
        req.setRemoteAddr("10.0.0.1");
        req.addHeader("CF-Connecting-IP", "203.0.114.7");
        req.addHeader("X-Forwarded-For", "198.51.101.9, 172.70.1.1");
        if (testCopy != null) {
            req.addHeader(CdnGeolocation.HEADER_CDN, testCopy);
        }
        return req;
    }

    private static CdnGeolocation cdnWith(String secret) {
        CdnGeolocation cdn = new CdnGeolocation();
        ReflectionTestUtils.setField(cdn, "secret", secret);
        return cdn;
    }

    @Test
    @DisplayName("sin la prueba del CDN no se cree CF-Connecting-IP: cuenta la IP que añade el proxy")
    void withoutProof() {
        CdnGeolocation cdn = cdnWith("secreto");

        assertThat(ClientIpResolver.resolve(withHeaders(null), 1, cdn)).isEqualTo("172.70.1.1");
        assertThat(ClientIpResolver.resolve(withHeaders("otro"), 1, cdn)).isEqualTo("172.70.1.1");
    }

    @Test
    @DisplayName("con la prueba del CDN manda CF-Connecting-IP")
    void withProof() {
        assertThat(ClientIpResolver.resolve(withHeaders("secreto"), 1, cdnWith("secreto"))).isEqualTo("203.0.114.7");
    }

    @Test
    @DisplayName("sin secreto configurado todo sigue como antes")
    void withoutSecret() {
        assertThat(ClientIpResolver.resolve(withHeaders(null), 1, cdnWith(""))).isEqualTo("203.0.114.7");
    }

    @Test
    @DisplayName("una ruta que no se puede decodificar responde 400 y no llega a nadie")
    void undecipherablePath() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/auth/login%zz");
        req.addHeader("Accept-Language", "en-GB");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        new UndecodablePathFilter().doFilter(req, res, chain);

        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(res.getContentAsString()).contains("INVALID_PATH").contains("not valid");
        verify(chain, never()).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    @DisplayName("un socio con testigo verificado conserva su cupo aunque cambie de IP")
    void quotaPerVerifiedPartner() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(null, () -> TestTokens.SIGNED, cdnWith(""));
        String bearer = "Bearer "
                + new PlainJWT(new JWTClaimsSet.Builder().subject("socio").claim("plan", "sandbox").build())
                        .serialize();
        MockHttpServletResponse ultima = null;
        for (String ip : new String[]{"10.1.1.1", "10.1.1.2"}) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/partner/orders");
            req.setRemoteAddr(ip);
            req.addHeader("Authorization", bearer);
            ultima = new MockHttpServletResponse();
            filter.doFilter(req, ultima, mock(FilterChain.class));
        }

        assertThat(ultima.getStatus()).isEqualTo(429);
    }
}
