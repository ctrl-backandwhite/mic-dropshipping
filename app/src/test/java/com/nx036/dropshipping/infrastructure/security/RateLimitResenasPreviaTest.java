package com.nx036.dropshipping.infrastructure.security;

import com.nx036.dropshipping.common.infrastructure.security.GeolocalizacionDelCdn;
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
class RateLimitResenasPreviaTest {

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
        filtro = new RateLimitFilter(grabadora, () -> null, new GeolocalizacionDelCdn());
        cadena = mock(FilterChain.class);
    }

    private MockHttpServletResponse envia(String metodo, String uri, String ip, String idioma) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(metodo, uri);
        req.setRequestURI(uri);
        req.setRemoteAddr(ip);
        if (idioma != null) {
            req.addHeader("Accept-Language", idioma);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        filtro.doFilter(req, res, cadena);
        return res;
    }

    private static final String RUTA = "/api/catalog/products/abc/reviews";

    @Test
    @DisplayName("la petición 31 en una hora desde una IP se corta en el filtro, humanizada y con Retry-After")
    void laTreintaYUna() throws Exception {
        for (int i = 0; i < 30; i++) {
            assertThat(envia("POST", RUTA, "10.0.0.1", null).getStatus()).isEqualTo(200);
        }
        MockHttpServletResponse limitada = envia("POST", RUTA, "10.0.0.1", "en-GB");

        assertThat(limitada.getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(limitada.getHeader("Retry-After"))).isBetween(1L, 3600L);
        assertThat(limitada.getHeader("X-RateLimit-Policy")).isEqualTo("review.ip.pre");
        assertThat(limitada.getContentAsString()).contains("\"code\":\"REVIEW_RATE_LIMITED\"")
                .contains("too many reviews");
        // La cadena —y con ella el multipart, el interceptor y el controlador— no corrió la 31.
        verify(cadena, times(30)).doFilter(any(ServletRequest.class), any(ServletResponse.class));
        assertThat(envia("POST", RUTA, "10.0.0.2", null).getStatus()).isEqualTo(200);
    }

    /** La clave lleva el resumen y no el dato: su longitud no la decide quien llama. */
    private static String resumen(String dato) throws Exception {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(dato.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("la regla es 30 por hora por IP")
    void reglaDeclarada() throws Exception {
        envia("POST", RUTA, "10.0.0.5", null);
        assertThat(declaradas).contains("review.ip.pre:30:" + resumen("ip:10.0.0.5") + "|30|" + Duration.ofHours(1));
    }

    @Test
    @DisplayName("percent-encoded, doble barra, parámetro de ruta ;x y barra final cuentan en el MISMO cubo")
    void variantesDeRuta() throws Exception {
        String[] variantes = {RUTA, "/api/catalog/products/abc/%72eviews", "/api/catalog//products/abc/reviews",
                "/api/catalog/products/abc/reviews;x=1", "/api/catalog/products;a=b/abc/reviews",
                "/api/catalog/products/abc/reviews/", "/api/catalog/products/abc/%52eviews".replace("%52", "%72"),
                "/api/catalog/products/%61bc/reviews", "/api/catalog/./products/abc/reviews",
                "/api/catalog/products/abc/reviews;jsessionid=1/"};
        for (int i = 0; i < 30; i++) {
            assertThat(envia("POST", variantes[i % variantes.length], "10.1.1.1", null).getStatus()).isEqualTo(200);
        }
        for (String v : variantes) {
            assertThat(envia("POST", v, "10.1.1.1", null).getStatus()).as(v).isEqualTo(429);
        }
    }

    @Test
    @DisplayName("un GET de reseñas no gasta el cupo, ni otras rutas del catálogo")
    void getNoGasta() throws Exception {
        for (int i = 0; i < 40; i++) {
            assertThat(envia("GET", RUTA, "10.3.3.3", null).getStatus()).isEqualTo(200);
        }
        envia("POST", "/api/catalog/products/abc/variants/match", "10.3.3.3", null);
        envia("POST", "/api/catalog/products/abc/reviews-extra", "10.3.3.3", null);
        assertThat(declaradas).noneMatch(d -> d.startsWith("review.ip.pre"));
    }

    @Test
    @DisplayName("solo la IP: el usuario del token no entra en la clave")
    void soloIp() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", RUTA);
        req.setRequestURI(RUTA);
        req.setRemoteAddr("10.4.4.4");
        req.addHeader("Authorization", "Bearer "
                + new com.nimbusds.jwt.PlainJWT(new com.nimbusds.jwt.JWTClaimsSet.Builder().subject("victima").build())
                        .serialize());
        filtro.doFilter(req, new MockHttpServletResponse(), cadena);
        String esperada = "review.ip.pre:30:" + resumen("ip:10.4.4.4") + "|";
        assertThat(declaradas).anyMatch(d -> d.startsWith(esperada));
        assertThat(declaradas).noneMatch(d -> d.contains("victima"));
    }
}
