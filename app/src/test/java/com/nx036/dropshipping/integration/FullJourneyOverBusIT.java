package com.nx036.dropshipping.integration;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn;
import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn.BulkReview;
import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn.BulkVariant;
import com.nx036.dropshipping.catalog.api.mapper.ProductBulkExportMapper;
import com.nx036.dropshipping.catalog.application.usecase.CatalogUseCase;
import com.nx036.dropshipping.catalog.domain.enums.ProductStatus;
import com.nx036.dropshipping.catalog.infrastructure.integration.bus.CatalogBusConsumer;
import com.nx036.dropshipping.catalog.infrastructure.integration.bus.CertifiedProduct;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductReviewEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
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
@Tag("catalog")
class FullJourneyOverBusIT extends BaseIntegration {

    private static final String EXTERNAL_ID = "BUS-IT-1";
    private static final ObjectMapper BUS = new ObjectMapper().findAndRegisterModules()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Autowired
    private CatalogUseCase catalog;
    @Autowired
    private CategoryRepository categories;
    @Autowired
    private ProductRepository products;
    @Autowired
    private KafkaTemplate<String, Object> busMock;

    private final ProductBulkExportMapper exporter = new ProductBulkExportMapper();
    private UUID destinationProduct;

    @BeforeEach
    void destinationWithTheProductAlreadyLive() {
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
        BulkProductDtoIn oldOne = baseSheet("cat-b");
        oldOne.setHsCode("111111");
        oldOne.setBatteryType("LITHIUM_ION");
        oldOne.setCustomsMaterial("viejo");
        oldOne.setCustomsUsage("viejo");
        oldOne.setWeightGrams(999);
        oldOne.setPackageWeightGrams(999);
        oldOne.setVariants(List.of(variant(null, "Rojo", "M", 1, true, 1)));
        oldOne.setReviews(List.of(new BulkReview("Proveedor viejo", "ES", 5, "viejo", "viejo", "es", false, null)));
        destinationProduct = catalog.createProductManual(oldOne);

        // Lo que nace en PRO y no existe en PRE: una reseña de un comprador, un listado y una señal.
        UUID comprador = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, created_at, updated_at, google_linked, "
                + "marketing_opt_out, free_trial_used) VALUES (?, 'bus@nx036.test', 'USER', true, now(), now(), false, "
                + "false, false)", comprador);
        jdbcTemplate.update(
                "INSERT INTO product_review (id, product_id, rating, body, source, language) "
                        + "VALUES (gen_random_uuid(), ?, 4, 'reseña de un comprador', 'CUSTOMER', 'es')",
                destinationProduct);
        // Con su foto: las fotos de comprador son de ESTE entorno y no viajan por el bus.
        jdbcTemplate.update("INSERT INTO product_review_image (id, review_id, cdn_url, width, height, position) "
                + "SELECT gen_random_uuid(), id, 'https://img.test/media/ab/foto-de-comprador.webp', 800, 600, 0 "
                + "FROM product_review WHERE product_id = ? AND source = 'CUSTOMER'", destinationProduct);
        UUID store = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO user_shop_connection (id, user_id, platform, shop_handle) "
                + "VALUES (?, ?, 'shopify', 'mi-tienda')", store, comprador);
        jdbcTemplate.update("INSERT INTO shop_product_listing (id, user_shop_connection_id, product_id, status) "
                + "VALUES (gen_random_uuid(), ?, ?, 'LISTED')", store, destinationProduct);
        jdbcTemplate.update("INSERT INTO trend_signal (id, product_id, source, signal_type, value) "
                + "VALUES (gen_random_uuid(), ?, 'test', 'views', 10)", destinationProduct);
    }

    @Test
    @DisplayName("La réplica es fiel campo a campo y lo que nace en destino sobrevive")
    void fullJourney() throws Exception {
        ProductEntity origen = productVerifiedInPre();
        BulkProductDtoIn sheet = exporter.toBulk(origen, List.of(), List.of(), List.of(),
                List.of(sourceReview(origen)));
        // Serializa y deserializa EXACTAMENTE como lo hace el bus: texto plano.
        String message = BUS.writeValueAsString(CertifiedProduct.de(sheet));

        new CatalogBusConsumer(catalog, categories, products, busMock).receiveProduct(message);

        // ── producto ──
        Map<String, Object> p = jdbcTemplate.queryForMap("SELECT p.*, c.slug AS categoria FROM product p "
                + "JOIN category c ON c.id = p.category_id WHERE p.external_id = ?", EXTERNAL_ID);
        assertThat(p.get("id")).isEqualTo(destinationProduct); // se actualiza en sitio: mismo id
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
        List<Map<String, Object>> variants = jdbcTemplate
                .queryForList("SELECT id, sku, weight_grams, package_weight_grams, active, options_json::text AS op "
                        + "FROM product_variant WHERE product_id = ?", destinationProduct);
        assertThat(variants).hasSize(3);
        Map<String, Object> red = byColor(variants, "Rojo");
        Map<String, Object> blue = byColor(variants, "Azul");
        Map<String, Object> verde = byColor(variants, "Verde");
        assertThat(red.get("weight_grams")).isEqualTo(120);
        assertThat(red.get("active")).isEqualTo(true);
        assertThat(blue.get("weight_grams")).isEqualTo(130);
        // Inactiva en origen: inactiva en destino (antes llegaba activa).
        assertThat(blue.get("active")).isEqualTo(false);
        assertThat(verde.get("weight_grams")).isEqualTo(140);
        assertThat(verde.get("active")).isEqualTo(true);
        // El id de la variante que ya existía (Rojo/M, sin SKU) se conserva: un carrito o un pedido que
        // apuntara a ella sigue apuntándola.
        assertThat(red.get("id")).isEqualTo(previousVariantId);

        // ── lo que nació en destino sobrevive ──
        assertThat(count("product_review", "source = 'CUSTOMER'")).isEqualTo(1);
        // Y la foto de esa reseña de comprador sigue ahí: recibir el producto no la borra.
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM product_review_image WHERE cdn_url = "
                + "'https://img.test/media/ab/foto-de-comprador.webp'", Integer.class)).isEqualTo(1);
        assertThat(count("shop_product_listing", "1=1")).isEqualTo(1);
        assertThat(count("trend_signal", "1=1")).isEqualTo(1);
        // Las reseñas del proveedor se rehacen con las del mensaje (la vieja se va, la de origen llega).
        assertThat(jdbcTemplate.queryForList(
                "SELECT body FROM product_review WHERE product_id = ? " + "AND source = 'SUPPLIER'", String.class,
                destinationProduct)).containsExactly("reseña de origen");
    }

    @Test
    @DisplayName("Una ficha sin partida no nace ACTIVE en destino y no toca lo que ya había")
    void incompleteSheetTouchesNothing() throws Exception {
        ProductEntity origen = productVerifiedInPre();
        origen.setHsCode(null);
        BulkProductDtoIn sheet = exporter.toBulk(origen, List.of(), List.of(), List.of(), List.of());
        String message = BUS.writeValueAsString(CertifiedProduct.de(sheet));
        when(busMock.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(null));

        new CatalogBusConsumer(catalog, categories, products, busMock).receiveProduct(message);

        verify(busMock).send(eq("catalogo.descartes"), eq(EXTERNAL_ID), any());
        // El rechazo va a descartes (el KafkaTemplate del bus es un simulacro) y el producto sigue como estaba.
        assertThat(jdbcTemplate.queryForObject("SELECT hs_code FROM product WHERE id = ?", String.class,
                destinationProduct)).isEqualTo("111111");
        assertThat(count("product_review", "source = 'SUPPLIER'")).isEqualTo(1);
    }

    @Test
    @DisplayName("Una categoría que no existe en destino no se descarta: el mensaje se reintenta")
    void missingCategoryIsRetried() throws Exception {
        ProductEntity origen = productVerifiedInPre();
        origen.getCategory().setSlug("no-existe");
        BulkProductDtoIn sheet = exporter.toBulk(origen, List.of(), List.of(), List.of(), List.of());
        String message = BUS.writeValueAsString(CertifiedProduct.de(sheet));
        CatalogBusConsumer consumer = new CatalogBusConsumer(catalog, categories, products, busMock);

        assertThatThrownBy(() -> consumer.receiveProduct(message)).isInstanceOf(IllegalStateException.class);
    }

    // ────────────────────────────────────────────── escenario

    private UUID previousVariantId;

    /** El producto tal y como está en PRE: verificado, con variantes (una sin SKU, una inactiva) y NONE explícito. */
    private ProductEntity productVerifiedInPre() {
        previousVariantId = jdbcTemplate.queryForObject("SELECT id FROM product_variant WHERE product_id = ?",
                UUID.class, destinationProduct);
        CategoryEntity cat = CategoryEntity.builder().slug("cat-a").build();
        ProductEntity p = ProductEntity.builder().source("1688").externalId(EXTERNAL_ID).slug("origen-bus")
                .status(ProductStatus.ACTIVE).moq(1).build();
        p.setVerified(true);
        p.setCategory(cat);
        p.setTitleZh("连衣裙");
        p.setBasePrice(new BigDecimal("12.50"));
        p.setShippingCny(new BigDecimal("10"));
        p.setInternalMarginPct(new BigDecimal("16"));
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
        p.setVariants(new ArrayList<>(List.of(preVariant(p, "Verde", "S", "SKU-3", 140, true),
                preVariant(p, "Azul", "L", null, 130, false), preVariant(p, "Rojo", "M", null, 120, true))));
        return p;
    }

    private static ProductVariantEntity preVariant(ProductEntity p, String color, String sizeValue, String sku,
            int measuredWeight, boolean active) {
        Map<String, String> opts = new LinkedHashMap<>();
        opts.put("Color", color);
        opts.put("Talla", sizeValue);
        return ProductVariantEntity.builder().product(p).externalId(sku).sku(sku).price(new BigDecimal("12.50"))
                .stock(3).weightGrams(measuredWeight).options(opts).active(active).build();
    }

    private static ProductReviewEntity sourceReview(ProductEntity p) {
        return ProductReviewEntity.builder().product(p).authorName("Ana").rating((short) 5).body("reseña de origen")
                .language("es").build();
    }

    private static BulkProductDtoIn baseSheet(String category) {
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setCategorySlug(category);
        r.setExternalId(EXTERNAL_ID);
        r.setTitleEs("Vestido de verano");
        r.setPrice(new BigDecimal("12.50"));
        r.setShippingCny(new BigDecimal("10"));
        r.setMargenInternoPct(new BigDecimal("16"));
        r.setCountryOfOrigin("CN");
        r.setImageUrls(List.of("https://cbu01.alicdn.com/img/a.jpg"));
        return r;
    }

    private static BulkVariant variant(String sku, String color, String sizeValue, Integer measuredWeight,
            boolean active, int stock) {
        BulkVariant v = new BulkVariant();
        v.setSku(sku);
        Map<String, String> opts = new LinkedHashMap<>();
        opts.put("Color", color);
        opts.put("Talla", sizeValue);
        v.setOptionValues(opts);
        v.setWeightGrams(measuredWeight);
        v.setPrice(new BigDecimal("12.50"));
        v.setStock(stock);
        v.setActive(active);
        return v;
    }

    private static Map<String, Object> byColor(List<Map<String, Object>> variants, String color) {
        return variants.stream().filter(v -> String.valueOf(v.get("op")).contains("\"" + color + "\"")).findFirst()
                .orElseThrow(() -> new AssertionError("falta la variante " + color + ": " + variants));
    }

    private int count(String tabla, String condition) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM " + tabla + " WHERE product_id = ? AND " + condition,
                Integer.class, destinationProduct);
    }

    private void insertCategory(String slug) {
        jdbcTemplate.update("INSERT INTO category (id, slug, name_zh, position, active, source) "
                + "VALUES (gen_random_uuid(), ?, '服装', 0, true, '1688')", slug);
    }
}
