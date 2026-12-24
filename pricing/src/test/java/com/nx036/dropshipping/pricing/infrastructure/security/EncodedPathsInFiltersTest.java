package com.nx036.dropshipping.pricing.infrastructure.security;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nx036.dropshipping.common.application.service.PricingChannelHolder;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.identity.infrastructure.security.RateLimitFilter;
import com.nx036.dropshipping.identity.infrastructure.security.ServerToServerApiFilter;
import com.nx036.dropshipping.identity.infrastructure.security.oauth.JwtRevocationFilter;
import com.nx036.dropshipping.identity.infrastructure.security.oauth.JwtRevocationService;
import com.nx036.dropshipping.identity.infrastructure.security.oauth.UserTokenRevocationFilter;
import com.nx036.dropshipping.pricing.infrastructure.integration.pricing.PricingChannelFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spring casa la ruta ya DECODIFICADA: {@code /api/auth/%6cogin} llega al login. Un filtro que compare la ruta
 * cruda se salta límite, revocación y canal de precio con solo codificar una letra.
 */
class EncodedPathsInFiltersTest {

    private static MockHttpServletRequest peticion(String method, String uri) {
        MockHttpServletRequest req = new MockHttpServletRequest(method, uri);
        req.setRequestURI(uri);
        return req;
    }

    private static String bearer(String sub) {
        return "Bearer " + new PlainJWT(new JWTClaimsSet.Builder().subject(sub).issueTime(new Date(1_000_000L)).build())
                .serialize();
    }

    @Test
    @DisplayName("el login con una letra codificada gasta el mismo cupo que el login")
    void loginLimit() throws Exception {
        RateLimitFilter filter = new RateLimitFilter();
        FilterChain chain = mock(FilterChain.class);
        for (int i = 0; i < 10; i++) {
            filter.doFilter(peticion("POST", "/api/auth/login"), new MockHttpServletResponse(), chain);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(peticion("POST", "/api/auth/%6cogin"), res, chain);

        assertThat(res.getStatus()).isEqualTo(429);
    }

    @Test
    @DisplayName("la revocación de socios alcanza a la ruta codificada")
    void partnerRevocation() throws Exception {
        JwtRevocationService revocation = mock(JwtRevocationService.class);
        when(revocation.isStillValid(any(), anyLong())).thenReturn(false);
        MockHttpServletRequest req = peticion("GET", "/api/v1/%70artner/orders");
        req.addHeader("Authorization", bearer("socio"));
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        new JwtRevocationFilter(revocation).doFilter(req, res, chain);

        assertThat(res.getStatus()).isEqualTo(401);
        verify(chain, never()).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    @DisplayName("la revocación de usuarios alcanza a la ruta codificada")
    void userRevocation() throws Exception {
        JwtRevocationService revocation = mock(JwtRevocationService.class);
        when(revocation.isStillValid(any(), anyLong())).thenReturn(false);
        MockHttpServletRequest req = peticion("GET", "/api/%6De/orders");
        req.addHeader("Authorization", bearer("usuario"));
        MockHttpServletResponse res = new MockHttpServletResponse();

        new UserTokenRevocationFilter(revocation).doFilter(req, res, mock(FilterChain.class));

        assertThat(res.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("la API de socios codificada sigue pagando el precio del canal de integración")
    void priceChannel() throws Exception {
        AtomicReference<PriceRuleChannel> seen = new AtomicReference<>();

        new PricingChannelFilter().doFilter(peticion("GET", "/api/v1/%70artner/catalog"), new MockHttpServletResponse(),
                (req, res) -> seen.set(PricingChannelHolder.get()));

        assertThat(seen.get()).isEqualTo(PriceRuleChannel.INTEGRATION);
    }

    @Test
    @DisplayName("la API externa codificada sigue cerrada al navegador")
    void serverToServerOnly() throws Exception {
        MockHttpServletRequest req = peticion("GET", "/api/%761/partner/orders");
        req.addHeader("Origin", "https://otra.example");
        MockHttpServletResponse res = new MockHttpServletResponse();

        new ServerToServerApiFilter().doFilter(req, res, mock(FilterChain.class));

        assertThat(res.getStatus()).isEqualTo(403);
    }
}
