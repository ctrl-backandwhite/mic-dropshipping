package com.nexaplatform.dropshipping.integration;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.api.dto.in.BulkProductDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.BulkProductDtoIn.BulkReview;
import com.nexaplatform.dropshipping.api.dto.in.BulkProductDtoIn.BulkVariant;
import com.nexaplatform.dropshipping.api.mapper.ProductBulkExportMapper;
import com.nexaplatform.dropshipping.application.usecase.CatalogUseCase;
import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.domain.enums.ProductStatus;
import com.nexaplatform.dropshipping.infrastructure.integration.bus.CatalogoBusConsumer;
import com.nexaplatform.dropshipping.infrastructure.integration.bus.ProductoCertificado;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CategoryEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductImageEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductReviewEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * VIAJE COMPLETO de un producto verificado de PRE a PRO, sin Kafka de por medio pero con todo lo demás real:
 * el mapper de export, la serialización del evento tal y como viaja, el consumidor y el importador.
 *
 * <p>El destino ya tiene el producto con valores DISTINTOS y con lo que nace allí (reseña de un comprador,
 * listado de una tienda, señal de ranking). Se comprueba campo a campo que la réplica es fiel y que lo que
 * no viaja sobrevive. Es la prueba que habría cazado los huecos medidos el 19-nov-2026: 60 productos con
 * otro número de variantes, 22 con variantes inactivas en origen y activas en destino, 38 con otro peso,
 * y el upsert destructivo llevándose reseñas y listados.
 */
@DisplayName("Viaje completo PRE -> bus -> PRO")
class ViajeCompletoPorElBusIT extends BaseIntegration {

    private static final String EXTERNAL_ID = "BUS-IT-1";
    private static final ObjectMapper BUS = new ObjectMapper().findAndRegisterModules()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Autowired
    private CatalogUseCase catalogo;
    @Autowired
    private CategoryRepository categorias;
    @Autowired
    private ProductRepository productos;
    @Autowired
    private KafkaTemplate<String, Object> busMock;

    private final ProductBulkExportMapper exportador = new ProductBulkExportMapper();
    private UUID productoDestino;

