package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Certificación del CARRITO SINCRONIZADO por HTTP contra un Postgres real (Testcontainers).
 *
 * <p>Por qué existe: hasta ahora el carrito activo vivía en {@code localStorage}, de modo que era del
 * DISPOSITIVO y no de la persona — lo añadido en la web no aparecía en la app. Aquí se comprueba lo que
 * de verdad importa de haberlo subido al servidor: que la cesta viaja entre sesiones, que la identidad de
 * una línea es (producto, variante), que fundir no pierde unidades, que el MOQ es un suelo… y, sobre
 * todo, que <b>nadie puede tocar la cesta de otro</b>. Esa última parte no es teórica: en este proyecto ya
 * hubo IDOR reales (pago, Academy, partner), así que aquí queda fijada con pruebas.
 */
@DisplayName("Carrito sincronizado · la cesta sigue a la persona, no al dispositivo")
@Tag("orders")
class CartSyncFlowIT extends BaseIntegration {

    private static final String CART = "/api/me/cart";
    private static final String CART_MERGE = "/api/me/cart/merge";

    private static final ParameterizedTypeReference<List<Map<String, Object>>> LINES = new ParameterizedTypeReference<>() {
    };

    private UUID ownerId;
    /** Dos tokens del MISMO usuario: la web y la app, cada una con su sesión. */
    private String tokenWeb;
    private String tokenApp;
    private String intruderToken;
    private UUID productId;
    private UUID redVariant;
    private UUID blueVariant;

    @BeforeEach
    void prepareScenario() {
        ownerId = createUser("dueno-" + UUID.randomUUID() + "@example.com");
        tokenWeb = jwt.userToken(ownerId, "dueno@example.com", "USER");
        tokenApp = jwt.userToken(ownerId, "dueno@example.com", "USER");
        intruderToken = jwt.userToken(createUser("intruso-" + UUID.randomUUID() + "@example.com"),
                "intruso@example.com", "USER");
        productId = createProduct(1);
        redVariant = createVariant(productId, "ROJA");
        blueVariant = createVariant(productId, "AZUL");
    }

    /* ============================== La cesta sigue a la persona ============================== */

    /**
     * El motivo de toda la funcionalidad: lo añadido desde la web tiene que aparecer en la app sin que
     * nadie sincronice nada a mano.
     */
    @Test
    @DisplayName("lo añadido en la web aparece en la app: misma cuenta, otra sesión")
    void whatIsAddedOnTheWebAppearsInTheApp() {
        save(tokenWeb, linea(productId, redVariant, 2));

        List<Map<String, Object>> enLaApp = list(tokenApp);

        assertThat(enLaApp).hasSize(1);
        assertThat(enLaApp.get(0)).containsEntry("productId", productId.toString())
                .containsEntry("variantId", redVariant.toString()).containsEntry("quantity", 2)
                .containsEntry("title", "Camisa");
    }

    /**
     * PUT FIJA la cantidad, no la suma. Es lo que permite bajar de 5 a 2 desde la pantalla del carrito y
     * lo que hace que un reintento por red inestable —lo normal en móvil— no duplique el pedido.
     */
    @Test
    @DisplayName("guardar dos veces la misma línea fija la cantidad, no la duplica")
    void savingTwiceSetsTheQuantity() {
        save(tokenWeb, linea(productId, redVariant, 5));
        List<Map<String, Object>> after = save(tokenApp, linea(productId, redVariant, 2));

        assertThat(after).hasSize(1);
        assertThat(after.get(0)).containsEntry("quantity", 2);
    }

    @Test
    @DisplayName("dos variantes del mismo producto son dos líneas distintas")
    void twoVariantsAreTwoLines() {
        save(tokenWeb, linea(productId, redVariant, 1));
        save(tokenWeb, linea(productId, blueVariant, 3));

        List<Map<String, Object>> cesta = list(tokenWeb);

        assertThat(cesta).hasSize(2);
        assertThat(cesta).extracting(l -> l.get("variantId")).containsExactlyInAnyOrder(redVariant.toString(),
                blueVariant.toString());
        assertThat(quantityOf(cesta, blueVariant)).isEqualTo(3);
    }

    /** El producto base (sin variante) es una línea más, y no colisiona con las de sus variantes. */
    @Test
    @DisplayName("el producto sin variante convive con sus variantes como una línea propia")
    void theBaseProductCoexistsWithItsVariants() {
        save(tokenWeb, linea(productId, null, 1));
        save(tokenWeb, linea(productId, redVariant, 1));
        save(tokenWeb, linea(productId, null, 4));

        List<Map<String, Object>> cesta = list(tokenWeb);

        assertThat(cesta).hasSize(2);
        assertThat(quantityOf(cesta, null)).as("la línea sin variante se actualizó, no se duplicó").isEqualTo(4);
    }

    /* ============================== Fusión al iniciar sesión ============================== */

