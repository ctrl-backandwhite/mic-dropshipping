package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase;
import com.nx036.dropshipping.catalog.infrastructure.integration.storage.ImageCompressor;
import com.nx036.dropshipping.common.infrastructure.integration.storage.ObjectStorageService;
import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.testsupport.TestPhotos;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.BodyInserters;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Reseñas con fotos, de extremo a extremo contra Postgres real: multipart, errores humanizados con código
 * estable, atomicidad, una reseña por usuario, límite de tasa y moderación. El almacén se dobla (no hay MinIO
 * en las pruebas) pero guarda los bytes subidos para poder abrirlos y comprobar que salen sin EXIF y derechos.
 */
@DisplayName("Reseñas con fotos · multipart, errores, moderación")
@Tag("storefront")
@Tag("catalog")
class ReviewImagesIT extends BaseIntegration {

    private static final String REVIEW_JSON = "{\"rating\":5,\"title\":\"Genial\",\"body\":\"Muy bien\",\"language\":\"es\"}";

    @MockitoBean
    private ObjectStorageService storage;
    @MockitoSpyBean
    private ImageCompressor compressor;
    @Autowired
    private CatalogUseCase catalog;

    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    private UUID product;
    private UUID user;
    private String token;

    @BeforeEach
    void setUp() {
        objects.clear();
        when(storage.isReady()).thenReturn(true);
        when(storage.upload(anyString(), any(), anyString())).thenAnswer(i -> {
            objects.put(i.getArgument(0), i.getArgument(1));
            return "https://img.test/" + i.getArgument(0);
        });
        user = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, email, role, active, language, country, display_name, created_at,"
                        + " updated_at) VALUES (?, 'ana@nx036.test', 'USER', true, 'es', 'ES', 'Ana', now(), now())",
                user);
        product = newProduct();
        token = jwt.userToken(user, "ana@nx036.test", "USER");
    }

    private UUID newProduct() {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, status, moq, base_price, currency,"
                        + " weight_grams, created_at, updated_at) VALUES (?, ?, ?, 'TEST', 'Camiseta', 'ACTIVE', 1,"
                        + " 10.0000, 'CNY', 500, now(), now())",
                id, "camiseta-" + suffix, "ext-" + suffix);
        return id;
    }

    @org.springframework.boot.test.web.server.LocalServerPort
    private int puertoLocal;

    private int puerto() {
        return puertoLocal;
    }

    private String url(UUID p) {
        return "/api/catalog/products/" + p + "/reviews";
    }

    private WebTestClient.ResponseSpec multipart(UUID p, String bearer, byte[]... photos) {
        MultipartBodyBuilder b = new MultipartBodyBuilder();
        b.part("review", REVIEW_JSON, MediaType.APPLICATION_JSON);
        int n = 0;
        for (byte[] f : photos) {
            b.part("images", new ByteArrayResource(f)).filename("foto" + (n++) + ".jpg");
        }
        WebTestClient.RequestHeadersSpec<?> req = client.post().uri(url(p))
                .body(BodyInserters.fromMultipartData(b.build()));
        return (bearer == null ? req : req.header("Authorization", bearer)).exchange();
    }

    private long filas(String tabla) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM " + tabla, Long.class);
    }

    @Test
    @DisplayName("el JSON de siempre sigue funcionando: 201 y images vacío")
    void jsonWithoutPhotos() {
        client.post().uri(url(product)).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(REVIEW_JSON).exchange().expectStatus().isCreated()
                .expectBody().jsonPath("$.authorName").isEqualTo("Ana").jsonPath("$.source").isEqualTo("CUSTOMER")
                .jsonPath("$.images.length()").isEqualTo(0);
        assertThat(filas("product_review")).isEqualTo(1);
        assertThat(filas("product_review_image")).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT review_count FROM product WHERE id = ?", Integer.class, product))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("una foto de móvil con EXIF/GPS y girada: se guarda como WebP derecho y sin metadatos")
    void aPhotoWithExif() throws Exception {
        byte[] mobile = TestPhotos.jpegWithExifAndGps(200, 100, 6);

        multipart(product, "Bearer " + token, mobile).expectStatus().isCreated().expectBody()
                .jsonPath("$.images.length()").isEqualTo(1).jsonPath("$.images[0].width").isEqualTo(100)
                .jsonPath("$.images[0].height").isEqualTo(200).jsonPath("$.images[0].url")
                .value(u -> assertThat((String) u).startsWith("https://img.test/media/").endsWith(".webp"));

        assertThat(filas("product_review_image")).isEqualTo(1);
        assertThat(objects).hasSize(1);
        byte[] stored = objects.values().iterator().next();
        assertThat(TestPhotos.contains(stored, "EXIF")).isFalse();
        assertThat(TestPhotos.contains(stored, "Exif")).isFalse();
        BufferedImage read = ImageIO.read(new ByteArrayInputStream(stored));
        assertThat(read.getWidth()).isEqualTo(100);
        assertThat(read.getHeight()).isEqualTo(200);
    }

    @Test
    @DisplayName("cuatro fotos: cuatro filas en orden, y el GET público las devuelve")
    void fourPhotosAndGet() throws Exception {
        multipart(product, "Bearer " + token, TestPhotos.jpeg(300, 200), TestPhotos.png(310, 200),
                TestPhotos.jpeg(320, 200), TestPhotos.png(330, 200)).expectStatus().isCreated().expectBody()
                .jsonPath("$.images.length()").isEqualTo(4);

        List<Integer> positions = jdbcTemplate
                .queryForList("SELECT position FROM product_review_image ORDER BY position", Integer.class);
        assertThat(positions).containsExactly(0, 1, 2, 3);

        client.get().uri(url(product)).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.items[0].images.length()").isEqualTo(4).jsonPath("$.items[0].images[0].width")
                .isEqualTo(300).jsonPath("$.items[0].images[3].width").isEqualTo(330);
    }

    @Test
    @DisplayName("cinco fotos: 422 REVIEW_TOO_MANY_IMAGES, nada en BD y ni compresor ni almacén")
    void fivePhotos() throws Exception {
        byte[] f = TestPhotos.jpeg(100, 100);
        multipart(product, "Bearer " + token, f, f, f, f, f).expectStatus().isEqualTo(422).expectBody()
                .jsonPath("$.code").isEqualTo("REVIEW_TOO_MANY_IMAGES").jsonPath("$.message")
                .value(m -> assertThat((String) m).contains("4 fotos"));

        assertThat(filas("product_review")).isZero();
        assertThat(filas("product_review_image")).isZero();
        verify(compressor, never()).recodificar(any());
        verify(compressor, never()).dimensiones(any());
        verify(storage, never()).upload(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("un SVG renombrado a .jpg: 422 REVIEW_IMAGE_INVALID, sin fila y sin tocar el compresor")
    void renamedSvg() {
        multipart(product, "Bearer " + token, TestPhotos.text("<svg xmlns='http://www.w3.org/2000/svg'/>"))
                .expectStatus().isEqualTo(422).expectBody().jsonPath("$.code").isEqualTo("REVIEW_IMAGE_INVALID");

        assertThat(filas("product_review")).isZero();
        verify(compressor, never()).recodificar(any());
        verify(storage, never()).upload(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("más de 5 MB: 413 REVIEW_IMAGE_TOO_LARGE humanizado (no un 500 de Spring) y sin filas")
    void overFiveMegabytes() {
        byte[] huge = new byte[6 * 1024 * 1024];
        huge[0] = (byte) 0xFF;
        huge[1] = (byte) 0xD8;
        huge[2] = (byte) 0xFF;

        multipart(product, "Bearer " + token, huge).expectStatus().isEqualTo(413).expectBody().jsonPath("$.code")
                .isEqualTo("REVIEW_IMAGE_TOO_LARGE").jsonPath("$.message")
                .value(m -> assertThat((String) m).contains("5 MB"));

        assertThat(filas("product_review")).isZero();
        verify(compressor, never()).recodificar(any());
    }

    @Test
    @DisplayName("almacén no listo: 503 REVIEW_IMAGES_UNAVAILABLE y ninguna fila")
    void storageNotReady() throws Exception {
        when(storage.isReady()).thenReturn(false);

        multipart(product, "Bearer " + token, TestPhotos.jpeg(100, 100)).expectStatus().isEqualTo(503).expectBody()
                .jsonPath("$.code").isEqualTo("REVIEW_IMAGES_UNAVAILABLE");

        assertThat(filas("product_review")).isZero();
        assertThat(filas("product_review_image")).isZero();
    }

    @Test
    @DisplayName("el mensaje de error sale en el idioma de la petición")
    void humanizedError() throws Exception {
        byte[] f = TestPhotos.jpeg(100, 100);
        MultipartBodyBuilder b = new MultipartBodyBuilder();
        b.part("review", REVIEW_JSON, MediaType.APPLICATION_JSON);
        for (int i = 0; i < 5; i++) {
            b.part("images", new ByteArrayResource(f)).filename("f" + i + ".jpg");
        }
        client.post().uri(url(product)).header("Authorization", "Bearer " + token).header("X-Lang", "en")
                .body(BodyInserters.fromMultipartData(b.build())).exchange().expectStatus().isEqualTo(422).expectBody()
                .jsonPath("$.message").isEqualTo("You can attach up to 4 photos to a review.");
    }

    @Test
    @DisplayName("sin sesión: 401")
    void anonymous() throws Exception {
        multipart(product, null, TestPhotos.jpeg(100, 100)).expectStatus().isUnauthorized();
        client.post().uri(url(product)).contentType(MediaType.APPLICATION_JSON).bodyValue(REVIEW_JSON).exchange()
                .expectStatus().isUnauthorized();
        assertThat(filas("product_review")).isZero();
    }

    @Test
    @DisplayName("la segunda reseña del mismo usuario y producto: 409 REVIEW_ALREADY_EXISTS")
    void secondReview() throws Exception {
        multipart(product, "Bearer " + token).expectStatus().isCreated();
        multipart(product, "Bearer " + token, TestPhotos.jpeg(100, 100)).expectStatus().isEqualTo(409).expectBody()
                .jsonPath("$.code").isEqualTo("REVIEW_ALREADY_EXISTS");

        assertThat(filas("product_review")).isEqualTo(1);
        // Rechazada antes de recodificar: el duplicado no cuesta CPU.
        verify(compressor, never()).recodificar(any());
    }

    @Test
    @DisplayName("la carrera: dos POST simultáneos del mismo usuario crean UNA sola reseña")
    void race() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch output = new CountDownLatch(1);
        try {
            Callable<Integer> post = () -> {
                output.await();
                return client.post().uri(url(product)).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).bodyValue(REVIEW_JSON).exchange()
                        .returnResult(String.class).getStatus().value();
            };
            Future<Integer> a = pool.submit(post);
            Future<Integer> b = pool.submit(post);
            output.countDown();
            assertThat(List.of(a.get(), b.get())).containsExactlyInAnyOrder(201, 409);
        } finally {
            pool.shutdownNow();
        }
        assertThat(filas("product_review")).isEqualTo(1);
    }

    @Test
    @DisplayName("la cuarta petición en una hora es 429 REVIEW_RATE_LIMITED con Retry-After y NO toca el compresor")
    void rateLimit() throws Exception {
        for (int i = 0; i < 3; i++) {
            client.post().uri(url(product)).header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).bodyValue(REVIEW_JSON).exchange();
        }
        org.mockito.Mockito.clearInvocations(compressor);

        multipart(product, "Bearer " + token, TestPhotos.jpeg(400, 300)).expectStatus().isEqualTo(429).expectHeader()
                .exists("Retry-After").expectBody().jsonPath("$.code").isEqualTo("REVIEW_RATE_LIMITED");

        // Cortada en el filtro: ni se leyeron las fotos.
        verify(compressor, never()).dimensiones(any());
        verify(compressor, never()).recodificar(any());
        verify(storage, never()).upload(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("moderación: ocultar una reseña la saca del GET y de la media; volver a aprobarla la devuelve")
    void hideReview() throws Exception {
        UUID other = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, created_at, updated_at) "
                + "VALUES (?, 'luis@nx036.test', 'USER', true, 'es', now(), now())", other);
        multipart(product, "Bearer " + token).expectStatus().isCreated();
        client.post().uri(url(product))
                .header("Authorization", "Bearer " + jwt.userToken(other, "luis@nx036.test", "USER"))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"rating\":1,\"title\":\"Mal\",\"body\":\"Mal\",\"language\":\"es\"}").exchange()
                .expectStatus().isCreated();
        assertThat(jdbcTemplate.queryForObject("SELECT rating FROM product WHERE id = ?", java.math.BigDecimal.class,
                product)).isEqualByComparingTo("3.00");
        UUID badOne = jdbcTemplate.queryForObject("SELECT id FROM product_review WHERE rating = 1", UUID.class);

        client.patch().uri("/api/admin/catalog/reviews/" + badOne)
                .header("Authorization", "Bearer " + jwt.userToken("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"approved\":false}").exchange().expectStatus().isOk().expectBody().jsonPath("$.id")
                .isEqualTo(badOne.toString());

        assertThat(jdbcTemplate.queryForObject("SELECT rating FROM product WHERE id = ?", java.math.BigDecimal.class,
                product)).isEqualByComparingTo("5.00");
        assertThat(jdbcTemplate.queryForObject("SELECT review_count FROM product WHERE id = ?", Integer.class, product))
                .isEqualTo(1);
        client.get().uri(url(product)).exchange().expectBody().jsonPath("$.items.length()").isEqualTo(1);

        client.patch().uri("/api/admin/catalog/reviews/" + badOne)
                .header("Authorization", "Bearer " + jwt.userToken("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"approved\":true}").exchange().expectStatus().isOk();
        assertThat(jdbcTemplate.queryForObject("SELECT review_count FROM product WHERE id = ?", Integer.class, product))
                .isEqualTo(2);
        // Ocultada u oculta, sigue contando como «ya reseñó»: ocultar no reabre el cupo del usuario.
        client.patch().uri("/api/admin/catalog/reviews/" + badOne)
                .header("Authorization", "Bearer " + jwt.userToken("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"approved\":false}").exchange();
        client.post().uri(url(product))
                .header("Authorization", "Bearer " + jwt.userToken(other, "luis@nx036.test", "USER"))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(REVIEW_JSON).exchange().expectStatus()
                .isEqualTo(409);
    }

    @Test
    @DisplayName("moderación: quitar una foto la oculta (fila y objeto se conservan) y deja de salir en el GET")
    void hidePhoto() throws Exception {
        multipart(product, "Bearer " + token, TestPhotos.jpeg(300, 200), TestPhotos.png(310, 200)).expectStatus()
                .isCreated();
        UUID review = jdbcTemplate.queryForObject("SELECT id FROM product_review", UUID.class);
        UUID photo = jdbcTemplate.queryForObject("SELECT id FROM product_review_image WHERE position = 0", UUID.class);

        client.delete().uri("/api/admin/catalog/reviews/" + review + "/images/" + photo)
                .header("Authorization", "Bearer " + jwt.userToken("ADMIN")).exchange().expectStatus().isNoContent();

        assertThat(jdbcTemplate.queryForObject("SELECT hidden FROM product_review_image WHERE id = ?", Boolean.class,
                photo)).isTrue();
        assertThat(filas("product_review_image")).isEqualTo(2);
        verify(storage, never()).deleteByPublicUrl(anyString());
        client.get().uri(url(product)).exchange().expectBody().jsonPath("$.items[0].images.length()").isEqualTo(1)
                .jsonPath("$.items[0].images[0].width").isEqualTo(310);
    }

    @Test
    @DisplayName("moderación: sin sesión 401, con rol USER 403, ids inexistentes 404")
    void moderationPermissions() throws Exception {
        multipart(product, "Bearer " + token).expectStatus().isCreated();
        UUID review = jdbcTemplate.queryForObject("SELECT id FROM product_review", UUID.class);
        String path = "/api/admin/catalog/reviews/" + review;

        client.patch().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue("{\"approved\":false}").exchange()
                .expectStatus().isUnauthorized();
        client.patch().uri(path).header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"approved\":false}").exchange().expectStatus().isForbidden();
        client.delete().uri(path + "/images/" + UUID.randomUUID()).header("Authorization", "Bearer " + token).exchange()
                .expectStatus().isForbidden();
        client.delete().uri(path + "/images/" + UUID.randomUUID()).exchange().expectStatus().isUnauthorized();
        String admin = "Bearer " + jwt.userToken("ADMIN");
        client.delete().uri(path + "/images/" + UUID.randomUUID()).header("Authorization", admin).exchange()
                .expectStatus().isNotFound();
        client.patch().uri("/api/admin/catalog/reviews/" + UUID.randomUUID()).header("Authorization", admin)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"approved\":false}").exchange().expectStatus()
                .isNotFound();
        assertThat(jdbcTemplate.queryForObject("SELECT approved FROM product_review", Boolean.class)).isTrue();
    }

    @Test
    @DisplayName("borrar un producto con reseñas con fotos no falla (ON DELETE CASCADE)")
    void deleteProductWithPhotos() throws Exception {
        multipart(product, "Bearer " + token, TestPhotos.jpeg(100, 100)).expectStatus().isCreated();
        catalog.deleteProduct(product);
        assertThat(filas("product_review")).isZero();
        assertThat(filas("product_review_image")).isZero();
    }

    @Test
    @DisplayName("evasión por ruta: con un segmento percent-encoded (%72eviews) la cuarta petición en la hora SIGUE siendo 429")
    void pathWithEncodedSegment() {
        // Spring casa la ruta ya decodificada, así que /%72eviews llega al controlador de reseñas. Si el límite
        // se decidiera por una regex sobre la URI cruda, esta ruta lo esquivaba y se podía publicar sin freno.
        java.net.URI encoded = java.net.URI
                .create("http://localhost:" + puerto() + "/api/catalog/products/" + product + "/%72eviews");
        int ultimo = 0;
        for (int i = 0; i < 4; i++) {
            ultimo = client.post().uri(encoded).header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).bodyValue(REVIEW_JSON).exchange()
                    .returnResult(String.class).getStatus().value();
        }
        assertThat(ultimo).isEqualTo(429);
        assertThat(filas("product_review")).isLessThanOrEqualTo(1);
    }

    @Test
    @DisplayName("cupo ajeno: un JWT falsificado con el sub de otro usuario NO gasta su cupo (sigue pudiendo publicar 3)")
    void forgedJwtDoesNotSpendAnothersQuota() {
        String forged = new com.nimbusds.jwt.PlainJWT(
                new com.nimbusds.jwt.JWTClaimsSet.Builder().subject(user.toString()).build()).serialize();
        for (int i = 0; i < 6; i++) {
            client.post().uri(url(product)).header("Authorization", "Bearer " + forged)
                    .contentType(MediaType.APPLICATION_JSON).bodyValue(REVIEW_JSON).exchange().expectStatus()
                    .isUnauthorized();
        }
        for (int i = 0; i < 3; i++) {
            client.post().uri(url(newProduct())).header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).bodyValue(REVIEW_JSON).exchange().expectStatus()
                    .isCreated();
        }
        assertThat(filas("product_review")).isEqualTo(3);
    }

    @Test
    @DisplayName("freno previo: la petición 31 desde una IP se corta en el FILTRO (policy review.ip.pre), sin llegar a seguridad")
    void priorThrottleByIp() throws Exception {
        byte[] photo = TestPhotos.jpeg(50, 50);
        for (int i = 0; i < 30; i++) {
            // Anónimas: las rechaza la seguridad (401) después del filtro, sin gastar cupos de usuario.
            multipart(product, null, photo).expectStatus().isUnauthorized();
        }
        multipart(product, null, photo).expectStatus().isEqualTo(429).expectHeader()
                .valueEquals("X-RateLimit-Policy", "review.ip.pre").expectHeader().exists("Retry-After").expectBody()
                .jsonPath("$.code").isEqualTo("REVIEW_RATE_LIMITED");
        verify(compressor, never()).dimensiones(any());
    }
}
