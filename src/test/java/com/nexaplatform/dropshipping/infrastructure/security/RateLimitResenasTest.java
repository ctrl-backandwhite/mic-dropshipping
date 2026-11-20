package com.nexaplatform.dropshipping.infrastructure.security;

import com.nexaplatform.dropshipping.infrastructure.security.ratelimit.BucketFactory;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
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

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Freno propio de la publicación de reseñas: 3 por hora y 10 por día por usuario, 10 por hora por IP.
 *
 * <p>Qué se rompería en producción: publicar una reseña con fotos cuesta CPU (decodificar y codificar WebP),
 * memoria y disco del bucket. Sin freno, una cuenta —o mil cuentas desde una IP— nos hace gastar eso sin
 * límite. Y el freno tiene que actuar ANTES de leer las fotos: el filtro corta la petición sin llamar a la
 * cadena, así que ni el controlador ni el compresor llegan a ejecutarse.
 */
@DisplayName("Límite de tasa de reseñas")
class RateLimitResenasTest {

    private static final String RUTA = "/api/catalog/products/" + UUID.randomUUID() + "/reviews";

    private final List<String> declaradas = new ArrayList<>();
    private final Map<String, Bucket> cubos = new ConcurrentHashMap<>();
    private RateLimitFilter filtro;
    private FilterChain cadena;

    @BeforeEach
    void montar() {
        BucketFactory grabadora = (clave, capacidad, periodo) -> {
            declaradas.add(clave + "|" + capacidad + "|" + periodo);
            return cubos.computeIfAbsent(clave,
                    k -> Bucket.builder().addLimit(
                            Bandwidth.builder().capacity(capacidad).refillIntervally(capacidad, periodo).build())
                            .build());
        };
        filtro = new RateLimitFilter(grabadora);
        cadena = mock(FilterChain.class);
    }

    private static String token(UUID usuario) {
        return new PlainJWT(new JWTClaimsSet.Builder().subject(usuario.toString()).build()).serialize();
    }

    private MockHttpServletResponse publica(String metodo, String ip, UUID usuario, String idioma) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(metodo, RUTA);
        req.setRemoteAddr(ip);
        if (usuario != null) {
            req.addHeader("Authorization", "Bearer " + token(usuario));
        }
        if (idioma != null) {
            req.addHeader("Accept-Language", idioma);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        filtro.doFilter(req, res, cadena);
        return res;
    }

    @Test
    @DisplayName("la cuarta reseña en una hora de un mismo usuario es 429 con Retry-After y código estable")
    void cuartaEnUnaHora() throws Exception {
        UUID ana = UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            assertThat(publica("POST", "10.0.0.1", ana, null).getStatus()).isEqualTo(200);
        }

        MockHttpServletResponse limitada = publica("POST", "10.0.0.1", ana, null);

        assertThat(limitada.getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(limitada.getHeader("Retry-After"))).isBetween(1L, 3600L);
        assertThat(limitada.getContentType()).startsWith("application/json");
        assertThat(limitada.getContentAsString()).contains("\"code\":\"REVIEW_RATE_LIMITED\"");
        // Cortada en el filtro: la cadena —y con ella el multipart, el controlador y el compresor— no corre.
        verify(cadena, times(3)).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    @DisplayName("el mensaje sale en el idioma de la petición")
    void mensajeHumanizado() throws Exception {
        UUID ana = UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            publica("POST", "10.0.0.1", ana, null);
        }
        String en = publica("POST", "10.0.0.1", ana, "en-GB,en;q=0.9").getContentAsString();
        String es = publica("POST", "10.0.0.1", ana, "es-ES").getContentAsString();

        assertThat(en).contains("too many reviews");
        assertThat(es).contains("demasiadas reseñas");
    }

    @Test
    @DisplayName("el límite es por usuario: otro usuario desde la misma IP sigue publicando")
    void porUsuario() throws Exception {
        UUID ana = UUID.randomUUID();
        for (int i = 0; i < 4; i++) {
            publica("POST", "10.0.0.1", ana, null);
        }
        assertThat(publica("POST", "10.0.0.1", UUID.randomUUID(), null).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("el límite por IP: diez por hora aunque cada cuenta publique una sola")
    void porIp() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertThat(publica("POST", "10.9.9.9", UUID.randomUUID(), null).getStatus()).isEqualTo(200);
        }
        MockHttpServletResponse limitada = publica("POST", "10.9.9.9", UUID.randomUUID(), null);

        assertThat(limitada.getStatus()).isEqualTo(429);
        assertThat(limitada.getHeader("Retry-After")).isNotNull();
        assertThat(limitada.getContentAsString()).contains("REVIEW_RATE_LIMITED");
        // Otra IP no se ve afectada.
        assertThat(publica("POST", "10.9.9.10", UUID.randomUUID(), null).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("sin sesión solo cuenta la IP (la seguridad responde 401 después)")
    void anonimoSoloPorIp() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertThat(publica("POST", "10.1.1.1", null, null).getStatus()).isEqualTo(200);
        }
        assertThat(publica("POST", "10.1.1.1", null, null).getStatus()).isEqualTo(429);
    }

    @Test
    @DisplayName("las reglas declaradas son exactamente 3/h y 10/día por usuario y 10/h por IP")
    void reglasDeclaradas() throws Exception {
        UUID ana = UUID.randomUUID();
        publica("POST", "10.2.2.2", ana, null);

        assertThat(declaradas).anyMatch(d -> d.startsWith("review.ip:") && d.endsWith("|10|" + Duration.ofHours(1)));
        assertThat(declaradas)
                .anyMatch(d -> d.startsWith("review.user.hour:") && d.endsWith("|3|" + Duration.ofHours(1)));
        assertThat(declaradas)
                .anyMatch(d -> d.startsWith("review.user.day:") && d.endsWith("|10|" + Duration.ofDays(1)));
    }

    @Test
    @DisplayName("leer reseñas (GET) no gasta este cupo")
    void getNoCuenta() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertThat(publica("GET", "10.3.3.3", UUID.randomUUID(), null).getStatus()).isEqualTo(200);
        }
        assertThat(declaradas).noneMatch(d -> d.startsWith("review."));
    }

    @Test
    @DisplayName("otro POST del catálogo no entra en esta regla")
    void otraRutaNoEntra() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/catalog/cart-quote");
        req.setRemoteAddr("10.4.4.4");
        filtro.doFilter(req, new MockHttpServletResponse(), cadena);
        verify(cadena, times(1)).doFilter(any(ServletRequest.class), any(ServletResponse.class));
        assertThat(declaradas).noneMatch(d -> d.startsWith("review."));
    }
}