    /**
     * Quien llenó la cesta sin sesión y luego entra no puede perder unidades por ninguno de los dos lados:
     * 3 en la cuenta + 2 del navegador = 5, y lo que solo estaba en local se añade.
     */
    @Test
    @DisplayName("al fundir, las cantidades de la misma línea se SUMAN")
    void whenMergingQuantitiesAreAdded() {
        save(tokenWeb, linea(productId, redVariant, 3));

        List<Map<String, Object>> after = merge(tokenApp,
                List.of(linea(productId, redVariant, 2), linea(productId, blueVariant, 1)));

        assertThat(after).hasSize(2);
        assertThat(quantityOf(after, redVariant)).as("3 de la cuenta + 2 del navegador").isEqualTo(5);
        assertThat(quantityOf(after, blueVariant)).as("lo que solo estaba en local se añade").isEqualTo(1);
    }

    @Test
    @DisplayName("fundir una lista vacía deja la cesta como estaba")
    void mergingAnEmptyListChangesNothing() {
        save(tokenWeb, linea(productId, redVariant, 2));

        assertThat(merge(tokenApp, List.of())).hasSize(1);
    }

    /* ============================== Reglas de negocio ============================== */

    /**
     * El pedido mínimo es del PRODUCTO, sumando sus variantes (19-dic-2026): una línea puede quedar por debajo
     * mientras el comprador compone el mínimo con otras variantes. Se guarda lo pedido y se devuelve el MOQ del
     * catálogo para que el cliente avise; el alta del pedido lo exige.
     */
    @Test
    @DisplayName("una línea guarda lo pedido aunque quede por debajo del MOQ del producto")
    void aLineMayStayBelowTheMoq() {
        UUID withMinimum = createProduct(10);

        List<Map<String, Object>> after = save(tokenWeb, linea(withMinimum, null, 4));

        assertThat(after.get(0)).containsEntry("quantity", 4).containsEntry("moq", 10);
    }

    @Test
    @DisplayName("una cantidad de cero se rechaza (400) y no crea línea")
    void aZeroQuantityIsRejected() {
        rejectedSave(tokenWeb, linea(productId, redVariant, 0), 400);

        assertThat(list(tokenWeb)).isEmpty();
    }

    @Test
    @DisplayName("un producto que no existe en el catálogo se rechaza (404)")
    void aNonexistentProductIsRejected() {
        rejectedSave(tokenWeb, linea(UUID.randomUUID(), null, 1), 404);

        assertThat(list(tokenWeb)).isEmpty();
    }

    /* ============================== Quitar y vaciar ============================== */

    @Test
    @DisplayName("quitar una línea con variante deja intactas las demás")
    void removingALineKeepsTheOthers() {
        save(tokenWeb, linea(productId, redVariant, 1));
        save(tokenWeb, linea(productId, blueVariant, 2));

        List<Map<String, Object>> after = remove(tokenApp, productId, redVariant);

        assertThat(after).hasSize(1);
        assertThat(after.get(0)).containsEntry("variantId", blueVariant.toString());
    }

    /** Lo necesita el cierre del pedido: al cobrar, la cesta se vacía en todos los dispositivos a la vez. */
    @Test
    @DisplayName("vaciar la cesta la deja vacía también en la otra sesión")
    void clearingTheCartEmptiesItEverywhere() {
        save(tokenWeb, linea(productId, redVariant, 1));
        save(tokenWeb, linea(productId, blueVariant, 2));

        assertThat(clear(tokenWeb)).isEmpty();
        assertThat(list(tokenApp)).isEmpty();
        assertThat(linesInDb(ownerId)).isZero();
    }

    /* ============================== Aislamiento entre cuentas (IDOR) ============================== */

    /**
     * La prueba que fija el aislamiento. El identificador de usuario sale SIEMPRE de la autenticación, así
     * que un segundo cliente —autenticado, pero otro— no puede leer, modificar, quitar ni vaciar la cesta
     * del primero. Cada aserción comprueba además que la cesta del dueño queda EXACTAMENTE como estaba.
     */
    @Test
    @DisplayName("un usuario no puede leer, tocar ni vaciar la cesta de otro")
    void aUserCannotAffectAnothersCart() {
        save(tokenWeb, linea(productId, redVariant, 4));

        assertThat(list(intruderToken)).as("la cesta ajena no se lee: cada uno ve la suya").isEmpty();

        assertThat(remove(intruderToken, productId, redVariant))
                .as("quitar solo alcanza a la propia cesta (la del intruso, vacía)").isEmpty();
        assertThat(clear(intruderToken)).as("vaciar tampoco cruza de cuenta").isEmpty();

        // Y el intruso guardando la MISMA línea se la guarda en SU cesta, sin pisar la del dueño.
        assertThat(save(intruderToken, linea(productId, redVariant, 99))).hasSize(1);

        List<Map<String, Object>> ofOwner = list(tokenWeb);
        assertThat(ofOwner).as("la cesta del dueño sigue intacta tras todo lo anterior").hasSize(1);
        assertThat(ofOwner.get(0)).containsEntry("quantity", 4);
        assertThat(linesInDb(ownerId)).isEqualTo(1);
    }

