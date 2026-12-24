package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressFulfillmentService;
import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressFulfillmentService.ParcelDeclaration;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Lo cotizado, lo cobrado y lo declarado cuentan LO MISMO.
 *
 * <p>El derecho temporal de la Unión son 3 EUR por <b>línea de declaración</b>, y lo que separa una línea
 * de otra es la descripción con la que viaja cada mercancía. Cuando dos productos comparten un grupo
 * aprobado viajan con la misma descripción y son UNA línea: 3 EUR, no 6.
 *
 * <p><b>Por qué esta clase y no las unitarias.</b> Entre la vista previa y la guía hay tres resoluciones
 * distintas de la misma descripción —el checkout la calcula, el pedido la congela y el despacho la
 * transmite— y basta con que UNA deje de mirar el grupo para que el cliente vea un importe y se le cobre
 * otro. Ese descuadre no lo detecta ninguna prueba de un solo tramo: cada una seguiría en verde midiendo
 * su mitad. Aquí se compra de verdad por HTTP y se comprueba que los tres números coinciden.
 *
 * <p><b>El caso de control es parte de la prueba.</b> Sin aprobar el grupo, el mismo carrito paga el doble
 * y la guía emite dos líneas. Sin él, esta clase pasaría igual el día que la agrupación dejara de
 * aplicarse: estaría midiendo que el cálculo devuelve un número, no que devuelve ESTE.
 */
@TestPropertySource(properties = {"nexadrop.fulfillment.sync-enabled=false", "nexadrop.fulfillment.track-enabled=false",
        // Sin límite de bulto: los dos artículos viajan juntos. El reparto en bultos —que también decide
        // cuántas veces se cobra el derecho— ya lo certifica CustomsDutyIT; aquí se mide la AGRUPACIÓN.
        "nexadrop.yunexpress.max-parcel-weight-grams=0", "nexadrop.yunexpress.max-parcel-value-cents=0",
        "nexadrop.yunexpress.max-parcel-units=0"})
@Tag("customs")
@Tag("shipping")
@Tag("orders")
@Tag("fulfillment")
class GroupedDeclarationIT extends BaseIntegration {

    private static final String QUOTE = "/api/shipping/quote";
    private static final String CHECKOUT = "/api/me/orders/checkout";
    private static final String ADDRESSES = "/api/me/addresses";

    private static final String COUNTRY = "ES";

    /** La terna que comparten los dos productos, tal y como se teclea en el catálogo. */
    private static final String HS6 = "620443";
    private static final String MATERIAL = "Polyester woven fabric";
    private static final String USO = "Womens dress, daily wear";

    /** La descripción genérica aprobada: la que hace que la aduana cuente UNA línea en vez de dos. */
    private static final String GROUP_DESCRIPTION = "Women's or girls' dresses, of synthetic fibres";
    private static final String GROUP_DESCRIPTION_ZH = "女式合成纤维制连衣裙";

    /** Derecho por línea de declaración, sembrado en dólares para que no dependa de la tasa del día. */
    private static final int DUTY_PER_LINE_CENTS = 300;
    private static final int PORTE_CENTS = 900;

    private static final String CANAL = "FZZXR";
    private static final String CARRIER = "YUNEXPRESS";

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    /**
     * Doble del transportista, declarado de la CLASE CONCRETA y no de la interfaz.
     *
     * <p>Y no es un detalle de estilo: {@code @MockitoBean} sustituye el bean existente conservando su
     * NOMBRE, {@code yunExpressFulfillmentService}. Pedido como {@code FulfillmentProvider}, el doble
     * deja de ser un {@code YunExpressFulfillmentService}, y {@code CarrierRateSyncService} —que
     * necesita el sondeo de tarifas, que solo existe en la clase— ya no puede inyectarlo: el contexto
     * entero se cae con un BeanNotOfRequiredTypeException. Como la clase implementa la interfaz, el
     * doble sigue valiendo para todo lo que esta prueba le pide.
     */
    @MockitoBean
    private YunExpressFulfillmentService fulfillment;

