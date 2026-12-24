package com.nx036.dropshipping.infrastructure.security;

import com.nx036.dropshipping.common.infrastructure.security.GeolocalizacionDelCdn;
import com.nx036.dropshipping.api.exception.ReviewRateLimitedException;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Freno de la publicación de reseñas: 3/h y 10/día por usuario, 10/h por IP. Qué se rompería en producción:
 * publicar con fotos cuesta CPU, memoria y disco; sin freno una cuenta, o mil desde una IP, nos las gastan.
 */
@DisplayName("Límite de tasa de reseñas (ReviewRateLimiter)")
class ReviewRateLimiterTest {

    private final List<String> declaradas = new ArrayList<>();
    private final Map<String, Bucket> cubos = new ConcurrentHashMap<>();
    private ReviewRateLimiter limiter;

    @BeforeEach
    void montar() {
        limiter = new ReviewRateLimiter((clave, capacidad, periodo) -> {
            declaradas.add(clave + "|" + capacidad + "|" + periodo);
            return cubos.computeIfAbsent(clave,
                    k -> Bucket.builder().addLimit(
                            Bandwidth.builder().capacity(capacidad).refillIntervally(capacidad, periodo).build())
                            .build());
        }, new GeolocalizacionDelCdn());
        ReflectionTestUtils.setField(limiter, "trustedProxyCount", 1);
        SecurityContextHolder.clearContext();
    }

    private static MockHttpServletRequest desde(String ip) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/catalog/products/x/reviews");
        req.setRemoteAddr(ip);
        return req;
    }

    @Test
    @DisplayName("la cuarta en una hora de un mismo usuario lanza REVIEW_RATE_LIMITED con segundos de espera")
    void cuartaEnUnaHora() {
        String ana = UUID.randomUUID().toString();
        for (int i = 0; i < 3; i++) {
            limiter.comprueba(desde("10.0.0.1"), ana);
        }
        assertThatThrownBy(() -> limiter.comprueba(desde("10.0.0.1"), ana))
                .isInstanceOfSatisfying(ReviewRateLimitedException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("REVIEW_RATE_LIMITED");
                    assertThat(e.getRetryAfterSeconds()).isBetween(1L, 3600L);
                });
    }

    @Test
    @DisplayName("el cupo es por usuario: otro usuario desde la misma IP sigue publicando")
    void porUsuario() {
        String ana = UUID.randomUUID().toString();
        for (int i = 0; i < 3; i++) {
            limiter.comprueba(desde("10.0.0.1"), ana);
        }
        assertThatCode(() -> limiter.comprueba(desde("10.0.0.1"), UUID.randomUUID().toString()))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("por IP: diez por hora aunque cada cuenta publique una sola; otra IP no se ve afectada")
    void porIp() {
        for (int i = 0; i < 10; i++) {
            limiter.comprueba(desde("10.9.9.9"), UUID.randomUUID().toString());
        }
        assertThatThrownBy(() -> limiter.comprueba(desde("10.9.9.9"), UUID.randomUUID().toString()))
                .isInstanceOf(ReviewRateLimitedException.class);
        assertThatCode(() -> limiter.comprueba(desde("10.9.9.10"), UUID.randomUUID().toString()))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("una petición rechazada por un cubo NO gasta los otros: comprueba primero, consume después")
    void rechazadaNoGastaLosDemas() {
        for (int i = 0; i < 10; i++) {
            limiter.comprueba(desde("10.7.7.7"), UUID.randomUUID().toString());
        }
        String luis = UUID.randomUUID().toString();
        // La IP está agotada: estos tres intentos de Luis se rechazan sin tocar SUS cubos.
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> limiter.comprueba(desde("10.7.7.7"), luis))
                    .isInstanceOf(ReviewRateLimitedException.class);
        }
        // Desde otra IP conserva sus 3 de la hora.
        for (int i = 0; i < 3; i++) {
            limiter.comprueba(desde("10.7.7.8"), luis);
        }
        assertThatThrownBy(() -> limiter.comprueba(desde("10.7.7.8"), luis))
                .isInstanceOf(ReviewRateLimitedException.class);
    }

    @Test
    @DisplayName("las tres reglas declaradas son 3/h y 10/día por usuario y 10/h por IP")
    void reglasDeclaradas() {
        limiter.comprueba(desde("10.2.2.2"), "ana");
        assertThat(declaradas).contains("review.ip:10.2.2.2|10|" + Duration.ofHours(1),
                "review.user.hour:ana|3|" + Duration.ofHours(1), "review.user.day:ana|10|" + Duration.ofDays(1));
    }

    @Test
    @DisplayName("sin usuario cuenta solo la IP")
    void sinUsuario() {
        limiter.comprueba(desde("10.3.3.3"), null);
        assertThat(declaradas).hasSize(1).allMatch(d -> d.startsWith("review.ip:"));
    }

    @Test
    @DisplayName("la IP sale del mismo resolvedor que el filtro: cabeceras de proxy de confianza, no getRemoteAddr")
    void ipDeProxy() {
        for (int i = 0; i < 10; i++) {
            MockHttpServletRequest req = desde("172.16.0." + i); // el proxy cambia, el cliente no
            req.addHeader("X-Forwarded-For", "6.6.6.6, 5.5.5.5");
            limiter.comprueba(req, UUID.randomUUID().toString());
        }
        MockHttpServletRequest otra = desde("172.16.0.99");
        otra.addHeader("X-Forwarded-For", "1.2.3.4, 5.5.5.5");
        assertThatThrownBy(() -> limiter.comprueba(otra, UUID.randomUUID().toString()))
                .isInstanceOf(ReviewRateLimitedException.class);
        assertThat(declaradas).anyMatch(d -> d.startsWith("review.ip:5.5.5.5|"));
    }

    @Test
    @DisplayName("el interceptor usa la identidad AUTENTICADA y deja pasar los GET")
    void interceptor() {
        ReviewRateLimitInterceptor interceptor = new ReviewRateLimitInterceptor(limiter);
        MockHttpServletRequest get = new MockHttpServletRequest("GET", "/api/catalog/products/x/reviews");
        assertThat(interceptor.preHandle(get, new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(declaradas).isEmpty();

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("ana", "n/a", AuthorityUtils.createAuthorityList("ROLE_USER")));
        interceptor.preHandle(desde("10.4.4.4"), new MockHttpServletResponse(), new Object());
        assertThat(declaradas).anyMatch(d -> d.startsWith("review.user.hour:ana|"));

        declaradas.clear();
        SecurityContextHolder.getContext().setAuthentication(
                new AnonymousAuthenticationToken("k", "anon", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        interceptor.preHandle(desde("10.4.4.5"), new MockHttpServletResponse(), new Object());
        assertThat(declaradas).hasSize(1);
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("con el límite apagado (perfil de pruebas) no limita")
    void apagado() {
        ReflectionTestUtils.setField(limiter, "enabled", false);
        for (int i = 0; i < 30; i++) {
            limiter.comprueba(desde("10.5.5.5"), "ana");
        }
        assertThat(declaradas).isEmpty();
    }
}
