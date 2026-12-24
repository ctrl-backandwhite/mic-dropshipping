package com.nx036.dropshipping.identity.infrastructure.security;

import com.nx036.dropshipping.common.infrastructure.security.CdnGeolocation;
import com.nx036.dropshipping.common.infrastructure.security.ratelimit.BucketFactory;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Freno previo y barato de los POST de reseñas, por IP, ANTES de que se lea el cuerpo (hasta 10 MB de multipart).
 *
 * <p>Qué se rompería en producción: el interceptor de reseñas corre cuando Spring ya parseó el multipart, así
 * que una cuenta autenticada nos hacía escribir 10 MB por petición hasta el tope genérico de 100/min. Este
 * filtro corre antes y solo mira la IP (el {@code sub} de un JWT sin verificar no sirve de clave). La ruta se
 * compara DECODIFICADA y normalizada: {@code /%72eviews}, dobles barras y {@code ;x} llegan al mismo
 * controlador y tienen que caer en la misma regla.
 */
@DisplayName("Límite previo de reseñas por IP (review.ip.pre)")
class RateLimitReviewsPrecheckTest {

    private final List<String> declaredOnes = new ArrayList<>();
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private RateLimitFilter filter;
    private FilterChain chain;

    @BeforeEach
    void setUp() {
        BucketFactory recorder = (clave, capacity, period) -> {
            declaredOnes.add(clave + "|" + capacity + "|" + period);
            return buckets.computeIfAbsent(clave,
                    k -> Bucket.builder()
                            .addLimit(Bandwidth.builder().capacity(capacity).refillIntervally(capacity, period).build())
                            .build());
        };
        filter = new RateLimitFilter(recorder, () -> null, new CdnGeolocation());
        chain = mock(FilterChain.class);
    }

    private MockHttpServletResponse envia(String method, String uri, String ip, String language) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, uri);
        req.setRequestURI(uri);
        req.setRemoteAddr(ip);
        if (language != null) {
            req.addHeader("Accept-Language", language);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, chain);
        return res;
    }

    private static final String PATH = "/api/catalog/products/abc/reviews";

    @Test
    @DisplayName("la petición 31 en una hora desde una IP se corta en el filtro, humanizada y con Retry-After")
    void theThirtyFirst() throws Exception {
        for (int i = 0; i < 30; i++) {
            assertThat(envia("POST", PATH, "10.0.0.1", null).getStatus()).isEqualTo(200);
        }
        MockHttpServletResponse limited = envia("POST", PATH, "10.0.0.1", "en-GB");

        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(limited.getHeader("Retry-After"))).isBetween(1L, 3600L);
        assertThat(limited.getHeader("X-RateLimit-Policy")).isEqualTo("review.ip.pre");
        assertThat(limited.getContentAsString()).contains("\"code\":\"REVIEW_RATE_LIMITED\"")
                .contains("too many reviews");
        // La cadena —y con ella el multipart, el interceptor y el controlador— no corrió la 31.
        verify(chain, times(30)).doFilter(any(ServletRequest.class), any(ServletResponse.class));
        assertThat(envia("POST", PATH, "10.0.0.2", null).getStatus()).isEqualTo(200);
    }

    /** La clave lleva el resumen y no el dato: su longitud no la decide quien llama. */
    private static String summary(String dato) throws Exception {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(dato.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("la regla es 30 por hora por IP")
    void declaredRule() throws Exception {
        envia("POST", PATH, "10.0.0.5", null);
        assertThat(declaredOnes).contains("review.ip.pre:30:" + summary("ip:10.0.0.5") + "|30|" + Duration.ofHours(1));
    }

    @Test
    @DisplayName("percent-encoded, doble barra, parámetro de ruta ;x y barra final cuentan en el MISMO cubo")
    void pathVariants() throws Exception {
        String[] variants = {PATH, "/api/catalog/products/abc/%72eviews", "/api/catalog//products/abc/reviews",
                "/api/catalog/products/abc/reviews;x=1", "/api/catalog/products;a=b/abc/reviews",
                "/api/catalog/products/abc/reviews/", "/api/catalog/products/abc/%52eviews".replace("%52", "%72"),
                "/api/catalog/products/%61bc/reviews", "/api/catalog/./products/abc/reviews",
                "/api/catalog/products/abc/reviews;jsessionid=1/"};
        for (int i = 0; i < 30; i++) {
            assertThat(envia("POST", variants[i % variants.length], "10.1.1.1", null).getStatus()).isEqualTo(200);
        }
        for (String v : variants) {
            assertThat(envia("POST", v, "10.1.1.1", null).getStatus()).as(v).isEqualTo(429);
        }
    }

    @Test
    @DisplayName("un GET de reseñas no gasta el cupo, ni otras rutas del catálogo")
    void getDoesNotSpend() throws Exception {
        for (int i = 0; i < 40; i++) {
            assertThat(envia("GET", PATH, "10.3.3.3", null).getStatus()).isEqualTo(200);
        }
        envia("POST", "/api/catalog/products/abc/variants/match", "10.3.3.3", null);
        envia("POST", "/api/catalog/products/abc/reviews-extra", "10.3.3.3", null);
        assertThat(declaredOnes).noneMatch(d -> d.startsWith("review.ip.pre"));
    }

    @Test
    @DisplayName("solo la IP: el usuario del token no entra en la clave")
    void soloIp() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", PATH);
        req.setRequestURI(PATH);
        req.setRemoteAddr("10.4.4.4");
        req.addHeader("Authorization", "Bearer "
                + new com.nimbusds.jwt.PlainJWT(new com.nimbusds.jwt.JWTClaimsSet.Builder().subject("victima").build())
                        .serialize());
        filter.doFilter(req, new MockHttpServletResponse(), chain);
        String expected = "review.ip.pre:30:" + summary("ip:10.4.4.4") + "|";
        assertThat(declaredOnes).anyMatch(d -> d.startsWith(expected));
        assertThat(declaredOnes).noneMatch(d -> d.contains("victima"));
    }
}