    /**
     * El repositorio real, para armar el servicio de despacho a mano.
     *
     * <p>No se puede inyectar el bean: {@code YunExpressFulfillmentService} <b>es</b> el
     * {@link FulfillmentProvider} de la aplicación, así que el doble de arriba ya ocupa su sitio.
     * {@code declaredParcels} no necesita ninguna de las otras colaboraciones —solo el pedido y los
     * productos—, que es justo por lo que se puede construir así sin falsear nada de lo que se mide.
     */
    @Autowired
    private ProductRepository products;

    @Autowired
    private OrderRepository orders;

    @Autowired
    private MarginService marginService;

    @Autowired
    private PlatformTransactionManager transactions;

    private String customerToken;
    private UUID blueDress;
    private UUID redDress;
    private UUID addressId;

    @BeforeEach
    void prepareScenario() {
        // Las reglas de margen se cachean al arrancar el contexto, antes del TRUNCATE: sin invalidar, una
        // regla fantasma marcaría precios que no salen de este escenario.
        marginService.invalidateCache();
        UUID customerId = UUID.randomUUID();
        customerToken = jwt.userToken(customerId, "compradora@nx036.local", "USER");
        insertUser(customerId, "compradora@nx036.local");
        creditWallet(customerId, 100_000L);

        // Dos productos de la MISMA terna con títulos distintos: sin grupo aprobado son dos líneas.
        blueDress = insertDress("Blue midi dress", "蓝色连衣裙");
        redDress = insertDress("Red floral dress", "红色碎花连衣裙");

        insertVat(COUNTRY, 2100);
        insertCustomsRule(COUNTRY, DUTY_PER_LINE_CENTS);

        when(fulfillment.isSupported(anyString())).thenReturn(true);
        when(fulfillment.name()).thenReturn(CARRIER);
        when(fulfillment.quote(anyString(), any()))
                .thenReturn(new ShippingQuote(true, COUNTRY, PORTE_CENTS, "Standard Shipping", "Standard Shipping", 5,
                        8, "EU", List.of(new ShippingOption(CANAL, "Apparel line", PORTE_CENTS, 5, 8))));

        addressId = createAddress();
    }

    @Test
    @DisplayName("con el grupo aprobado, la vista previa, el pedido y la guía cuentan UNA línea de 3 EUR")
    void quotedChargedAndDeclaredCountTheSame() {
        approveTheGroup();

        // 1 · La vista previa: el arancel del carrito es UN derecho, no dos.
        JsonNode previousOne = quote();
        assertThat(previousOne.get("customsHandlingUsdCents").asInt())
                .as("dos vestidos de la misma terna son UNA línea de declaración").isEqualTo(DUTY_PER_LINE_CENTS);

        // 2 · El pedido cobra ESO y congela con qué descripción se declaró. Sin el snapshot, aprobar o
        // retirar el grupo después de cobrar cambiaría lo que se declara y el pedido dejaría de cuadrar.
        UUID orderId = payWithWallet();
        assertThat(intOf("SELECT customs_duty_cents FROM customer_order WHERE id = ?", orderId))
                .isEqualTo(DUTY_PER_LINE_CENTS);
        assertThat(frozenDescriptions(orderId)).as("las dos líneas se congelan con la descripción del grupo")
                .containsExactly(GROUP_DESCRIPTION, GROUP_DESCRIPTION);
        assertThat(frozenDescriptionsZh(orderId))
                .as("y con su chino: una línea de la declaración lleva un solo EName y un solo CName")
                .containsExactly(GROUP_DESCRIPTION_ZH, GROUP_DESCRIPTION_ZH);

        // 3 · La guía transmite UNA sola línea, con los dos artículos dentro.
        List<ParcelDeclaration> declared = declarationOf(orderId);
        assertThat(declared).hasSize(1);
        assertThat(declared.get(0).eName()).isEqualTo(GROUP_DESCRIPTION);
        assertThat(declared.get(0).cName()).isEqualTo(GROUP_DESCRIPTION_ZH);
        assertThat(declared.get(0).quantity()).isEqualTo(2);
    }

    @Test
    @DisplayName("sin aprobar el grupo, el mismo carrito paga dos derechos y la guía emite dos líneas")
    void withoutApprovalNothingGroupsAndItOverCharges() {
        // El control de la prueba anterior. Un grupo sin firmar NO agrupa: cada producto sigue siendo su
        // propia línea. Se cobra de más en el peor caso, nunca de menos, que es la salvaguarda que impide
        // que cargar catálogo abarate el arancel por accidente.
        seedGroup(null);

        assertThat(quote().get("customsHandlingUsdCents").asInt()).isEqualTo(2 * DUTY_PER_LINE_CENTS);

        UUID orderId = payWithWallet();
        assertThat(declarationOf(orderId)).hasSize(2);
    }