    @Test
    @DisplayName("sin autenticación no hay carrito: 401 en todas las operaciones")
    void withoutAuthenticationThereIsNoCart() {
        client.get().uri(CART).exchange().expectStatus().isUnauthorized();
        client.put().uri(CART).contentType(MediaType.APPLICATION_JSON).bodyValue(linea(productId, redVariant, 1))
                .exchange().expectStatus().isUnauthorized();
        client.post().uri(CART_MERGE).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(List.of(linea(productId, redVariant, 1))).exchange().expectStatus().isUnauthorized();
        client.delete().uri(CART + "/" + productId).exchange().expectStatus().isUnauthorized();
        client.delete().uri(CART).exchange().expectStatus().isUnauthorized();
    }

    /* ============================== Utilidades ============================== */

    private List<Map<String, Object>> list(String token) {
        return client.get().uri(CART).header(HttpHeaders.AUTHORIZATION, bearer(token)).exchange().expectStatus().isOk()
                .expectBody(LINES).returnResult().getResponseBody();
    }

    /** Guarda una línea y devuelve la cesta resultante (el caso bueno: 200). */
    private List<Map<String, Object>> save(String token, Map<String, Object> linea) {
        return client.put().uri(CART).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(linea).exchange().expectStatus().isOk()
                .expectBody(LINES).returnResult().getResponseBody();
    }

    /**
     * Guardado que debe FALLAR: solo se comprueba el estado. El cuerpo de un error es el sobre de error
     * de la aplicación, no una lista de líneas, así que intentar leerlo como lista rompería el test por el
     * motivo equivocado.
     */
    private void rejectedSave(String token, Map<String, Object> linea, int expectedStatus) {
        client.put().uri(CART).header(HttpHeaders.AUTHORIZATION, bearer(token)).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(linea).exchange().expectStatus().isEqualTo(expectedStatus);
    }

    private List<Map<String, Object>> merge(String token, List<Map<String, Object>> lineas) {
        return client.post().uri(CART_MERGE).header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(lineas).exchange().expectStatus().isOk()
                .expectBody(LINES).returnResult().getResponseBody();
    }

    private List<Map<String, Object>> remove(String token, UUID product, UUID variant) {
        String uri = CART + "/" + product + (variant == null ? "" : "?variantId=" + variant);
        return client.delete().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(token)).exchange().expectStatus()
                .isOk().expectBody(LINES).returnResult().getResponseBody();
    }

    private List<Map<String, Object>> clear(String token) {
        return client.delete().uri(CART).header(HttpHeaders.AUTHORIZATION, bearer(token)).exchange().expectStatus()
                .isOk().expectBody(LINES).returnResult().getResponseBody();
    }

    /** Cantidad de la línea de esa variante ({@code null} = producto base), o 0 si no está en la cesta. */
    private int quantityOf(List<Map<String, Object>> cesta, UUID variant) {
        String wanted = variant == null ? null : variant.toString();
        return cesta.stream().filter(l -> Objects.equals(l.get("variantId"), wanted))
                .map(l -> (Integer) l.get("quantity")).findFirst().orElse(0);
    }

    /** Cuerpo de una línea tal como lo manda el cliente: sin ningún identificador de usuario. */
    private Map<String, Object> linea(UUID product, UUID variant, int quantity) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("productId", product.toString());
        body.put("variantId", variant == null ? null : variant.toString());
        body.put("sku", "SKU-" + (variant == null ? "BASE" : variant.toString().substring(0, 8)));
        body.put("slug", "camisa");
        body.put("title", "Camisa");
        body.put("image", "https://cdn.local/camisa.jpg");
        body.put("variantLabel", variant == null ? null : "Color");
        body.put("unitPriceSource", new BigDecimal("10.00"));
        body.put("sourceCurrency", "EUR");
        body.put("quantity", quantity);
        // MOQ "de pintado" mandado por el cliente: el backend lo ignora y devuelve el del catálogo.
        body.put("moq", 1);
        body.put("unitPriceDisplay", new BigDecimal("12.00"));
        body.put("displayCurrency", "EUR");
        body.put("displaySymbol", "€");
        return body;
    }

    private UUID createUser(String email) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email, role, active, created_at, updated_at)"
                + " VALUES (?, ?, 'USER', true, now(), now())", id, email);
        return id;
    }

    private UUID createProduct(int moq) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, status, moq,"
                        + " base_price, currency, weight_grams, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'TEST', '衬衫', 'ACTIVE', ?, 10.0000, 'EUR', 500, now(), now())",
                id, "camisa-" + suffix, "ext-" + suffix, moq);
        return id;
    }

    private UUID createVariant(UUID product, String color) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product_variant (id, product_id, external_id, sku, title, price,"
                        + " stock, active, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, 10.0000, 100, true, now(), now())",
                id, product, "var-" + suffix, "SKU-" + suffix, color);
        return id;
    }

    private int linesInDb(UUID userId) {
        Integer total = jdbcTemplate.queryForObject("SELECT count(*) FROM cart_item WHERE user_id = ?", Integer.class,
                userId);
        return total == null ? 0 : total;
    }
}
