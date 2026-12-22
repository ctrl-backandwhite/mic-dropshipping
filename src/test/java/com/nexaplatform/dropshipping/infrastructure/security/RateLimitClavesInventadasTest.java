package com.nexaplatform.dropshipping.infrastructure.security;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** Un Bearer inventado lo escribe cualquiera: no puede estrenar un cubo de límite cada vez. */
class RateLimitClavesInventadasTest {

    @ParameterizedTest
    @CsvSource({"/api/auth/login, 10", "/api/chat, 15", "/api/catalog/cart-suggestions, 20",
            "/api/v1/partner/orders, 1"})
    @DisplayName("cambiar de sujeto y de plan en cada petición no da cuota nueva")
    void cuotaPorIp(String ruta, int cupo) throws Exception {
        RateLimitFilter filtro = new RateLimitFilter();
        for (int i = 0; i < cupo; i++) {
            assertThat(envia(filtro, ruta, "inventado-" + i).getStatus()).isEqualTo(200);
        }

        assertThat(envia(filtro, ruta, "otro-mas").getStatus()).isEqualTo(429);
    }

    @Test
    @DisplayName("un plan de pago declarado en un token sin firma no sube la cuota")
    void planInventado() throws Exception {
        assertThat(envia(new RateLimitFilter(), "/api/v1/partner/orders", "x").getHeader("RateLimit-Limit"))
                .isEqualTo("1");
    }

    private static MockHttpServletResponse envia(RateLimitFilter filtro, String ruta, String sujeto) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", ruta);
        req.setRequestURI(ruta);
        req.setRemoteAddr("10.0.0.1");
        req.addHeader("Authorization", "Bearer " + new PlainJWT(new JWTClaimsSet.Builder().subject(sujeto)
                .claim("plan", sujeto.endsWith("x") ? "paid" : "plan-" + sujeto).build()).serialize());
        MockHttpServletResponse res = new MockHttpServletResponse();
        filtro.doFilter(req, res, mock(FilterChain.class));
        return res;
    }
}