    @Test
    @DisplayName("con la agrupación apagada en el país, ese destino vuelve a contar una línea por producto")
    void theCountrySwitchReturnsTheDestinationToTheUsualBehavior() {
        // El freno de mano por destino: si una aduana empezara a contar distinto, se apaga ESE país sin
        // desplegar y sin tocar los grupos aprobados, que siguen valiendo para los otros 26.
        approveTheGroup();
        jdbcTemplate.update(
                "UPDATE country_customs_rule SET group_declaration_lines = false" + " WHERE country_code = ?", COUNTRY);

        assertThat(quote().get("customsHandlingUsdCents").asInt()).isEqualTo(2 * DUTY_PER_LINE_CENTS);
        assertThat(declarationOf(payWithWallet())).hasSize(2);
    }

    /* ==================================================================================
     *  El recorrido del cliente
     * ================================================================================== */

    private JsonNode quote() {
        String body = """
                {"country":"%s","region":null,"couponCode":null,"shippingOptionCode":"%s",
                 "items":[{"productId":"%s","quantity":1},{"productId":"%s","quantity":1}]}
                """.formatted(COUNTRY, CANAL, blueDress, redDress);
        return body(client.post().uri(QUOTE).header(HttpHeaders.AUTHORIZATION, bearer(customerToken))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isOk());
    }