    @BeforeEach
    void destinoConElProductoYaVivo() {
        jdbcTemplate.update("INSERT INTO supplier (id, external_id, source, name, country, rating, years_active, "
                + "verified, trust_pass) VALUES (gen_random_uuid(), 'SUP-BUS', '1688', 'Fábrica', 'CN', 4.8, 5, true, "
                + "true)");
        insertCategory("cat-a");
        insertCategory("cat-b");
        // El perfil de la categoría de DESTINO tiene batería: un NONE explícito de origen no puede perderse.
        jdbcTemplate.update("INSERT INTO category_customs_profile (id, category_slug, hs_code, material, usage_text, "
                + "battery_type) VALUES (gen_random_uuid(), 'cat-a', '999999', 'material-del-perfil', 'uso-del-perfil', "
                + "'LITHIUM_ION')");

        // Lo que PRO tenía de antes, cargado por el camino manual de siempre y con valores distintos.
        BulkProductDtoIn viejo = fichaBase("cat-b");
        viejo.setHsCode("111111");
        viejo.setBatteryType("LITHIUM_ION");
        viejo.setCustomsMaterial("viejo");
        viejo.setCustomsUsage("viejo");
        viejo.setWeightGrams(999);
        viejo.setPackageWeightGrams(999);
        viejo.setVariants(List.of(variante(null, "Rojo", "M", 1, true, 1)));
        viejo.setReviews(List.of(new BulkReview("Proveedor viejo", "ES", 5, "viejo", "viejo", "es", false, null)));
        productoDestino = catalogo.createProductManual(viejo);

        // Lo que nace en PRO y no existe en PRE: una reseña de un comprador, un listado y una señal.
        UUID comprador = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, created_at, updated_at, google_linked, "
                + "marketing_opt_out, free_trial_used) VALUES (?, 'bus@nx036.test', 'USER', true, now(), now(), false, "
                + "false, false)", comprador);
        jdbcTemplate.update(
                "INSERT INTO product_review (id, product_id, rating, body, source, language) "
                        + "VALUES (gen_random_uuid(), ?, 4, 'reseña de un comprador', 'CUSTOMER', 'es')",
                productoDestino);
        // Con su foto: las fotos de comprador son de ESTE entorno y no viajan por el bus.
        jdbcTemplate.update("INSERT INTO product_review_image (id, review_id, cdn_url, width, height, position) "
                + "SELECT gen_random_uuid(), id, 'https://img.test/media/ab/foto-de-comprador.webp', 800, 600, 0 "
                + "FROM product_review WHERE product_id = ? AND source = 'CUSTOMER'", productoDestino);
        UUID tienda = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO user_shop_connection (id, user_id, platform, shop_handle) "
                + "VALUES (?, ?, 'shopify', 'mi-tienda')", tienda, comprador);
        jdbcTemplate.update("INSERT INTO shop_product_listing (id, user_shop_connection_id, product_id, status) "
                + "VALUES (gen_random_uuid(), ?, ?, 'LISTED')", tienda, productoDestino);
        jdbcTemplate.update("INSERT INTO trend_signal (id, product_id, source, signal_type, value) "
                + "VALUES (gen_random_uuid(), ?, 'test', 'views', 10)", productoDestino);
    }

    @Test
    @DisplayName("La réplica es fiel campo a campo y lo que nace en destino sobrevive")
    void viajeCompleto() throws Exception {
        ProductEntity origen = productoVerificadoEnPre();
        BulkProductDtoIn ficha = exportador.toBulk(origen, List.of(), List.of(), List.of(),
                List.of(resenaDeOrigen(origen)));
        // Serializa y deserializa EXACTAMENTE como lo hace el bus: texto plano.
        String mensaje = BUS.writeValueAsString(ProductoCertificado.de(ficha));

        new CatalogoBusConsumer(catalogo, categorias, productos, busMock).recibirProducto(mensaje);

        // ── producto ──
        Map<String, Object> p = jdbcTemplate.queryForMap("SELECT p.*, c.slug AS categoria FROM product p "
                + "JOIN category c ON c.id = p.category_id WHERE p.external_id = ?", EXTERNAL_ID);
        assertThat(p.get("id")).isEqualTo(productoDestino); // se actualiza en sitio: mismo id
        assertThat(p.get("hs_code")).isEqualTo(origen.getHsCode());
        // NONE explícito de origen frente a un perfil de categoría CON batería: manda lo recibido.
        assertThat(p.get("battery_type")).isEqualTo("NONE");
        assertThat(p.get("country_of_origin")).isEqualTo("CN");
        assertThat(p.get("customs_material")).isEqualTo(origen.getCustomsMaterial());
        // Uso vacío en origen: queda vacío en destino, no el del perfil ni el viejo.
        assertThat(p.get("customs_usage")).isNull();
        assertThat(p.get("weight_grams")).isEqualTo(origen.getWeightGrams());
        assertThat(p.get("package_weight_grams")).isEqualTo(origen.getPackageWeightGrams());
        assertThat(p.get("categoria")).isEqualTo("cat-a");
        assertThat(p.get("status")).isEqualTo("ACTIVE");
        assertThat(p.get("verified")).isEqualTo(true);

        // ── variantes, una por una ──
        List<Map<String, Object>> variantes = jdbcTemplate
                .queryForList("SELECT id, sku, weight_grams, package_weight_grams, active, options_json::text AS op "
                        + "FROM product_variant WHERE product_id = ?", productoDestino);
        assertThat(variantes).hasSize(3);
        Map<String, Object> rojo = porColor(variantes, "Rojo");
        Map<String, Object> azul = porColor(variantes, "Azul");
        Map<String, Object> verde = porColor(variantes, "Verde");
        assertThat(rojo.get("weight_grams")).isEqualTo(120);
        assertThat(rojo.get("active")).isEqualTo(true);
        assertThat(azul.get("weight_grams")).isEqualTo(130);
        // Inactiva en origen: inactiva en destino (antes llegaba activa).
        assertThat(azul.get("active")).isEqualTo(false);
        assertThat(verde.get("weight_grams")).isEqualTo(140);
        assertThat(verde.get("active")).isEqualTo(true);
        // El id de la variante que ya existía (Rojo/M, sin SKU) se conserva: un carrito o un pedido que
        // apuntara a ella sigue apuntándola.
        assertThat(rojo.get("id")).isEqualTo(idDeLaVarianteDeAntes);

        // ── lo que nació en destino sobrevive ──
        assertThat(cuenta("product_review", "source = 'CUSTOMER'")).isEqualTo(1);
        // Y la foto de esa reseña de comprador sigue ahí: recibir el producto no la borra.
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM product_review_image WHERE cdn_url = "
                + "'https://img.test/media/ab/foto-de-comprador.webp'", Integer.class)).isEqualTo(1);
        assertThat(cuenta("shop_product_listing", "1=1")).isEqualTo(1);
        assertThat(cuenta("trend_signal", "1=1")).isEqualTo(1);
        // Las reseñas del proveedor se rehacen con las del mensaje (la vieja se va, la de origen llega).
        assertThat(jdbcTemplate.queryForList(
                "SELECT body FROM product_review WHERE product_id = ? " + "AND source = 'SUPPLIER'", String.class,
                productoDestino)).containsExactly("reseña de origen");
    }

    @Test
    @DisplayName("Una ficha sin partida no nace ACTIVE en destino y no toca lo que ya había")
    void fichaIncompletaNoTocaNada() throws Exception {
        ProductEntity origen = productoVerificadoEnPre();
        origen.setHsCode(null);
        BulkProductDtoIn ficha = exportador.toBulk(origen, List.of(), List.of(), List.of(), List.of());
        String mensaje = BUS.writeValueAsString(ProductoCertificado.de(ficha));
        when(busMock.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(null));

        new CatalogoBusConsumer(catalogo, categorias, productos, busMock).recibirProducto(mensaje);

        verify(busMock).send(eq("catalogo.descartes"), eq(EXTERNAL_ID), any());
        // El rechazo va a descartes (el KafkaTemplate del bus es un simulacro) y el producto sigue como estaba.
        assertThat(
                jdbcTemplate.queryForObject("SELECT hs_code FROM product WHERE id = ?", String.class, productoDestino))
                .isEqualTo("111111");
        assertThat(cuenta("product_review", "source = 'SUPPLIER'")).isEqualTo(1);
    }

    @Test
    @DisplayName("Una categoría que no existe en destino no se descarta: el mensaje se reintenta")
    void categoriaInexistenteSeReintenta() throws Exception {
        ProductEntity origen = productoVerificadoEnPre();
        origen.getCategory().setSlug("no-existe");
        BulkProductDtoIn ficha = exportador.toBulk(origen, List.of(), List.of(), List.of(), List.of());
        String mensaje = BUS.writeValueAsString(ProductoCertificado.de(ficha));
        CatalogoBusConsumer consumidor = new CatalogoBusConsumer(catalogo, categorias, productos, busMock);

        assertThatThrownBy(() -> consumidor.recibirProducto(mensaje)).isInstanceOf(IllegalStateException.class);
    }

    // ────────────────────────────────────────────── escenario

    private UUID idDeLaVarianteDeAntes;

    /** El producto tal y como está en PRE: verificado, con variantes (una sin SKU, una inactiva) y NONE explícito. */
    private ProductEntity productoVerificadoEnPre() {
        idDeLaVarianteDeAntes = jdbcTemplate.queryForObject("SELECT id FROM product_variant WHERE product_id = ?",
                UUID.class, productoDestino);
        CategoryEntity cat = CategoryEntity.builder().slug("cat-a").build();
        ProductEntity p = ProductEntity.builder().source("1688").externalId(EXTERNAL_ID).slug("origen-bus")
                .status(ProductStatus.ACTIVE).moq(1).build();
        p.setVerified(true);
        p.setCategory(cat);
        p.setTitleZh("连衣裙");
        p.setBasePrice(new BigDecimal("12.50"));
        p.setShippingCny(new BigDecimal("10"));
        p.setMargenInternoPct(new BigDecimal("16"));
        p.setHsCode("611241");
        p.setBatteryType("NONE");
        p.setCountryOfOrigin("CN");
        p.setCustomsMaterial("cotton");
        p.setCustomsUsage(null);
        p.setWeightGrams(350);
        p.setPackageWeightGrams(400);
        p.setTranslations(new ArrayList<>(List.of(ProductTranslationEntity.builder().product(p).language("es")
                .title("Vestido de verano").description("d").build())));
        p.setImages(new ArrayList<>(List.of(ProductImageEntity.builder().product(p).position(0).role("MAIN")
                .sourceUrl("https://cbu01.alicdn.com/img/a.jpg").build())));
        // Orden distinto al de destino a propósito; una sin SKU de las dos primeras, otra con SKU.
        p.setVariants(new ArrayList<>(List.of(variantePre(p, "Verde", "S", "SKU-3", 140, true),
                variantePre(p, "Azul", "L", null, 130, false), variantePre(p, "Rojo", "M", null, 120, true))));
        return p;
    }

    private static ProductVariantEntity variantePre(ProductEntity p, String color, String talla, String sku, int peso,
            boolean activa) {
        Map<String, String> opts = new LinkedHashMap<>();
        opts.put("Color", color);
        opts.put("Talla", talla);
        return ProductVariantEntity.builder().product(p).externalId(sku).sku(sku).price(new BigDecimal("12.50"))
                .stock(3).weightGrams(peso).options(opts).active(activa).build();
    }

    private static ProductReviewEntity resenaDeOrigen(ProductEntity p) {
        return ProductReviewEntity.builder().product(p).authorName("Ana").rating((short) 5).body("reseña de origen")
                .language("es").build();
    }

    private static BulkProductDtoIn fichaBase(String categoria) {
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setCategorySlug(categoria);
        r.setExternalId(EXTERNAL_ID);
        r.setTitleEs("Vestido de verano");
        r.setPrice(new BigDecimal("12.50"));
        r.setShippingCny(new BigDecimal("10"));
        r.setMargenInternoPct(new BigDecimal("16"));
        r.setCountryOfOrigin("CN");
        r.setImageUrls(List.of("https://cbu01.alicdn.com/img/a.jpg"));
        return r;
    }

    private static BulkVariant variante(String sku, String color, String talla, Integer peso, boolean activa,
            int stock) {
        BulkVariant v = new BulkVariant();
        v.setSku(sku);
        Map<String, String> opts = new LinkedHashMap<>();
        opts.put("Color", color);
        opts.put("Talla", talla);
        v.setOptionValues(opts);
        v.setWeightGrams(peso);
        v.setPrice(new BigDecimal("12.50"));
        v.setStock(stock);
        v.setActive(activa);
        return v;
    }

    private static Map<String, Object> porColor(List<Map<String, Object>> variantes, String color) {
        return variantes.stream().filter(v -> String.valueOf(v.get("op")).contains("\"" + color + "\"")).findFirst()
                .orElseThrow(() -> new AssertionError("falta la variante " + color + ": " + variantes));
    }

    private int cuenta(String tabla, String condicion) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM " + tabla + " WHERE product_id = ? AND " + condicion,
                Integer.class, productoDestino);
    }

    private void insertCategory(String slug) {
        jdbcTemplate.update("INSERT INTO category (id, slug, name_zh, position, active, source) "
                + "VALUES (gen_random_uuid(), ?, '服装', 0, true, '1688')", slug);
    }
}
