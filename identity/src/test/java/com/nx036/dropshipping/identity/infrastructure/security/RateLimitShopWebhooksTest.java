package com.nx036.dropshipping.identity.infrastructure.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** El identificador de tienda lo escribe quien llama: inventarlos no puede dar cupo ni claves sin fin. */
class RateLimitShopWebhooksTest {

    private static MockHttpServletResponse envia(RateLimitFilter filter, String path) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
        req.setRemoteAddr("10.0.0.1");
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, mock(FilterChain.class));
        return res;
    }

    @Test
    @DisplayName("desde una IP, cambiar de tienda en cada petición se acaba cortando")
    void quotaPerIp() throws Exception {
        RateLimitFilter filter = new RateLimitFilter();
        for (int i = 0; i < 600; i++) {
            assertThat(envia(filter, "/api/v1/integrations/shops/t" + i + "/orders").getStatus()).isEqualTo(200);
        }

        MockHttpServletResponse res = envia(filter, "/api/v1/integrations/shops/otra/orders");

        assertThat(res.getStatus()).isEqualTo(429);
        assertThat(res.getHeader("X-RateLimit-Policy")).isEqualTo("inbound.shop.ip");
    }

    @Test
    @DisplayName("una ruta que solo empieza igual no es un webhook de tienda")
    void prefixWithSlash() throws Exception {
        assertThat(envia(new RateLimitFilter(), "/api/v1/integrations/shopsotra").getHeader("X-RateLimit-Policy"))
                .isNull();
    }
}