    private UUID payWithWallet() {
        String body = """
                {"shippingAddressId":"%s","paymentMethod":"WALLET","shippingOptionCode":"%s",
                 "items":[{"productId":"%s","quantity":1},{"productId":"%s","quantity":1}]}
                """.formatted(addressId, CANAL, blueDress, redDress);
        JsonNode order = body(client.post().uri(CHECKOUT).header(HttpHeaders.AUTHORIZATION, bearer(customerToken))
                // La clave de idempotencia es OBLIGATORIA en todo lo que mueve dinero: sin ella el
                // servidor responde 400. Un arnés de prueba es un cliente más y tiene que mandarla.
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body).exchange().expectStatus().isCreated());
        return UUID.fromString(order.get("id").asText());
    }

    private UUID createAddress() {
        String body = """
                {"fullName":"Compradora de prueba","phone":"+34600000000","line1":"Gran Via 1",
                 "city":"Madrid","state":"M","postalCode":"28013","country":"%s","isDefault":true}
                """.formatted(COUNTRY);
        JsonNode created = body(client.post().uri(ADDRESSES).header(HttpHeaders.AUTHORIZATION, bearer(customerToken))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isCreated());
        return UUID.fromString(created.get("id").asText());
    }

    /**
     * Lo que se le transmitiría al transportista para ese pedido.
     *
     * <p>Va dentro de una transacción porque las líneas del pedido se cargan en diferido: leerlas fuera
     * de sesión revienta con {@code LazyInitializationException}. En producción esto ocurre dentro del
     * despacho, que sí es transaccional.
     */
    private List<ParcelDeclaration> declarationOf(UUID orderId) {
        YunExpressFulfillmentService clearance = new YunExpressFulfillmentService(null, null, null, null, products,
                null, null, null, null, new OrderDeclaration(products, new CustomsDutyLinesService(null)), null);
        return new TransactionTemplate(transactions)
                .execute(status -> clearance.declaredParcels(orders.findById(orderId).orElseThrow()));
    }

    /* ==================================================================================
     *  Semillas
     * ================================================================================== */

    /** El grupo de la terna con su firma puesta: a partir de aquí los dos vestidos son una sola línea. */
    private void approveTheGroup() {
        seedGroup(Instant.now());
    }

    /**
     * @param aprobadoEn cuándo se firmó, o {@code null} para dejarlo sin aprobar — que es lo que hace que
     *                   NO agrupe
     */
    private void seedGroup(Instant approvedAt) {
        jdbcTemplate.update(
                "INSERT INTO customs_declaration_group (id, hs6, material, usage_code, ename,"
                        + " cname, product_count, approved_at, approved_by, created_at, updated_at)"
                        + " VALUES (gen_random_uuid(), ?, ?, ?, ?, ?, 2, ?, ?, now(), now())",
                HS6, MATERIAL.toUpperCase(), USO.toUpperCase(), GROUP_DESCRIPTION, GROUP_DESCRIPTION_ZH,
                approvedAt == null ? null : java.sql.Timestamp.from(approvedAt),
                approvedAt == null ? null : "admin@nx036.local");
    }

    /**
     * Un vestido con todo lo que la aduana exige: título en inglés (el EName de siempre), título en chino
     * con ideogramas de verdad, partida, material, uso, peso y precio.
     */
    private UUID insertDress(String titleEn, String titleZh) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update("INSERT INTO product (id, slug, external_id, source, title_zh, status, moq,"
                + " base_price, currency, shipping_cny, iva_cny, weight_grams, hs_code, customs_material,"
                + " customs_usage, country_of_origin, created_at, updated_at)"
                + " VALUES (?, ?, ?, 'TEST', ?, 'ACTIVE', 1, 20.0000, 'USD', 0, 0, 300, ?, ?, ?, 'CN',"
                + " now(), now())", id, "vestido-" + suffix, "ext-" + suffix, titleZh, HS6, MATERIAL, USO);
        insertTranslation(id, "en", titleEn);
        insertTranslation(id, "zh", titleZh);
        insertTranslation(id, "es", titleEn);
        return id;
    }

    private void insertTranslation(UUID productId, String language, String titulo) {
        jdbcTemplate.update(
                "INSERT INTO product_translation (id, product_id, language, title, created_at,"
                        + " updated_at) VALUES (gen_random_uuid(), ?, ?, ?, now(), now())",
                productId, language, titulo);
    }

    private void insertUser(UUID id, String email) {
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, language, created_at, updated_at)"
                + " VALUES (?, ?, 'USER', true, 'es', now(), now())", id, email);
    }

    private void creditWallet(UUID id, long centimos) {
        jdbcTemplate.update("INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents,"
                + " currency_default, status, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, ?, 0, 'USD', 'ACTIVE', now(), now())", id, centimos);
    }

    private void insertVat(String pais, int rateBps) {
        jdbcTemplate.update(
                "INSERT INTO country_tax_rate (id, country_code, label, rate_bps, active,"
                        + " created_at, updated_at) VALUES (gen_random_uuid(), ?, 'IVA', ?, true, now(), now())",
                pais, rateBps);
    }

    /** Regla de aduana del destino con el derecho por línea en USD y sin franquicia configurada. */
    private void insertCustomsRule(String pais, int dutyUsdCents) {
        jdbcTemplate.update("INSERT INTO country_customs_rule (id, country_code, tax_mode,"
                + " de_minimis_amount, de_minimis_currency, over_threshold_policy, per_article_fee_amount,"
                + " per_article_fee_currency, group_declaration_lines, active, created_at, updated_at)"
                + " VALUES (gen_random_uuid(), ?, 'DDP', 0, 'USD', 'SURCHARGE', ?::numeric, 'USD', true,"
                + " true, now(), now())", pais, BigDecimal.valueOf(dutyUsdCents, 2).toPlainString());
    }

    /* ==================================================================================
     *  Utilidades
     * ================================================================================== */

    private List<String> frozenDescriptions(UUID orderId) {
        return jdbcTemplate.queryForList(
                "SELECT declared_description FROM order_item WHERE order_id = ?" + " ORDER BY declared_description",
                String.class, orderId);
    }

    private List<String> frozenDescriptionsZh(UUID orderId) {
        return jdbcTemplate.queryForList("SELECT declared_description_zh FROM order_item WHERE order_id = ?"
                + " ORDER BY declared_description_zh", String.class, orderId);
    }

    private Integer intOf(String sql, UUID id) {
        return jdbcTemplate.queryForObject(sql, Integer.class, id);
    }

    private JsonNode body(WebTestClient.ResponseSpec reply) {
        String text = reply.expectBody(String.class).returnResult().getResponseBody();
        try {
            return JSON.readTree(text == null ? "{}" : text);
        } catch (JacksonException e) {
            throw new IllegalStateException("Respuesta no es JSON: " + text, e);
        }
    }
}
