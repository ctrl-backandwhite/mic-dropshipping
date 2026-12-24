package com.nx036.dropshipping.identity.infrastructure.security;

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
class RateLimitMadeUpKeysTest {

    @ParameterizedTest
    @CsvSource({"/api/auth/login, 10", "/api/chat, 15", "/api/catalog/cart-suggestions, 20",
            "/api/v1/partner/orders, 1"})
    @DisplayName("cambiar de sujeto y de plan en cada petición no da cuota nueva")
    void quotaPerIp(String path, int quota) throws Exception {
        RateLimitFilter filter = new RateLimitFilter();
        for (int i = 0; i < quota; i++) {
            assertThat(envia(filter, path, "inventado-" + i).getStatus()).isEqualTo(200);
        }

        assertThat(envia(filter, path, "otro-mas").getStatus()).isEqualTo(429);
    }

    @Test
    @DisplayName("un plan de pago declarado en un token sin firma no sube la cuota")
    void madeUpPlan() throws Exception {
        assertThat(envia(new RateLimitFilter(), "/api/v1/partner/orders", "x").getHeader("RateLimit-Limit"))
                .isEqualTo("1");
    }

    private static MockHttpServletResponse envia(RateLimitFilter filter, String path, String subject) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
        req.setRequestURI(path);
        req.setRemoteAddr("10.0.0.1");
        req.addHeader("Authorization", "Bearer " + new PlainJWT(new JWTClaimsSet.Builder().subject(subject)
                .claim("plan", subject.endsWith("x") ? "paid" : "plan-" + subject).build()).serialize());
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, mock(FilterChain.class));
        return res;
    }
}
