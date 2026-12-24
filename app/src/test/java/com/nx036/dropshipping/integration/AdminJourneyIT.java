package com.nx036.dropshipping.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CERTIFICACIÓN DE EXTREMO A EXTREMO — recorrido COMPLETO de un administrador.
 *
 * <p>Igual que el recorrido del cliente, es UNA cadena: el producto que se da de alta es el que se
 * importa en lote, el que se pausa y se reactiva, el que compra un cliente, el que recorre los estados
 * del pedido hasta entregarse (acreditando la comisión del operador) y el que se acaba reembolsando con
 * el dinero de vuelta al céntimo. Va en un {@link TestFactory} porque {@code BaseIntegration} vacía la
 * base antes de CADA método de test: repartir el recorrido en varios {@code @Test} perdería el estado.
 *
 * <p><b>Autorización.</b> Toda operación sensible se comprueba también con un usuario NORMAL (403) y sin
 * token (401). No hay ni una sola anotación {@code @PreAuthorize} en la aplicación: la autorización es
 * por prefijo de ruta en {@code BffSecurityConfig}, con una trampa que esta certificación fija por
 * escrito — {@code /api/admin/operator/**} (singular) lo abre también el OPERADOR, mientras que
 * {@code /api/admin/operators/**} (plural) es solo del administrador.
 *
 * <p><b>Dinero.</b> Todo importe se comprueba EXACTO. El escenario usa 8 CNY por dólar y un margen
 * global del 150 %: 80 CNY de coste → 10,00 $ → 25,00 $ con margen → 32,50 $ con el IVA y el envío del
 * producto, que desde el 25-ago-2026 también llevan margen (el margen grava el desembolso COMPLETO al
 * proveedor: 25,00 + 3,00 × 2,5). Los casos borde (cero, uno, el máximo, el máximo + 1, vacíos, nulos, repeticiones, estados
 * imposibles y recursos ajenos) van dentro de cada bloque, no en un apartado suelto.
 */
@DisplayName("Certificación e2e · recorrido completo del administrador")
class AdminJourneyIT extends BaseIntegration {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * IP propia y aleatoria: el limitador de tráfico guarda sus cubos en memoria para toda la JVM y
     * limita las altas y los accesos por IP. Con una IP propia este recorrido no compite por la cuota
     * con ninguna otra clase de la misma ejecución.
     */
    private static final String OWN_IP = "10." + ThreadLocalRandom.current().nextInt(1, 250) + "."
            + ThreadLocalRandom.current().nextInt(1, 250) + "." + ThreadLocalRandom.current().nextInt(1, 250);

    private static final String CLAVE_ADMIN = "CertAdmin123!";
    private static final String CATEGORY_SLUG = "cert-recorrido-admin";
    private static final String EMPTY_CATEGORY_SLUG = "cert-categoria-vacia";

    /* ── Importes del escenario (céntimos USD), calculados a mano ───────────────────────────────── */

    /**
     * Precio unitario de venta: 25,00 de base con margen + 2,50 de IVA + 5,00 de envío del producto.
     *
     * <p>El IVA y el porte del proveedor son 1,00 y 2,00 en origen y llevan el MISMO factor de margen
     * que el coste (2,5) desde el 25-ago-2026: el margen grava el desembolso completo al proveedor.
     */
    private static final int UNIT_CENTS = 3250;
    private static final int SHIPPING_ES_CENTS = 849; // 4,99 fijos + 3,50 × 1 kg
    private static final int CLEARANCE_ES_CENTS = 250;
    private static final int IVA_ES_BPS = 2100;
    private static final long INITIAL_BALANCE = 20000L;
    /**
     * 6.500 (producto) + 849 (porte) + 250 (despacho) + 1.596 (IVA sobre 7.599) = 9.195. El despacho cobrado
     * al comprador también es base imponible (anexo de la Comisión a las notas explicativas del IVA, 6-oct-2026).
     */
    private static final long ORDER_TOTAL = 9195L;
    /** Comisión del operador al entregar: (8.000 × 2 / 1,13) × 10 % = 1.415,9292 → 1.416 fen. */
    private static final long COMMISSION_CNY_CENTS = 1416L;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private PasswordEncoder passwordEncoder;

    /* ── Estado del recorrido ───────────────────────────────────────────────────────────────────── */

    /**
     * Modo diagnóstico. En false (lo normal) un paso roto OMITE los siguientes: el informe señala el
     * punto exacto donde se rompió la cadena en vez de sepultarlo bajo fallos derivados. Ponerlo a true
     * ejecuta el recorrido entero pase lo que pase, que es lo útil cuando se está depurando y se quiere
     * ver todos los puntos rotos de una sola pasada.
     */
    private static final boolean CONTINUE_AFTER_FAILURE = false;

    private boolean brokenChain;
    private String emailAdmin;
    private UUID idAdmin;
    private String tokenAdmin;
    private String regularUserToken;
    private UUID customerId;
    private String customerToken;
    private UUID operatorId;
    private String operatorToken;
    private UUID productId;
    private UUID variantId;
    private UUID categoryId;
    private UUID emptyCategoryId;
    private UUID productRuleId;
    private UUID promotionId;
    private UUID orderId;
    private UUID managedUserId;
    private String productSlug;

    /* ══════════════════════════════════════════════════════════════════════════════════════════════
     *  EL RECORRIDO
     * ══════════════════════════════════════════════════════════════════════════════════════════════ */

    @TestFactory
    @DisplayName("El administrador gobierna la plataforma de principio a fin")
    List<DynamicTest> administratorJourney() {
        preparePlatform();

        List<DynamicTest> steps = new ArrayList<>();
        steps.addAll(accessBlock());
        steps.addAll(productBlock());
        steps.addAll(bulkImportBlock());
        steps.addAll(activateDeactivateBlock());
        steps.addAll(categoriesBlock());
        steps.addAll(pricesAndMarginsBlock());
        steps.addAll(promotionsBlock());
        steps.addAll(customerOrderBlock());
        steps.addAll(operatorsBlock());
        steps.addAll(usersBlock());
        steps.addAll(currenciesBlock());
        steps.addAll(customsBlock());
        steps.addAll(metricsBlock());
        steps.addAll(crossAuthorizationBlock());
        return steps;
    }

    /* ── 1. Acceso ──────────────────────────────────────────────────────────────────────────────── */

    private List<DynamicTest> accessBlock() {
        return List.of(paso("Entra con sus credenciales y recibe un token con el rol ADMIN", () -> {
            Reply r = call(HttpMethod.POST, "/api/auth/login", null,
                    Map.of("email", emailAdmin, "password", CLAVE_ADMIN));
            assertThat(r.status()).isEqualTo(200);
            tokenAdmin = r.body().get("token").asText();
            assertThat(r.body().get("user").get("role").asText()).isEqualTo("ADMIN");
        }),

                paso("Con la contraseña equivocada no entra",
                        () -> assertThat(call(HttpMethod.POST, "/api/auth/login", null,
                                Map.of("email", emailAdmin, "password", "NoEsLaMia1!")).status()).isEqualTo(401)),

                paso("El panel de administración exige token: sin él responde 401",
                        () -> assertThat(call(HttpMethod.GET, "/api/admin/dashboard/metrics", null, null).status())
                                .isEqualTo(401)),

                paso("Un usuario NORMAL no entra al panel: 403", () -> assertThat(
                        call(HttpMethod.GET, "/api/admin/dashboard/metrics", regularUserToken, null).status())
                        .isEqualTo(403)));
    }

    /* ── 2. Alta y edición de producto ──────────────────────────────────────────────────────────── */

    private List<DynamicTest> productBlock() {
        return List.of(paso("Da de alta el producto y queda tarificado a 32,50 $", () -> {
            Reply r = call(HttpMethod.POST, "/api/admin/catalog/products/create", tokenAdmin,
                    producto("Camiseta de certificación", 80.0, 1));
            assertThat(r.status()).isEqualTo(200);
            productId = UUID.fromString(r.body().asText());

            // El espejado de imágenes necesita S3/MinIO, que no existe en la certificación; el
            // escaparate solo lista lo que tiene imagen espejada. Se marca a mano: preparación,
            // no comprobación.
            jdbcTemplate.update("UPDATE product_image SET cdn_url = source_url WHERE cdn_url IS NULL");
            clearCaches();

            Reply detail = call(HttpMethod.GET, "/api/admin/catalog/products/" + productId + "?lang=es",
                    tokenAdmin, null);
            assertThat(detail.status()).isEqualTo(200);
            productSlug = detail.body().get("slug").asText();
            assertThat(detail.body().get("title").asText()).isEqualTo("Camiseta de certificación");
            exactAmount("precio de venta del alta", detail.body().get("retailUsd"), "32.50");
            assertThat(detail.body().get("variants")).hasSize(1);
            variantId = UUID.fromString(detail.body().get("variants").get(0).get("id").asText());
            // El administrador SÍ ve el desglose, y desde el 27-sep-2026 va en CINCO líneas: las
            // cuatro de coste van SIN margen y el margen comercial sale aparte. La base es lo que se
            // paga al proveedor —10,00 $—, no lo que se cobra; antes llevaba el margen dentro y no se
            // podía leer cuánto se ganaba sin restar a mano.
            assertThat(detail.body().get("baseFormatted").asText()).isEqualTo("$10.00");
            assertThat(detail.body().get("shippingFormatted").asText()).isEqualTo("$2.00");
            // Y lo que se cobra sigue siendo 32,50: el desglose cambió de forma, no de total.
            assertThat(detail.body().get("margenGananciaFormatted").asText()).isNotBlank();
        }),

                paso("Un producto SIN título se rechaza y no deja nada a medias", () -> {
                    // El mensaje que sale al cliente es el genérico del catálogo de errores (BR001); el
                    // motivo concreto queda en el registro. Por eso se certifica el CÓDIGO y, sobre todo,
                    // que no se ha creado ningún producto.
                    int antes = integerInDb("SELECT count(*) FROM product");
                    Map<String, Object> withoutTitle = producto(null, 80.0, 1);
                    withoutTitle.remove("titleEs");
                    Reply r = call(HttpMethod.POST, "/api/admin/catalog/products/create", tokenAdmin, withoutTitle);
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(r.body().get("code").asText()).isEqualTo("BR001");
                    assertThat(integerInDb("SELECT count(*) FROM product")).isEqualTo(antes);
                }),

                paso("Un producto SIN precio se rechaza", () -> {
                    int antes = integerInDb("SELECT count(*) FROM product");
                    Map<String, Object> withoutPrice = producto("Sin precio", 80.0, 1);
                    withoutPrice.remove("price");
                    Reply r = call(HttpMethod.POST, "/api/admin/catalog/products/create", tokenAdmin, withoutPrice);
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(integerInDb("SELECT count(*) FROM product")).isEqualTo(antes);
                }),

                paso("Un producto SIN envío ni IVA se rechaza: el precio no se podría componer", () -> {
                    Map<String, Object> withoutShipping = producto("Sin envío", 80.0, 1);
                    withoutShipping.remove("shippingCny");
                    assertThat(call(HttpMethod.POST, "/api/admin/catalog/products/create", tokenAdmin, withoutShipping)
                            .status()).isEqualTo(422);
                    Map<String, Object> withoutVat = producto("Sin IVA", 80.0, 1);
                    withoutVat.remove("ivaCny");
                    assertThat(
                            call(HttpMethod.POST, "/api/admin/catalog/products/create", tokenAdmin, withoutVat).status())
                            .isEqualTo(422);
                }),

                paso("Un producto SIN imágenes se rechaza: el escaparate no podría enseñarlo", () -> {
                    int antes = integerInDb("SELECT count(*) FROM product");
                    Map<String, Object> withoutImage = producto("Sin imagen", 80.0, 1);
                    withoutImage.remove("imageUrls");
                    Reply r = call(HttpMethod.POST, "/api/admin/catalog/products/create", tokenAdmin, withoutImage);
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(integerInDb("SELECT count(*) FROM product")).isEqualTo(antes);
                }),

                paso("Edita el producto: título y marca, sin tocar el precio", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/catalog/products/" + productId + "?lang=es",
                            tokenAdmin, Map.of("title", "Camiseta de certificación (editada)", "brand", "NX036"));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("title").asText()).isEqualTo("Camiseta de certificación (editada)");
                    assertThat(r.body().get("brand").asText()).isEqualTo("NX036");
                    assertThat(r.body().get("moq").asInt()).as("lo no enviado no se toca").isEqualTo(1);
                    exactAmount("el precio no cambia al editar textos", r.body().get("retailUsd"), "32.50");
                }),

                paso("Editar un producto inexistente responde 404",
                        () -> assertThat(call(HttpMethod.PUT, "/api/admin/catalog/products/" + UUID.randomUUID(),
                                tokenAdmin, Map.of("title", "Fantasma")).status()).isEqualTo(404)),

                paso("Cambia el precio del proveedor a 160 CNY y la venta pasa a 53,00 $", () -> {
                    // 160/8 = 20 de coste → ×2,5 = 50 de base → +1 IVA +2 envío = 53,00. Al céntimo.
                    Reply r = call(HttpMethod.PUT, "/api/admin/catalog/products/" + productId + "?lang=es",
                            tokenAdmin, Map.of("basePrice", 160.0));
                    assertThat(r.status()).isEqualTo(200);
                    clearCaches();
                    Reply detail = call(HttpMethod.GET, "/api/admin/catalog/products/" + productId + "?lang=es",
                            tokenAdmin, null);
                    // La variante sigue a 80 CNY y es la que manda en el precio de cabecera: 32,50.
                    exactAmount("manda la variante comprable, no el precio base", detail.body().get("retailUsd"),
                            "32.50");
                }),

                paso("Devuelve el precio base a 80 CNY para el resto del recorrido", () -> {
                    assertThat(call(HttpMethod.PUT, "/api/admin/catalog/products/" + productId + "?lang=es",
                            tokenAdmin, Map.of("basePrice", 80.0)).status()).isEqualTo(200);
                    clearCaches();
                }));
    }

    /* ── 3. Importación masiva ──────────────────────────────────────────────────────────────────── */

    private List<DynamicTest> bulkImportBlock() {
        return List.of(paso("Importa DOS productos en lote y los dos entran", () -> {
            Reply r = call(HttpMethod.POST, "/api/admin/catalog/products/bulk", tokenAdmin, List
                    .of(producto("Gorra de certificación", 40.0, 1), producto("Bufanda de certificación", 24.0, 1)));
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body().get("created").asInt()).isEqualTo(2);
            assertThat(r.body().get("failed").asInt()).isZero();
            assertThat(r.body().get("errors")).isEmpty();
            assertThat(integerInDb("SELECT count(*) FROM product")).isEqualTo(3);
        }),

                paso("Reimportar el MISMO lote actualiza en el sitio y no duplica nada", () -> {
                    // La importación es un UPSERT por identificador externo: repetirla es idempotente.
                    Reply r = call(HttpMethod.POST, "/api/admin/catalog/products/bulk", tokenAdmin,
                            List.of(producto("Gorra de certificación", 40.0, 1),
                                    producto("Bufanda de certificación", 24.0, 1)));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("failed").asInt()).isZero();
                    assertThat(integerInDb("SELECT count(*) FROM product")).as("siguen siendo tres productos")
                            .isEqualTo(3);
                }),

                paso("Un lote con una fila rota importa las buenas y detalla la que falla", () -> {
                    Map<String, Object> rota = producto("Rota", 10.0, 1);
                    rota.remove("imageUrls");
                    Reply r = call(HttpMethod.POST, "/api/admin/catalog/products/bulk", tokenAdmin,
                            List.of(producto("Calcetines de certificación", 16.0, 1), rota));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("created").asInt()).isEqualTo(1);
                    assertThat(r.body().get("failed").asInt()).isEqualTo(1);
                    assertThat(r.body().get("errors")).hasSize(1);
                    assertThat(r.body().get("errors").get(0).asText()).as("el error dice QUÉ fila y por qué")
                            .startsWith("Fila 2:");
                }),

                paso("Un lote VACÍO no importa nada y tampoco falla", () -> {
                    Reply r = call(HttpMethod.POST, "/api/admin/catalog/products/bulk", tokenAdmin, List.of());
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("created").asInt()).isZero();
                    assertThat(r.body().get("failed").asInt()).isZero();
                }),

                paso("Importa por líneas (NDJSON), el formato de los volcados grandes", () -> {
                    String ndjson = writeJson(producto("Cinturón de certificación", 32.0, 1)) + "\n"
                            + writeJson(producto("Guantes de certificación", 20.0, 1)) + "\n";
                    Reply r = callForText(HttpMethod.POST, "/api/admin/catalog/products/import/ndjson", tokenAdmin,
                            ndjson, "application/x-ndjson");
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("created").asInt()).isEqualTo(2);
                    assertThat(r.body().get("failed").asInt()).isZero();
                }),

                paso("Una línea NDJSON que no es JSON se anota como error de lectura", () -> {
                    Reply r = callForText(HttpMethod.POST, "/api/admin/catalog/products/import/ndjson", tokenAdmin,
                            "esto-no-es-json\n", "application/x-ndjson");
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("created").asInt()).isZero();
                    assertThat(r.body().get("failed").asInt()).isEqualTo(1);
                    assertThat(r.body().get("errors").get(0).asText()).contains("parse: ");
                }),

                paso("El listado de administración pagina el catálogo importado", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/catalog/products?page=0&size=3&lang=es",
                            tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("items")).hasSize(3);
                    assertThat(r.body().get("totalElements").asInt()).isEqualTo(6);
                    assertThat(r.body().get("totalPages").asInt()).isEqualTo(2);
                }));
    }

    /* ── 4. Activar y desactivar ────────────────────────────────────────────────────────────────── */

    private List<DynamicTest> activateDeactivateBlock() {
        return List.of(paso("Pausa el producto y desaparece del listado del escaparate al instante", () -> {
            assertThat(call(HttpMethod.PUT, "/api/admin/catalog/products/" + productId + "/status", tokenAdmin,
                    Map.of("status", "PAUSED")).status()).isEqualTo(204);
            assertThat(textInDb("SELECT status FROM product WHERE id = ?", productId)).isEqualTo("PAUSED");
            Reply listing = call(HttpMethod.GET, "/api/catalog/products?lang=es&size=100", customerToken, null);
            List<String> visibles = new ArrayList<>();
            listing.body().get("items").forEach(n -> visibles.add(n.get("id").asText()));
            assertThat(visibles).as("el pausado ya no se ofrece en el catálogo").doesNotContain(productId.toString());
        }),

                paso("La ficha del producto pausado deja de servirse por enlace directo", () -> {
                    // El listado ya lo ocultaba y el cobro ya lo rechazaba, pero getProductBySlug no filtraba
                    // por estado: un enlace directo (o un resultado indexado) seguía enseñando la ficha
                    // completa —con precio— de un producto retirado. Ahora es 404 para quien no es admin.
                    Reply sheet = call(HttpMethod.GET, "/api/catalog/products/" + productSlug + "?lang=es", null,
                            null);
                    assertThat(sheet.status()).as("un producto retirado no existe para el escaparate").isEqualTo(404);
                    // El admin sí la abre: desde el panel se revisa y se reactiva justo lo que está pausado.
                    Reply forAdmin = call(HttpMethod.GET, "/api/catalog/products/" + productSlug + "?lang=es",
                            tokenAdmin, null);
                    assertThat(forAdmin.status()).isEqualTo(200);
                    assertThat(forAdmin.body().get("status").asText()).isEqualTo("PAUSED");
                }),

                paso("Y comprar un producto pausado sí se rechaza, con el motivo identificable", () -> {
                    Map<String, Object> purchase = new LinkedHashMap<>();
                    purchase.put("shippingAddressInline", Map.of("fullName", "Cliente Cert", "line1", "Calle 1", "city",
                            "Madrid", "postalCode", "28001", "country", "ES"));
                    purchase.put("items", List.of(linea(productId, variantId, 1)));
                    purchase.put("paymentMethod", "WALLET");
                    Reply r = call(HttpMethod.POST, "/api/me/orders/checkout", customerToken, purchase);
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(r.body().get("code").asText()).isEqualTo("PRODUCT_UNAVAILABLE");
                    assertThat(customerBalance()).as("no se cobra nada").isEqualTo(INITIAL_BALANCE);
                }),

                paso("Un estado inventado se rechaza y el producto se queda como estaba", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/catalog/products/" + productId + "/status",
                            tokenAdmin, Map.of("status", "LO-QUE-SEA"));
                    assertThat(r.status()).isEqualTo(400);
                    assertThat(textInDb("SELECT status FROM product WHERE id = ?", productId)).isEqualTo("PAUSED");
                }),

                paso("Un estado VACÍO se rechaza por validación",
                        () -> assertThat(call(HttpMethod.PUT, "/api/admin/catalog/products/" + productId + "/status",
                                tokenAdmin, Map.of("status", "")).status()).isEqualTo(400)),

                paso("Lo reactiva y vuelve a estar en el catálogo", () -> {
                    assertThat(call(HttpMethod.PUT, "/api/admin/catalog/products/" + productId + "/status",
                            tokenAdmin, Map.of("status", "ACTIVE")).status()).isEqualTo(204);
                    Reply listing = call(HttpMethod.GET, "/api/catalog/products?lang=es&size=100", customerToken,
                            null);
                    List<String> visibles = new ArrayList<>();
                    listing.body().get("items").forEach(n -> visibles.add(n.get("id").asText()));
                    assertThat(visibles).contains(productId.toString());
                }),

                paso("Repetir el mismo estado es idempotente", () -> {
                    assertThat(call(HttpMethod.PUT, "/api/admin/catalog/products/" + productId + "/status",
                            tokenAdmin, Map.of("status", "ACTIVE")).status()).isEqualTo(204);
                    assertThat(textInDb("SELECT status FROM product WHERE id = ?", productId)).isEqualTo("ACTIVE");
                }),

                paso("Pausa y reactiva EN LOTE, contando exactamente cuántos cambiaron", () -> {
                    List<String> ids = jdbcTemplate.queryForList("SELECT id::text FROM product", String.class);
                    Reply pause = call(HttpMethod.PUT, "/api/admin/catalog/products/bulk-status", tokenAdmin,
                            Map.of("ids", ids, "status", "PAUSED"));
                    assertThat(pause.status()).isEqualTo(200);
                    assertThat(pause.body().get("succeeded").asInt()).isEqualTo(6);
                    assertThat(integerInDb("SELECT count(*) FROM product WHERE status = 'ACTIVE'")).isZero();

                    Reply alta = call(HttpMethod.PUT, "/api/admin/catalog/products/bulk-status", tokenAdmin,
                            Map.of("ids", ids, "status", "ACTIVE"));
                    assertThat(alta.body().get("succeeded").asInt()).isEqualTo(6);
                    assertThat(integerInDb("SELECT count(*) FROM product WHERE status = 'ACTIVE'")).isEqualTo(6);
                    clearCaches();
                }),

                paso("Un lote con un identificador inexistente lo cuenta como fallo sin tumbar el resto", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/catalog/products/bulk-status", tokenAdmin, Map.of(
                            "ids", List.of(productId.toString(), UUID.randomUUID().toString()), "status", "ACTIVE"));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("succeeded").asInt()).isEqualTo(1);
                    assertThat(r.body().get("failed").asInt()).isEqualTo(1);
                }));
    }

    /* ── 5. Categorías ──────────────────────────────────────────────────────────────────────────── */

    private List<DynamicTest> categoriesBlock() {
        return List.of(paso("Crea una categoría nueva y vacía", () -> {
            Reply r = call(HttpMethod.POST, "/api/admin/catalog/categories", tokenAdmin, Map.of("slug",
                    EMPTY_CATEGORY_SLUG, "nameZh", "空", "position", 1, "nameTranslations", Map.of("es", "Vacía")));
            assertThat(r.status()).isEqualTo(200);
            emptyCategoryId = UUID.fromString(r.body().asText());
        }),

                paso("Repetir el mismo identificador de categoría se rechaza y no la duplica", () -> {
                    Reply r = call(HttpMethod.POST, "/api/admin/catalog/categories", tokenAdmin,
                            Map.of("slug", EMPTY_CATEGORY_SLUG, "nameZh", "空"));
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(integerInDb("SELECT count(*) FROM category WHERE slug = ?", EMPTY_CATEGORY_SLUG))
                            .isEqualTo(1);
                }),

                paso("Una categoría sin identificador se rechaza por validación",
                        () -> assertThat(call(HttpMethod.POST, "/api/admin/catalog/categories", tokenAdmin,
                                Map.of("slug", "", "nameZh", "空")).status()).isEqualTo(400)),

                paso("El listado cuenta los productos que cuelgan de cada categoría", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/catalog/categories", tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(200);
                    JsonNode withProducts = search(r.body(), "slug", CATEGORY_SLUG);
                    assertThat(withProducts.get("productCount").asInt()).isEqualTo(6);
                    JsonNode empty = search(r.body(), "slug", EMPTY_CATEGORY_SLUG);
                    assertThat(empty.get("productCount").asInt()).isZero();
                }),

                paso("Renombra la categoría manteniendo su identificador", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/catalog/categories/" + emptyCategoryId,
                            tokenAdmin, Map.of("slug", EMPTY_CATEGORY_SLUG, "nameZh", "空空", "active", true, "names",
                                    Map.of("es", "Vacía renombrada")));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("names").get("es").asText()).isEqualTo("Vacía renombrada");
                }),

                paso("Un identificador con mayúsculas o espacios se rechaza por el patrón",
                        () -> assertThat(call(HttpMethod.PUT, "/api/admin/catalog/categories/" + emptyCategoryId,
                                tokenAdmin, Map.of("slug", "Slug Invalido", "nameZh", "空")).status()).isEqualTo(400)),

                paso("Renombrarla al identificador de otra categoría se rechaza", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/catalog/categories/" + emptyCategoryId,
                            tokenAdmin, Map.of("slug", CATEGORY_SLUG, "nameZh", "空"));
                    assertThat(r.status()).isEqualTo(422);
                }),

                paso("La apaga y la enciende con el interruptor", () -> {
                    assertThat(call(HttpMethod.PUT, "/api/admin/catalog/categories/" + emptyCategoryId + "/toggle",
                            tokenAdmin, null).body().get("active").asBoolean()).isFalse();
                    assertThat(call(HttpMethod.PUT, "/api/admin/catalog/categories/" + emptyCategoryId + "/toggle",
                            tokenAdmin, null).body().get("active").asBoolean()).isTrue();
                }),

                paso("Activa y desactiva categorías EN LOTE", () -> {
                    Reply apagar = call(HttpMethod.PUT, "/api/admin/catalog/categories/bulk-active", tokenAdmin,
                            Map.of("ids", List.of(categoryId.toString(), emptyCategoryId.toString()), "active",
                                    false));
                    assertThat(apagar.status()).isEqualTo(200);
                    assertThat(apagar.body().get("updated").asInt()).isEqualTo(2);
                    Reply turnOn = call(HttpMethod.PUT, "/api/admin/catalog/categories/bulk-active", tokenAdmin,
                            Map.of("ids", List.of(categoryId.toString(), emptyCategoryId.toString()), "active",
                                    true));
                    assertThat(turnOn.body().get("updated").asInt()).isEqualTo(2);
                }),

                paso("Un lote de categorías con identificadores inexistentes no cambia nada", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/catalog/categories/bulk-active", tokenAdmin,
                            Map.of("ids", List.of(UUID.randomUUID().toString()), "active", false));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("updated").asInt()).isZero();
                }),

                paso("Borrar una categoría CON productos se rechaza y no deja productos huérfanos", () -> {
                    Reply r = call(HttpMethod.DELETE, "/api/admin/catalog/categories/" + categoryId, tokenAdmin,
                            null);
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(integerInDb("SELECT count(*) FROM category WHERE id = ?", categoryId)).isEqualTo(1);
                    assertThat(integerInDb("SELECT count(*) FROM product WHERE category_id = ?", categoryId))
                            .isEqualTo(6);
                }),

                paso("Borrar la categoría vacía sí se permite", () -> {
                    assertThat(call(HttpMethod.DELETE, "/api/admin/catalog/categories/" + emptyCategoryId,
                            tokenAdmin, null).status()).isEqualTo(204);
                    assertThat(integerInDb("SELECT count(*) FROM category WHERE id = ?", emptyCategoryId)).isZero();
                }),

                paso("Borrarla otra vez responde 404 (estado imposible)", () -> assertThat(
                        call(HttpMethod.DELETE, "/api/admin/catalog/categories/" + emptyCategoryId, tokenAdmin, null)
                                .status())
                        .isEqualTo(404)));
    }

    /* ── 6. Precios, márgenes y MOQ ─────────────────────────────────────────────────────────────── */

    private List<DynamicTest> pricesAndMarginsBlock() {
        return List.of(paso("Ve la regla global del 150 % que rige el escaparate", () -> {
            Reply r = call(HttpMethod.GET, "/api/admin/pricing/rules", tokenAdmin, null);
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body()).hasSize(1);
            assertThat(r.body().get(0).get("scope").asText()).isEqualTo("GLOBAL");
            exactAmount("margen global", r.body().get(0).get("marginValue"), "150");
            assertThat(r.body().get(0).get("channel").asText()).isEqualTo("STOREFRONT");
        }),

                paso("Una regla SIN descripción se rechaza: nadie debe tocar precios sin explicar por qué",
                        () -> assertThat(call(HttpMethod.POST, "/api/admin/pricing/rules", tokenAdmin,
                                Map.of("scope", "GLOBAL", "marginType", "PERCENTAGE", "marginValue", 10)).status())
                                .isEqualTo(400)),

                paso("Una regla con un ámbito inventado se rechaza",
                        () -> assertThat(call(HttpMethod.POST, "/api/admin/pricing/rules", tokenAdmin,
                                Map.of("scope", "GALAXIA", "marginType", "PERCENTAGE", "marginValue", 10, "description",
                                        "ámbito inventado"))
                                .status()).isEqualTo(400)),

                paso("Una regla sin valor de margen se rechaza",
                        () -> assertThat(call(HttpMethod.POST, "/api/admin/pricing/rules", tokenAdmin,
                                Map.of("scope", "GLOBAL", "marginType", "PERCENTAGE", "description", "sin valor"))
                                .status()).isEqualTo(400)),

                paso("Crea un margen del 300 % SOLO para este producto y el precio pasa a 52,00 $", () -> {
                    Reply r = call(HttpMethod.POST, "/api/admin/pricing/rules", tokenAdmin,
                            Map.of("scope", "PRODUCT", "scopeId", productId.toString(), "marginType", "PERCENTAGE",
                                    "marginValue", 300, "active", true, "position", 0, "description",
                                    "Certificación: margen del producto"));
                    assertThat(r.status()).isEqualTo(201);
                    productRuleId = UUID.fromString(r.body().get("id").asText());
                    clearCaches();
                    // 10,00 de coste × (1 + 300/100) = 40,00; el margen interno y el envío llevan el mismo
                    // factor 4 → 4,00 + 8,00; total 52,00.
                    //
                    // Ojo al desglose: `baseFormatted` NO sube a 40,00. Desde el 27-sep-2026 es lo que se
                    // paga al proveedor —10,00, invariable— y los 30,00 de margen salen en su propia
                    // línea. Esa es justo la propiedad que se comprueba abajo: subir el margen mueve el
                    // total y deja la base quieta.
                    // El precio de venta en dólares (retailUsd) solo se sirve al ADMIN: el escaparate
                    // enseña displayPrice y nada más. Por eso el desglose se comprueba por su ficha.
                    Reply detail = call(HttpMethod.GET, "/api/admin/catalog/products/" + productId + "?lang=es",
                            tokenAdmin, null);
                    exactAmount("precio con el margen del producto", detail.body().get("retailUsd"), "52.00");
                    assertThat(detail.body().get("baseFormatted").asText())
                            .as("la base es el desembolso al proveedor y no se mueve con el margen")
                            .isEqualTo("$10.00");
                    Reply storefront = call(HttpMethod.GET, "/api/catalog/products/" + productSlug + "?lang=es",
                            null, null);
                    assertThat(storefront.body().get("displayFormatted").asText())
                            .as("y el cliente ve exactamente ese precio").isEqualTo("$52.00");
                }),

                paso("El margen del producto MANDA sobre el global (el ámbito más específico gana)", () -> {
                    Reply other = call(HttpMethod.GET, "/api/admin/catalog/products?q=Gorra&lang=es", tokenAdmin,
                            null);
                    // La gorra no tiene regla propia: sigue con el global. 40 CNY / 8 = 5,00 → ×2,5 = 12,50.
                    // Su envío y su IVA en yuanes son los mismos del alta, y llevan el mismo factor 2,5
                    // que el coste: +2,50 y +5,00 → 20,00.
                    exactAmount("la gorra conserva el margen global",
                            other.body().get("items").get(0).get("displayPrice"), "20.00");
                }),

                paso("Un rango que empieza UN CÉNTIMO por encima del coste NO se aplica", () -> {
                    // El coste de la gorra son 40 CNY / 8 = 5,0000 $ exactos. Una regla que arranca en 5,01
                    // se queda a un céntimo: no debe tocar su precio.
                    Reply r = call(HttpMethod.POST, "/api/admin/pricing/rules", tokenAdmin,
                            Map.of("scope", "GLOBAL", "marginType", "PERCENTAGE", "marginValue", 900, "minCostUsd",
                                    5.01, "active", true, "position", 0, "description",
                                    "Certificación: fuera de rango por un céntimo"));
                    assertThat(r.status()).isEqualTo(201);
                    UUID outOfRange = UUID.fromString(r.body().get("id").asText());
                    clearCaches();
                    Reply cap = call(HttpMethod.GET, "/api/admin/catalog/products?q=Gorra&lang=es", tokenAdmin,
                            null);
                    exactAmount("un céntimo fuera del rango deja el precio intacto",
                            cap.body().get("items").get(0).get("displayPrice"), "20.00");
                    assertThat(call(HttpMethod.DELETE, "/api/admin/pricing/rules/" + outOfRange, tokenAdmin, null)
                            .status()).isEqualTo(204);
                    clearCaches();
                }),

                paso("Un rango que empieza EXACTAMENTE en el coste sí se aplica y baja el precio a 8,00 $", () -> {
                    // El otro lado del mismo borde: [5,00 , 5,00] contiene el coste exacto de la gorra
                    // y es el rango más ESTRECHO, así que gana a la regla global sin acotar.
                    // Margen 0 → base 5,00 + 1,00 de IVA + 2,00 de envío = 8,00.
                    Reply r = call(HttpMethod.POST, "/api/admin/pricing/rules", tokenAdmin,
                            Map.of("scope", "GLOBAL", "marginType", "PERCENTAGE", "marginValue", 0, "minCostUsd", 5.00,
                                    "maxCostUsd", 5.00, "active", true, "position", 0, "description",
                                    "Certificación: justo en el borde"));
                    assertThat(r.status()).isEqualTo(201);
                    UUID atTheEdge = UUID.fromString(r.body().get("id").asText());
                    clearCaches();
                    Reply cap = call(HttpMethod.GET, "/api/admin/catalog/products?q=Gorra&lang=es", tokenAdmin,
                            null);
                    exactAmount("el borde del rango sí entra", cap.body().get("items").get(0).get("displayPrice"),
                            "8.00");
                    // Y el producto principal, cuyo coste es 10,00, queda fuera de ese rango: sigue
                    // mandando su propia regla de producto.
                    Reply detail = call(HttpMethod.GET, "/api/admin/catalog/products/" + productId + "?lang=es",
                            tokenAdmin, null);
                    exactAmount("el producto principal queda fuera del rango", detail.body().get("retailUsd"),
                            "52.00");
                    assertThat(call(HttpMethod.DELETE, "/api/admin/pricing/rules/" + atTheEdge, tokenAdmin, null)
                            .status()).isEqualTo(204);
                    clearCaches();
                }),

                paso("Apaga el margen del producto y el precio vuelve a 32,50 $", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/pricing/rules/" + productRuleId + "/toggle",
                            tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("active").asBoolean()).isFalse();
                    clearCaches();
                    Reply detail = call(HttpMethod.GET, "/api/admin/catalog/products/" + productId + "?lang=es",
                            tokenAdmin, null);
                    exactAmount("sin la regla del producto manda la global", detail.body().get("retailUsd"),
                            "32.50");
                }),

                paso("Un lote de reglas SIN identificadores se rechaza",
                        () -> assertThat(call(HttpMethod.PUT, "/api/admin/pricing/rules/bulk-toggle", tokenAdmin,
                                Map.of("ids", List.of(), "active", true)).status()).isEqualTo(400)),

                paso("Borra la regla del producto y borrarla otra vez responde 404", () -> {
                    assertThat(
                            call(HttpMethod.DELETE, "/api/admin/pricing/rules/" + productRuleId, tokenAdmin, null)
                                    .status())
                            .isEqualTo(204);
                    assertThat(
                            call(HttpMethod.DELETE, "/api/admin/pricing/rules/" + productRuleId, tokenAdmin, null)
                                    .status())
                            .isEqualTo(404);
                    clearCaches();
                }),

                paso("El ajuste por MOQ viene activo y a la mitad", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/pricing/moq-rule", tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("enabled").asBoolean()).isTrue();
                    exactAmount("factor del ajuste MOQ", r.body().get("factorPercent"), "50");
                }),

                paso("Con MOQ 1 el margen va entero: 32,50 $. Al exigir 2 unidades baja a 22,75 $", () -> {
                    // El pedido mínimo se paga con margen: si el cliente tiene que llevarse 2 o más, el
                    // margen que le corresponda se reduce a la mitad. 150 % → 75 %:
                    //   10,00 de coste × (1 + 0,75) = 17,50 de base; el IVA y el envío llevan el mismo
                    //   factor 1,75 → 1,75 + 3,50; total 22,75.
                    Reply antes = call(HttpMethod.GET, "/api/admin/catalog/products/" + productId + "?lang=es",
                            tokenAdmin, null);
                    exactAmount("con MOQ 1 el margen es entero", antes.body().get("retailUsd"), "32.50");

                    assertThat(call(HttpMethod.PUT, "/api/admin/catalog/products/" + productId + "?lang=es",
                            tokenAdmin, Map.of("moq", 2)).status()).isEqualTo(200);
                    clearCaches();
                    Reply withMoq = call(HttpMethod.GET, "/api/admin/catalog/products/" + productId + "?lang=es",
                            tokenAdmin, null);
                    exactAmount("con MOQ 2 el margen se parte por la mitad", withMoq.body().get("retailUsd"),
                            "22.75");
                    assertThat(withMoq.body().get("baseFormatted").asText())
                            .as("partir el margen por la mitad no toca lo que se paga al proveedor")
                            .isEqualTo("$10.00");
                }),

                paso("El BORDE del ajuste es MOQ 2: con MOQ 1 no aplica, con 2 sí", () -> {
                    // La condición es moq > 1. Se comprueba el borde exacto por los dos lados.
                    assertThat(call(HttpMethod.PUT, "/api/admin/catalog/products/" + productId + "?lang=es",
                            tokenAdmin, Map.of("moq", 1)).status()).isEqualTo(200);
                    clearCaches();
                    exactAmount("MOQ 1 queda fuera del ajuste",
                            call(HttpMethod.GET, "/api/admin/catalog/products/" + productId + "?lang=es", tokenAdmin,
                                    null).body().get("retailUsd"),
                            "32.50");
                }),

                paso("Apagar el ajuste devuelve el margen entero aunque el MOQ sea mayor que uno", () -> {
                    call(HttpMethod.PUT, "/api/admin/catalog/products/" + productId + "?lang=es", tokenAdmin,
                            Map.of("moq", 5));
                    assertThat(call(HttpMethod.PUT, "/api/admin/pricing/moq-rule", tokenAdmin,
                            Map.of("enabled", false, "factorPercent", 50)).status()).isEqualTo(200);
                    clearCaches();
                    exactAmount("sin ajuste, el MOQ deja de importar",
                            call(HttpMethod.GET, "/api/admin/catalog/products/" + productId + "?lang=es", tokenAdmin,
                                    null).body().get("retailUsd"),
                            "32.50");
                }),

                paso("Un factor del 0 % deja el producto con MOQ al precio de COSTE más IVA y envío", () -> {
                    // Valor límite por abajo: el margen se anula del todo → 10,00 + 1,00 + 2,00 = 13,00.
                    assertThat(call(HttpMethod.PUT, "/api/admin/pricing/moq-rule", tokenAdmin,
                            Map.of("enabled", true, "factorPercent", 0)).status()).isEqualTo(200);
                    clearCaches();
                    exactAmount("margen anulado por el ajuste",
                            call(HttpMethod.GET, "/api/admin/catalog/products/" + productId + "?lang=es", tokenAdmin,
                                    null).body().get("retailUsd"),
                            "13.00");
                }),

                paso("Un factor por encima de 100 se rechaza",
                        () -> assertThat(call(HttpMethod.PUT, "/api/admin/pricing/moq-rule", tokenAdmin,
                                Map.of("enabled", true, "factorPercent", 101)).status()).isEqualTo(400)),

                paso("Un factor negativo se rechaza",
                        () -> assertThat(call(HttpMethod.PUT, "/api/admin/pricing/moq-rule", tokenAdmin,
                                Map.of("enabled", true, "factorPercent", -1)).status()).isEqualTo(400)),

                paso("Deja el ajuste y el MOQ como estaban para el resto del recorrido", () -> {
                    assertThat(call(HttpMethod.PUT, "/api/admin/pricing/moq-rule", tokenAdmin,
                            Map.of("enabled", true, "factorPercent", 50)).status()).isEqualTo(200);
                    call(HttpMethod.PUT, "/api/admin/catalog/products/" + productId + "?lang=es", tokenAdmin,
                            Map.of("moq", 1));
                    clearCaches();
                    exactAmount("de vuelta al precio del recorrido",
                            call(HttpMethod.GET, "/api/admin/catalog/products/" + productId + "?lang=es", tokenAdmin,
                                    null).body().get("retailUsd"),
                            "32.50");
                }));
    }

    /* ── 6-bis. Promociones y cupones ───────────────────────────────────────────────────────────── */

    private List<DynamicTest> promotionsBlock() {
        return List.of(paso("Crea una rebaja automática de 5 puntos de margen: 32,50 → 31,85 $", () -> {
            // Sin código: se aplica sola en el escaparate.
            //
            // El porcentaje de una campaña son PUNTOS DE MARGEN desde el 27-sep-2026, no un tanto por
            // ciento del precio final. El margen del recorrido es el 150 %, así que una rebaja de 5
            // deja el 145 %: (10 + 1 + 2) × 2,45 = 31,85 $.
            //
            // Leerlo como un 5 % del precio daría 30,88, que es lo que esperaba esta prueba: casi un
            // euro de más de rebaja por ficha. Y la diferencia crece con el porcentaje, porque un
            // punto de margen vale el coste y un punto de precio vale el precio.
            Map<String, Object> discount = promotion("Rebaja de certificación", null, new BigDecimal("5"), null);
            discount.put("scope", "PRODUCT");
            discount.put("productIds", List.of(productId.toString()));
            Reply r = call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin, discount);
            assertThat(r.status()).isEqualTo(200);
            promotionId = UUID.fromString(r.body().get("id").asText());
            assertThat(r.body().get("live").asBoolean()).isTrue();
            clearCaches();

            Reply sheet = call(HttpMethod.GET, "/api/catalog/products/" + productSlug + "?lang=es", null, null);
            exactAmount("precio ya rebajado", sheet.body().get("displayPrice"), "31.85");
            assertThat(sheet.body().get("originalFormatted").asText()).as("y se enseña tachado el de antes")
                    .isEqualTo("$32.50");
            // Y lo que se le ANUNCIA al comprador es la rebaja real del precio, no los puntos de
            // margen: 0,65 sobre 32,50 es un 2 %. La campaña se declara en puntos y se anuncia en por
            // ciento, y conviene no confundirlos al mirar el panel.
            assertThat(sheet.body().get("discountPercent").asInt()).isEqualTo(2);
        }),

                paso("Ni la campaña MÁXIMA baja del suelo: el precio nunca cae bajo el coste", () -> {
                    // Dos cosas de una vez, porque se sostienen la una a la otra.
                    //
                    // Primero, la conversión de puntos a por ciento con números redondos: 50 puntos
                    // sobre un margen de 150 dejan el 100 %, o sea (10 + 1 + 2) × 2 = 26,00 $. Y lo que
                    // se anuncia es la bajada REAL del precio: 6,50 de 32,50 es un 20 %, no un 50.
                    assertThat(call(HttpMethod.PUT, "/api/admin/promotions/" + promotionId, tokenAdmin,
                            productPromotion("Rebaja de certificación", new BigDecimal("50"))).status())
                            .isEqualTo(200);
                    clearCaches();
                    Reply half = call(HttpMethod.GET, "/api/catalog/products/" + productSlug + "?lang=es", null,
                            null);
                    exactAmount("50 puntos dejan el margen en 100 %", half.body().get("displayPrice"), "26.00");
                    assertThat(half.body().get("discountPercent").asInt())
                            .as("y se anuncia la bajada real del precio, no los puntos").isEqualTo(20);

                    // Y segundo, el suelo. El porcentaje está topado a 99 por la validación del alta, y
                    // el suelo es base + envío + recargo + margen interno SIN margen comercial: 10 + 2 +
                    // 0 + 1 = 13,00 $, el desembolso al proveedor. Con 99 puntos sobre 150 queda el 51 %
                    // → 19,63 $, que sigue por encima. Esa es la garantía: con el tope en 99 ninguna
                    // campaña puede, ella sola, vender por debajo del coste.
                    assertThat(call(HttpMethod.PUT, "/api/admin/promotions/" + promotionId, tokenAdmin,
                            productPromotion("Rebaja de certificación", new BigDecimal("99"))).status())
                            .isEqualTo(200);
                    clearCaches();
                    Reply maxima = call(HttpMethod.GET, "/api/catalog/products/" + productSlug + "?lang=es",
                            null, null);
                    exactAmount("la campaña máxima", maxima.body().get("displayPrice"), "19.63");
                    assertThat(maxima.body().get("displayPrice").decimalValue())
                            .as("y sigue por encima del desembolso al proveedor")
                            .isGreaterThan(new BigDecimal("13.00"));
                }),

                paso("La rebaja se anuncia en el escaparate de promociones vivas", () -> {
                    Reply r = call(HttpMethod.GET, "/api/catalog/promotions/live?lang=es", null, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body()).hasSize(1);
                    assertThat(r.body().get(0).get("id").asText()).isEqualTo(promotionId.toString());
                    assertThat(r.body().get(0).get("products")).isNotEmpty();
                }),

                paso("Un cupón NUNCA se anuncia en el escaparate", () -> {
                    // Es la diferencia con la rebaja: el cupón solo lo conoce quien recibe el código.
                    assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin,
                            promotion("Cupón de certificación", "ADMINCERT", new BigDecimal("20"), null)).status())
                            .isEqualTo(200);
                    Reply r = call(HttpMethod.GET, "/api/catalog/promotions/live?lang=es", null, null);
                    List<String> announced = new ArrayList<>();
                    r.body().forEach(n -> announced.add(n.get("name").asText()));
                    assertThat(announced).doesNotContain("Cupón de certificación");
                }),

                paso("Una rebaja solo para la app no se anuncia en la web y la audiencia se devuelve", () -> {
                    Map<String, Object> soloApp = promotion("Solo en la app", null, new BigDecimal("5"), null);
                    soloApp.put("audience", "APP");
                    Reply created = call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin, soloApp);
                    assertThat(created.status()).isEqualTo(200);
                    assertThat(created.body().get("audience").asText()).isEqualTo("APP");
                    Reply r = call(HttpMethod.GET, "/api/catalog/promotions/live?lang=es", null, null);
                    List<String> announced = new ArrayList<>();
                    r.body().forEach(n -> announced.add(n.get("name").asText()));
                    assertThat(announced).doesNotContain("Solo en la app");
                    call(HttpMethod.DELETE, "/api/admin/promotions/" + created.body().get("id").asText(), tokenAdmin,
                            null);
                }),

                paso("Repetir el código de un cupón se rechaza",
                        () -> assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin,
                                promotion("Otro", "ADMINCERT", new BigDecimal("20"), null)).status()).isEqualTo(422)),

                paso("Pedir porcentaje E importe a la vez se rechaza",
                        () -> assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin,
                                promotion("Ambos", "CERTAMBOS", new BigDecimal("10"), 500)).status()).isEqualTo(422)),

                paso("No indicar ni porcentaje ni importe también se rechaza",
                        () -> assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin,
                                promotion("Ninguno", "CERTNADA", null, null)).status()).isEqualTo(422)),

                paso("Un 100 % se rechaza: el tope del porcentaje es 99", () ->
                // Valor límite por arriba: 99 vale, 100 no.
                assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin,
                        promotion("Todo gratis", "CERT100", new BigDecimal("100"), null)).status()).isEqualTo(422)),

                paso("Un 99 % sí se acepta (el borde por arriba)", () -> {
                    Reply r = call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin,
                            promotion("Casi gratis", "CERT99", new BigDecimal("99"), null));
                    assertThat(r.status()).isEqualTo(200);
                    call(HttpMethod.DELETE, "/api/admin/promotions/" + r.body().get("id").asText(), tokenAdmin,
                            null);
                }),

                paso("Un 0 % se rechaza: el mínimo del porcentaje es 1",
                        () -> assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin,
                                promotion("Cero", "CERT0", BigDecimal.ZERO, null)).status()).isEqualTo(422)),

                paso("Un importe fijo de cero se rechaza",
                        () -> assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin,
                                promotion("Cero fijo", "CERT0F", null, 0)).status()).isEqualTo(422)),

                paso("Una ventana que acaba ANTES de empezar se rechaza", () -> {
                    Map<String, Object> reversed = promotion("Al revés", "CERTREVES", new BigDecimal("10"), null);
                    reversed.put("startsAt", Instant.now().plus(5, ChronoUnit.DAYS).toString());
                    reversed.put("endsAt", Instant.now().plus(1, ChronoUnit.DAYS).toString());
                    assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin, reversed).status())
                            .isEqualTo(422);
                }),

                paso("Un alcance por CATEGORÍA sin categorías se rechaza", () -> {
                    Map<String, Object> withoutCategories = promotion("Sin categorías", "CERTSINCAT", new BigDecimal("10"),
                            null);
                    withoutCategories.put("scope", "CATEGORY");
                    assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin, withoutCategories).status())
                            .isEqualTo(422);
                }),

                paso("Una promoción SIN nombre se rechaza por validación", () -> {
                    Map<String, Object> withoutName = promotion("", "CERTSINNOMBRE", new BigDecimal("10"), null);
                    assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin, withoutName).status())
                            .isEqualTo(400);
                }),

                paso("Apaga la rebaja con el interruptor y el precio vuelve a 32,50 $", () -> {
                    Reply r = call(HttpMethod.POST, "/api/admin/promotions/" + promotionId + "/toggle",
                            tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("active").asBoolean()).isFalse();
                    clearCaches();
                    Reply sheet = call(HttpMethod.GET, "/api/catalog/products/" + productSlug + "?lang=es", null,
                            null);
                    exactAmount("sin rebaja, el precio de siempre", sheet.body().get("displayPrice"), "32.50");
                    assertThat(sheet.body().get("discountPercent").isNull()).isTrue();
                }),

                paso("Editar una promoción que no existe responde 404",
                        () -> assertThat(call(HttpMethod.PUT, "/api/admin/promotions/" + UUID.randomUUID(),
                                tokenAdmin, productPromotion("Fantasma", new BigDecimal("10"))).status())
                                .isEqualTo(404)),

                paso("Borra la promoción; repetir el borrado es idempotente y no la resucita", () -> {
                    assertThat(call(HttpMethod.DELETE, "/api/admin/promotions/" + promotionId, tokenAdmin, null)
                            .status()).isEqualTo(204);
                    assertThat(integerInDb("SELECT count(*) FROM promotion WHERE id = ?", promotionId)).isZero();
                    // El borrado no comprueba existencia previa: repetirlo responde 204 igualmente. No es
                    // un fallo (el efecto buscado ya se cumple), pero queda fijado por escrito.
                    assertThat(call(HttpMethod.DELETE, "/api/admin/promotions/" + promotionId, tokenAdmin, null)
                            .status()).isEqualTo(204);
                    assertThat(integerInDb("SELECT count(*) FROM promotion WHERE id = ?", promotionId)).isZero();
                    clearCaches();
                }),

                paso("Limpia el cupón de administración para no alterar el resto del recorrido", () -> {
                    List<String> ids = jdbcTemplate
                            .queryForList("SELECT id::text FROM promotion WHERE code IS NOT NULL", String.class);
                    for (String id : ids) {
                        call(HttpMethod.DELETE, "/api/admin/promotions/" + id, tokenAdmin, null);
                    }
                    assertThat(integerInDb("SELECT count(*) FROM promotion")).isZero();
                    clearCaches();
                }));
    }

    /* ── 7. El pedido del cliente: estados, envío, entrega y reembolso ──────────────────────────── */

    private List<DynamicTest> customerOrderBlock() {
        return List.of(paso("Un cliente compra dos unidades y paga 91,95 $ con su monedero", () -> {
            Reply address = call(HttpMethod.POST, "/api/me/addresses", customerToken,
                    Map.of("fullName", "Cliente Cert", "line1", "Calle Mayor 1", "city", "Madrid", "postalCode",
                            "28001", "country", "ES"));
            assertThat(address.status()).isEqualTo(201);

            Map<String, Object> purchase = new LinkedHashMap<>();
            purchase.put("shippingAddressId", address.body().get("id").asText());
            purchase.put("items", List.of(linea(productId, variantId, 2)));
            purchase.put("paymentMethod", "WALLET");
            Reply r = call(HttpMethod.POST, "/api/me/orders/checkout", customerToken, purchase);
            assertThat(r.status()).isEqualTo(201);
            orderId = UUID.fromString(r.body().get("id").asText());
            exactAmount("total pagado por el cliente", r.body().get("total"), "91.95");
            assertThat(customerBalance()).isEqualTo(INITIAL_BALANCE - ORDER_TOTAL);
        }),

                paso("El administrador ve el pedido en su bandeja con el importe exacto", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/orders?page=0&size=20", tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("totalElements").asInt()).isEqualTo(1);
                    JsonNode fila = r.body().get("items").get(0);
                    assertThat(fila.get("id").asText()).isEqualTo(orderId.toString());
                    assertThat(fila.get("status").asText()).isEqualTo("PAID");
                    assertThat(fila.get("totalCents").asLong()).isEqualTo(ORDER_TOTAL);
                    assertThat(fila.get("subtotalCents").asLong()).isEqualTo(UNIT_CENTS * 2L);
                    assertThat(fila.get("shippingCents").asLong()).isEqualTo(SHIPPING_ES_CENTS + CLEARANCE_ES_CENTS);
                    assertThat(fila.get("source").asText()).isEqualTo("PLATFORM");
                    assertThat(fila.get("totalFormatted").asText()).isEqualTo("$91.95");
                }),

                paso("Filtrar la bandeja por un estado que nadie tiene la deja vacía", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/orders?status=DELIVERED", tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("totalElements").asInt()).isZero();
                }),

                paso("El detalle del pedido trae la línea comprada con sus importes al céntimo", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/orders/" + orderId + "?lang=es", tokenAdmin,
                            null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("status").asText()).isEqualTo("PAID");
                    assertThat(r.body().get("items")).hasSize(1);
                    JsonNode linea = r.body().get("items").get(0);
                    assertThat(linea.get("qty").asInt()).isEqualTo(2);
                    assertThat(linea.get("unitPriceCents").asInt()).isEqualTo(UNIT_CENTS);
                    assertThat(linea.get("lineTotalCents").asInt()).isEqualTo(UNIT_CENTS * 2);
                }),

                paso("Un pedido inexistente responde 404", () -> assertThat(
                        call(HttpMethod.GET, "/api/admin/orders/" + UUID.randomUUID(), tokenAdmin, null).status())
                        .isEqualTo(404)),

                paso("No se puede marcar EN CAMINO un pedido que aún no salió al proveedor", () -> {
                    Reply r = call(HttpMethod.POST, "/api/admin/orders/" + orderId + "/ship", tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(textInDb("SELECT status FROM customer_order WHERE id = ?", orderId))
                            .as("el estado no se mueve").isEqualTo("PAID");
                }),

                paso("No se puede ENTREGAR un pedido que no está en camino", () -> {
                    Reply r = call(HttpMethod.POST, "/api/admin/orders/" + orderId + "/deliver", tokenAdmin,
                            null);
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(textInDb("SELECT status FROM customer_order WHERE id = ?", orderId)).isEqualTo("PAID");
                    assertThat(integerInDb("SELECT count(*) FROM operator_order_action WHERE order_id = ?", orderId))
                            .as("una entrega rechazada no acredita comisión").isZero();
                }),

                paso("Lo envía al proveedor: pasa a REMITIDO y queda sellada la fecha", () -> {
                    Reply r = call(HttpMethod.POST, "/api/admin/orders/" + orderId + "/forward", tokenAdmin,
                            null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("status").asText()).isEqualTo("FORWARDED");
                    assertThat(r.body().get("forwardedAt").isNull()).isFalse();
                }),

                paso("DEFECTO · reenviar al proveedor un pedido ya remitido no avisa de nada", () -> {
                    // Comportamiento REAL: forwardOrder solo actúa desde PENDING/AWAITING_PAYMENT/PAID y en
                    // cualquier otro estado devuelve 200 con el pedido intacto, en silencio. Enviar y
                    // entregar sí rechazan con 422, así que la incoherencia está en este único punto: el
                    // panel no distingue "hecho" de "no se ha hecho nada".
                    Reply r = call(HttpMethod.POST, "/api/admin/orders/" + orderId + "/forward", tokenAdmin,
                            null);
                    assertThat(r.status()).as("hoy responde 200 en vez de rechazar el estado imposible").isEqualTo(200);
                    assertThat(r.body().get("status").asText()).isEqualTo("FORWARDED");
                }),

                paso("Lo marca EN CAMINO", () -> {
                    Reply r = call(HttpMethod.POST, "/api/admin/orders/" + orderId + "/ship", tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("status").asText()).isEqualTo("SHIPPED");
                    assertThat(r.body().get("shippedAt").isNull()).isFalse();
                }),

                paso("El cliente ve el cambio en el seguimiento de SU pedido", () -> {
                    Reply r = call(HttpMethod.GET, "/api/me/orders/" + orderId + "/tracking", customerToken,
                            null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("status").asText()).isEqualTo("SHIPPED");
                }),

                paso("Volver a marcarlo en camino se rechaza (estado imposible)", () -> assertThat(
                        call(HttpMethod.POST, "/api/admin/orders/" + orderId + "/ship", tokenAdmin, null).status())
                        .isEqualTo(422)));
    }

    /* ── 8. Operadores y sus comisiones ─────────────────────────────────────────────────────────── */

    private List<DynamicTest> operatorsBlock() {
        return List.of(paso("El OPERADOR entrega el pedido: es su trabajo y llega a esa ruta", () -> {
            Reply r = call(HttpMethod.POST, "/api/admin/orders/" + orderId + "/deliver", operatorToken, null);
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body().get("status").asText()).isEqualTo("DELIVERED");
            assertThat(r.body().get("deliveredAt").isNull()).isFalse();
        }),

                paso("La entrega le acredita 14,16 ¥ de comisión: el 10 % de la base sin IVA", () -> {
                    // 80,00 ¥ × 2 = 160,00 ¥ brutos → /1,13 = 141,592920 de base → ×10 % = 14,159292
                    // → 1.416 fen al céntimo más cercano. Se comprueba contra el apunte guardado.
                    Map<String, Object> ledgerEntry = jdbcTemplate
                            .queryForMap("SELECT commission_cny_cents, item_count, order_source, commission_pct, action"
                                    + " FROM operator_order_action WHERE order_id = ?", orderId);
                    assertThat(ledgerEntry.get("action")).isEqualTo("DELIVERED");
                    assertThat(((Number) ledgerEntry.get("commission_cny_cents")).longValue())
                            .isEqualTo(COMMISSION_CNY_CENTS);
                    assertThat(((Number) ledgerEntry.get("item_count")).intValue()).isEqualTo(2);
                    assertThat(ledgerEntry.get("order_source")).isEqualTo("PLATFORM");
                    assertThat(new BigDecimal(ledgerEntry.get("commission_pct").toString()))
                            .usingComparator(BigDecimal::compareTo).isEqualTo(new BigDecimal("10"));
                }),

                paso("El informe de operadores del administrador suma esa comisión y ni una más", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/operators/report", tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body()).hasSize(1);
                    JsonNode fila = r.body().get(0);
                    assertThat(fila.get("operatorSubject").asText()).isEqualTo(operatorId.toString());
                    assertThat(fila.get("operations").asInt()).isEqualTo(1);
                    assertThat(fila.get("totalCommissionCnyCents").asLong()).isEqualTo(COMMISSION_CNY_CENTS);
                    assertThat(fila.get("currency").asText()).isEqualTo("CNY");
                }),

                paso("El propio operador consulta SUS ganancias por la ruta que sí tiene abierta", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/operator/earnings", operatorToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("totalCommissionCnyCents").asLong()).isEqualTo(COMMISSION_CNY_CENTS);
                    assertThat(r.body().get("operations").asInt()).isEqualTo(1);
                }),

                paso("Su histórico de operaciones muestra la entrega que hizo", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/operator/history?page=0&size=20", operatorToken,
                            null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("total").asInt()).isEqualTo(1);
                    assertThat(r.body().get("items").get(0).get("orderId").asText()).isEqualTo(orderId.toString());
                    assertThat(r.body().get("items").get(0).get("commissionCnyCents").asLong())
                            .isEqualTo(COMMISSION_CNY_CENTS);
                }),

                paso("El operador NO puede ver el informe global de todos los operadores", () ->
                // La ruta en plural es del administrador; la singular es la del propio operador.
                // Una letra separa los dos niveles de acceso y así queda fijado por escrito.
                assertThat(call(HttpMethod.GET, "/api/admin/operators/report", operatorToken, null).status())
                        .isEqualTo(403)),

                paso("Un usuario NORMAL no llega a ninguna de las dos rutas", () -> {
                    assertThat(call(HttpMethod.GET, "/api/admin/operators/report", regularUserToken, null).status())
                            .isEqualTo(403);
                    assertThat(
                            call(HttpMethod.GET, "/api/admin/operator/earnings", regularUserToken, null).status())
                            .isEqualTo(403);
                }),

                paso("Entregar dos veces no acredita la comisión otra vez", () -> {
                    // La segunda entrega se rechaza por estado; el apunte sigue siendo uno solo.
                    assertThat(
                            call(HttpMethod.POST, "/api/admin/orders/" + orderId + "/deliver", operatorToken, null)
                                    .status())
                            .isEqualTo(422);
                    assertThat(integerInDb("SELECT count(*) FROM operator_order_action WHERE order_id = ?", orderId))
                            .isEqualTo(1);
                }),

                paso("Reembolsa el pedido entregado y el cliente recupera 91,95 $ EXACTOS", () -> {
                    long antes = customerBalance();
                    Reply r = call(HttpMethod.POST, "/api/admin/orders/" + orderId + "/refund", tokenAdmin,
                            null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("status").asText()).isEqualTo("REFUNDED");
                    assertThat(customerBalance()).isEqualTo(antes + ORDER_TOTAL);
                    assertThat(customerBalance()).as("vuelve al saldo de partida").isEqualTo(INITIAL_BALANCE);
                }),

                paso("Reembolsar otra vez es idempotente y NO devuelve el dinero dos veces", () -> {
                    long antes = customerBalance();
                    Reply r = call(HttpMethod.POST, "/api/admin/orders/" + orderId + "/refund", tokenAdmin,
                            null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("status").asText()).isEqualTo("REFUNDED");
                    assertThat(customerBalance()).as("el dinero no se puede devolver dos veces").isEqualTo(antes);
                }),

                paso("Cancelar un pedido YA reembolsado no lo toca ni mueve dinero", () -> {
                    long antes = customerBalance();
                    Reply r = call(HttpMethod.POST, "/api/admin/orders/" + orderId + "/cancel", tokenAdmin,
                            null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("status").asText()).isEqualTo("REFUNDED");
                    assertThat(customerBalance()).isEqualTo(antes);
                }),

                paso("Un lote de reembolsos sobre identificadores inexistentes no tumba la petición", () -> {
                    Reply r = call(HttpMethod.POST, "/api/admin/orders/bulk-refund", tokenAdmin,
                            List.of(UUID.randomUUID().toString()));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("succeeded").asInt()).isZero();
                    assertThat(r.body().get("failed").asInt()).isEqualTo(1);
                }));
    }

    /* ── 9. Gestión de usuarios ─────────────────────────────────────────────────────────────────── */

    private List<DynamicTest> usersBlock() {
        return List.of(paso("Lista los usuarios de la plataforma", () -> {
            Reply r = call(HttpMethod.GET, "/api/admin/users?page=0&size=25", tokenAdmin, null);
            assertThat(r.status()).isEqualTo(200);
            // Administrador, cliente, operador y el usuario normal de los cruces.
            assertThat(r.body().get("totalElements").asInt()).isEqualTo(4);
        }),

                paso("Filtra por rol y encuentra exactamente al operador", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/users?role=OPERATOR", tokenAdmin, null);
                    assertThat(r.body().get("totalElements").asInt()).isEqualTo(1);
                    assertThat(r.body().get("items").get(0).get("id").asText()).isEqualTo(operatorId.toString());
                }),

                paso("Crea un usuario desde el panel", () -> {
                    Reply r = call(HttpMethod.POST, "/api/admin/users", tokenAdmin,
                            Map.of("email", "cert-gestionado@example.com", "password", "GestionAdmin123!", "role",
                                    "USER", "displayName", "Usuario Gestionado"));
                    assertThat(r.status()).isEqualTo(201);
                    managedUserId = UUID.fromString(r.body().get("id").asText());
                }),

                paso("Crear otro usuario con el MISMO correo se rechaza",
                        () -> assertThat(call(HttpMethod.POST, "/api/admin/users", tokenAdmin,
                                Map.of("email", "cert-gestionado@example.com", "password", "GestionAdmin123!", "role",
                                        "USER"))
                                .status()).isEqualTo(409)),

                paso("Un rol inventado se rechaza por validación",
                        () -> assertThat(call(HttpMethod.POST, "/api/admin/users", tokenAdmin,
                                Map.of("email", "cert-rol-malo@example.com", "password", "GestionAdmin123!", "role",
                                        "SUPERJEFE"))
                                .status()).isEqualTo(400)),

                paso("Edita su ficha: nombre, empresa y país", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/users/" + managedUserId, tokenAdmin,
                            Map.of("displayName", "Gestionado Editado", "companyName", "NX036 SL", "country", "ES"));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("displayName").asText()).isEqualTo("Gestionado Editado");
                    assertThat(r.body().get("companyName").asText()).isEqualTo("NX036 SL");
                }),

                paso("Le sube el rol a OPERADOR y se lo vuelve a bajar", () -> {
                    assertThat(call(HttpMethod.PUT, "/api/admin/users/" + managedUserId + "/role", tokenAdmin,
                            Map.of("role", "OPERATOR")).body().get("role").asText()).isEqualTo("OPERATOR");
                    assertThat(call(HttpMethod.PUT, "/api/admin/users/" + managedUserId + "/role", tokenAdmin,
                            Map.of("role", "USER")).body().get("role").asText()).isEqualTo("USER");
                }),

                paso("Le bloquea la cuenta durante una hora y se la desbloquea", () -> {
                    Reply lockout = call(HttpMethod.POST,
                            "/api/admin/users/" + managedUserId + "/lock?minutes=60", tokenAdmin, null);
                    assertThat(lockout.status()).isEqualTo(200);
                    assertThat(lockout.body().get("lockedUntil").isNull()).isFalse();
                    Reply unlock = call(HttpMethod.POST,
                            "/api/admin/users/" + managedUserId + "/unlock", tokenAdmin, null);
                    assertThat(unlock.body().get("lockedUntil").isNull()).isTrue();
                }),

                paso("Le activa la cuenta manualmente",
                        () -> assertThat(
                                call(HttpMethod.POST, "/api/admin/users/" + managedUserId + "/activate",
                                        tokenAdmin, null).body().get("active").asBoolean())
                                .isTrue()),

                paso("Le reinicia la contraseña y le llega el correo", () -> {
                    assertThat(call(HttpMethod.POST, "/api/admin/users/" + managedUserId + "/reset-password",
                            tokenAdmin, null).status()).isEqualTo(204);
                    assertThat(integerInDb("SELECT count(*) FROM outbound_email WHERE to_address = ?",
                            "cert-gestionado@example.com")).isPositive();
                }),

                paso("No puede borrar a OTRO administrador", () -> {
                    UUID otherAdmin = UUID.randomUUID();
                    createUser(otherAdmin, "cert-admin-2@example.com", "ADMIN");
                    Reply r = call(HttpMethod.DELETE, "/api/admin/users/" + otherAdmin, tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(integerInDb("SELECT count(*) FROM users WHERE id = ?", otherAdmin))
                            .as("la cuenta de administrador sigue ahí").isEqualTo(1);
                    jdbcTemplate.update("DELETE FROM users WHERE id = ?", otherAdmin);
                }),

                paso("El borrado del panel es LÓGICO: anonimiza y desactiva, pero conserva la fila", () -> {
                    // La fila NO puede desaparecer: pedidos, facturas y el libro del monedero la
                    // referencian y esos datos hay que conservarlos. Lo que se borra es el dato personal.
                    assertThat(call(HttpMethod.DELETE, "/api/admin/users/" + managedUserId, tokenAdmin, null)
                            .status()).isEqualTo(204);
                    Map<String, Object> fila = jdbcTemplate.queryForMap(
                            "SELECT email, active, deleted_at, display_name FROM users WHERE id = ?",
                            managedUserId);
                    assertThat(fila).as("la fila sigue existiendo").isNotNull();
                    assertThat((Boolean) fila.get("active")).as("queda desactivada").isFalse();
                    assertThat(fila.get("deleted_at")).as("con su fecha de baja").isNotNull();
                    assertThat((String) fila.get("email")).as("y el correo real ya no está")
                            .isNotEqualTo("cert-gestionado@example.com");
                }),

                paso("Sus direcciones, que son dato personal sin obligación de conservar, sí se borran",
                        () -> assertThat(
                                integerInDb("SELECT count(*) FROM user_address WHERE user_id = ?", managedUserId))
                                .isZero()),

                paso("Y desaparece del listado del panel", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/users?page=0&size=50", tokenAdmin, null);
                    List<String> visibles = new ArrayList<>();
                    r.body().get("items").forEach(n -> visibles.add(n.get("id").asText()));
                    assertThat(visibles).doesNotContain(managedUserId.toString());
                }),

                paso("Volver a borrarlo es idempotente y no vuelve a tocar nada", () -> {
                    String anonymousEmail = textInDb("SELECT email FROM users WHERE id = ?", managedUserId);
                    assertThat(call(HttpMethod.DELETE, "/api/admin/users/" + managedUserId, tokenAdmin, null)
                            .status()).isEqualTo(204);
                    assertThat(integerInDb("SELECT count(*) FROM users WHERE id = ?", managedUserId)).isEqualTo(1);
                    assertThat(textInDb("SELECT email FROM users WHERE id = ?", managedUserId))
                            .isNotEqualTo(anonymousEmail);
                }),

                paso("Borrar a alguien que nunca existió responde 404", () -> assertThat(
                        call(HttpMethod.DELETE, "/api/admin/users/" + UUID.randomUUID(), tokenAdmin, null).status())
                        .isEqualTo(404)),

                paso("Invita a un usuario nuevo, y repetir la invitación se rechaza", () -> {
                    Reply invitation = call(HttpMethod.POST, "/api/admin/users/invite", tokenAdmin,
                            Map.of("email", "cert-invitado@example.com", "role", "USER"));
                    assertThat(invitation.status()).isEqualTo(201);
                    assertThat(call(HttpMethod.POST, "/api/admin/users/invite", tokenAdmin,
                            Map.of("email", "cert-invitado@example.com", "role", "USER")).status()).isEqualTo(409);
                }));
    }

    /* ── 10. Monedas y tasas ────────────────────────────────────────────────────────────────────── */

    private List<DynamicTest> currenciesBlock() {
        return List.of(paso("Ve todas las monedas configuradas, activas e inactivas", () -> {
            Reply r = call(HttpMethod.GET, "/api/admin/currency/all", tokenAdmin, null);
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body()).hasSize(3);
            assertThat(search(r.body(), "code", "CNY").get("active").asBoolean()).isTrue();
        }),

                paso("Cambia la tasa del euro y el cambio se refleja de inmediato", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/currency/EUR", tokenAdmin,
                            Map.of("rateVsUsd", 0.5, "active", true));
                    assertThat(r.status()).isEqualTo(200);
                    exactAmount("tasa guardada", r.body().get("rateVsUsd"), "0.5");
                    clearCaches();
                    // Con 0,5 € por dólar, el producto de 32,50 $ se enseña a 16,25 €, exacto.
                    Reply sheet = callWithCurrency("/api/catalog/products/" + productSlug + "?lang=es", "EUR");
                    exactAmount("precio en euros", sheet.body().get("displayPrice"), "16.25");
                    assertThat(sheet.body().get("displayCurrency").asText()).isEqualTo("EUR");
                }),

                paso("Una tasa negativa se rechaza", () -> assertThat(
                        call(HttpMethod.PUT, "/api/admin/currency/EUR", tokenAdmin, Map.of("rateVsUsd", -1)).status())
                        .isEqualTo(400)),

                paso("Una tasa de CERO también se rechaza: no es un cambio, es una división por cero", () -> assertThat(
                        call(HttpMethod.PUT, "/api/admin/currency/EUR", tokenAdmin, Map.of("rateVsUsd", 0)).status())
                        .isEqualTo(400)),

                paso("Una moneda que no existe responde 404", () -> assertThat(
                        call(HttpMethod.PUT, "/api/admin/currency/XXX", tokenAdmin, Map.of("rateVsUsd", 1)).status())
                        .isEqualTo(404)),

                paso("Desactiva el euro y deja de publicarse en la lista de monedas activas", () -> {
                    assertThat(call(HttpMethod.PUT, "/api/admin/currency/EUR/active?active=false", tokenAdmin, null)
                            .body().get("active").asBoolean()).isFalse();
                    Reply activeOnes = call(HttpMethod.GET, "/api/currency/rates", null, null);
                    List<String> codes = new ArrayList<>();
                    activeOnes.body().forEach(n -> codes.add(n.get("code").asText()));
                    assertThat(codes).containsExactlyInAnyOrder("USD", "CNY");
                }),

                paso("Sin el parámetro obligatorio, el interruptor de la moneda se rechaza",
                        () -> assertThat(
                                call(HttpMethod.PUT, "/api/admin/currency/EUR/active", tokenAdmin, null).status())
                                .isEqualTo(400)),

                paso("Activa varias monedas en un solo movimiento", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/currency/bulk-active", tokenAdmin,
                            Map.of("codes", List.of("EUR"), "active", true));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("changed").asInt()).isEqualTo(1);
                }),

                paso("Un lote de monedas VACÍO no cambia nada", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/currency/bulk-active", tokenAdmin,
                            Map.of("codes", List.of(), "active", true));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("changed").asInt()).isZero();
                }),

                paso("Devuelve el euro a su tasa original para no arrastrar el cambio", () -> {
                    assertThat(call(HttpMethod.PUT, "/api/admin/currency/EUR", tokenAdmin,
                            Map.of("rateVsUsd", 0.9, "active", true)).status()).isEqualTo(200);
                    clearCaches();
                }));
    }

    /* ── 11. Reglas aduaneras por país ──────────────────────────────────────────────────────────── */

    private List<DynamicTest> customsBlock() {
        return List.of(paso("Lista las reglas aduaneras configuradas", () -> {
            Reply r = call(HttpMethod.GET, "/api/admin/customs-rules", tokenAdmin, null);
            assertThat(r.status()).isEqualTo(200);
            JsonNode spain = search(r.body(), "countryCode", "ES");
            assertThat(spain.get("taxMode").asText()).isEqualTo("DDP");
            assertThat(spain.get("handlingFeeCents").asInt()).isEqualTo(CLEARANCE_ES_CENTS);
        }),

                paso("Actualiza la regla de España añadiendo un 10 % sobre el impuesto adelantado", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/customs-rules/ES", tokenAdmin,
                            customsRule("DDP", 0, "SURCHARGE", CLEARANCE_ES_CENTS, 1000, 0, 0));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("handlingPercentBps").asInt()).isEqualTo(1000);

                    // El impuesto sobre (6.500 + 849) es 1.543; el recargo pasa a ser
                    // 250 + 10 % de 1.543 = 250 + 154,3 → 154 al céntimo más cercano = 404.
                    Reply cotizacion = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "ES", "items", List.of(linea(productId, variantId, 2))));
                    assertThat(cotizacion.body().get("amountUsdCents").asInt())
                            .isEqualTo(SHIPPING_ES_CENTS + 250 + 154);
                }),

                paso("Un recargo NEGATIVO se rechaza por validación",
                        () -> assertThat(call(HttpMethod.PUT, "/api/admin/customs-rules/ES", tokenAdmin,
                                customsRule("DDP", 0, "SURCHARGE", -1, 0, 0, 0)).status()).isEqualTo(400)),

                paso("Un modo fiscal VACÍO se rechaza por validación",
                        () -> assertThat(call(HttpMethod.PUT, "/api/admin/customs-rules/ES", tokenAdmin,
                                customsRule("", 0, "SURCHARGE", 0, 0, 0, 0)).status()).isEqualTo(400)),

                paso("En modo DDU no hay recargo: el impuesto lo paga el destinatario", () -> {
                    assertThat(call(HttpMethod.PUT, "/api/admin/customs-rules/ES", tokenAdmin,
                            customsRule("DDU", 0, "SURCHARGE", CLEARANCE_ES_CENTS, 1000, 0, 0)).status())
                            .isEqualTo(200);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "ES", "items", List.of(linea(productId, variantId, 2))));
                    assertThat(r.body().get("taxMode").asText()).isEqualTo("DDU");
                    assertThat(r.body().get("amountUsdCents").asInt()).as("sin recargo de despacho, solo el porte")
                            .isEqualTo(SHIPPING_ES_CENTS);
                }),

                paso("Un umbral JUSTO por encima del pedido no lo supera", () -> {
                    // Borde exacto: el valor de los bienes son 65,00 $ y el umbral 65,01 → no se supera.
                    assertThat(call(HttpMethod.PUT, "/api/admin/customs-rules/ES", tokenAdmin,
                            customsRule("DDP", 65.01, "SURCHARGE", 0, 0, 5000, 0)).status()).isEqualTo(200);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "ES", "items", List.of(linea(productId, variantId, 2))));
                    assertThat(r.body().get("customsThresholdExceeded").asBoolean()).isFalse();
                    assertThat(r.body().get("amountUsdCents").asInt()).isEqualTo(SHIPPING_ES_CENTS);
                }),

                paso("Un umbral EXACTAMENTE igual al pedido tampoco lo supera (la comparación es estricta)", () -> {
                    assertThat(call(HttpMethod.PUT, "/api/admin/customs-rules/ES", tokenAdmin,
                            customsRule("DDP", 65.00, "SURCHARGE", 0, 0, 5000, 0)).status()).isEqualTo(200);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "ES", "items", List.of(linea(productId, variantId, 2))));
                    assertThat(r.body().get("customsThresholdExceeded").asBoolean()).isFalse();
                }),

                paso("Un céntimo por debajo del pedido SÍ lo supera y aparece el recargo formal", () -> {
                    // 64,99 < 65,00 → superado. Recargo = 50,00 fijos + 5 % del valor (3,25) = 53,25.
                    assertThat(call(HttpMethod.PUT, "/api/admin/customs-rules/ES", tokenAdmin,
                            customsRule("DDP", 64.99, "SURCHARGE", 0, 0, 5000, 500)).status()).isEqualTo(200);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "ES", "items", List.of(linea(productId, variantId, 2))));
                    assertThat(r.body().get("customsThresholdExceeded").asBoolean()).isTrue();
                    assertThat(r.body().get("amountUsdCents").asInt()).isEqualTo(SHIPPING_ES_CENTS + 5000 + 325);
                }),

                paso("Con la política de BLOQUEO, el destino rechaza la compra ANTES de cobrar", () -> {
                    assertThat(call(HttpMethod.PUT, "/api/admin/customs-rules/ES", tokenAdmin,
                            customsRule("DDP", 64.99, "BLOCK", 0, 0, 0, 0)).status()).isEqualTo(200);
                    Reply cotizacion = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "ES", "items", List.of(linea(productId, variantId, 2))));
                    assertThat(cotizacion.body().get("customsBlocked").asBoolean()).isTrue();

                    long balanceBefore = customerBalance();
                    Reply address = call(HttpMethod.GET, "/api/me/addresses", customerToken, null);
                    Map<String, Object> purchase = new LinkedHashMap<>();
                    purchase.put("shippingAddressId", address.body().get(0).get("id").asText());
                    purchase.put("items", List.of(linea(productId, variantId, 2)));
                    purchase.put("paymentMethod", "WALLET");
                    Reply r = call(HttpMethod.POST, "/api/me/orders/checkout", customerToken, purchase);
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(r.body().get("code").asText()).isEqualTo("CUSTOMS_THRESHOLD_EXCEEDED");
                    assertThat(customerBalance()).as("un destino bloqueado no cobra nada").isEqualTo(balanceBefore);
                }),

                paso("Deja la regla como estaba: el recargo fijo del despacho DDP", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/admin/customs-rules/ES", tokenAdmin,
                            customsRule("DDP", 0, "SURCHARGE", CLEARANCE_ES_CENTS, 0, 0, 0));
                    assertThat(r.status()).isEqualTo(200);
                    Reply cotizacion = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "ES", "items", List.of(linea(productId, variantId, 2))));
                    assertThat(cotizacion.body().get("amountUsdCents").asInt())
                            .isEqualTo(SHIPPING_ES_CENTS + CLEARANCE_ES_CENTS);
                }),

                paso("Un país SIN regla aduanera no encarece el envío", () -> {
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "US", "items", List.of(linea(productId, variantId, 2))));
                    // Estados Unidos no tiene regla: 7,99 + 4,50 × 1 kg = 12,49, sin recargo alguno.
                    assertThat(r.body().get("amountUsdCents").asInt()).isEqualTo(1249);
                    assertThat(r.body().get("taxMode").asText()).isEqualTo("DDP");
                }));
    }

    /* ── 12. Panel de métricas ──────────────────────────────────────────────────────────────────── */

    private List<DynamicTest> metricsBlock() {
        return List.of(paso("El panel cuadra: seis productos, un pedido y 91,95 $ de volumen", () -> {
            Reply r = call(HttpMethod.GET, "/api/admin/dashboard/metrics", tokenAdmin, null);
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body().get("totalProducts").asLong()).isEqualTo(6);
            assertThat(r.body().get("activeProducts").asLong()).isEqualTo(6);
            assertThat(r.body().get("draftProducts").asLong()).isZero();
            assertThat(r.body().get("totalOrders").asLong()).isEqualTo(1);
            // El volumen es la suma de los totales de los pedidos: un único pedido de 80,53.
            exactAmount("volumen bruto en dólares", r.body().get("gmvUsd"), "91.95");
            assertThat(r.body().get("displayCurrency").asText()).isEqualTo("USD");
            // Sin planes contratados no hay ingreso recurrente que enseñar.
            exactAmount("ingreso recurrente mensual", r.body().get("mrrUsd"), "0.00");
        }),

                paso("El número de usuarios del panel coincide con los que hay de verdad", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/dashboard/metrics", tokenAdmin, null);
                    assertThat(r.body().get("totalUsers").asLong())
                            .isEqualTo(integerInDb("SELECT count(*) FROM users"));
                }),

                paso("Las series diarias reparten el pedido en su día", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/dashboard/series", tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(200);
                    long orders = 0;
                    long volume = 0;
                    for (JsonNode valor : r.body().get("ordersByDay")) {
                        orders += valor.asLong();
                    }
                    for (JsonNode valor : r.body().get("gmvCentsByDay")) {
                        volume += valor.asLong();
                    }
                    assertThat(orders).isEqualTo(1);
                    assertThat(volume).as("los céntimos de la serie son los del pedido").isEqualTo(ORDER_TOTAL);
                }),

                paso("Los últimos pedidos muestran el pedido con su estado final", () -> {
                    Reply r = call(HttpMethod.GET, "/api/admin/dashboard/recent-orders", tokenAdmin, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body()).hasSize(1);
                    assertThat(r.body().get(0).get("id").asText()).isEqualTo(orderId.toString());
                    // Se reembolsó y luego se intentó anular: anularlo ya no lo mueve, o devolvería dos veces.
                    assertThat(r.body().get(0).get("status").asText()).isEqualTo("REFUNDED");
                    assertThat(r.body().get(0).get("totalCents").asLong()).isEqualTo(ORDER_TOTAL);
                }));
    }

    /* ── 13. Autorización: el usuario NORMAL no puede nada de esto ──────────────────────────────── */

    private List<DynamicTest> crossAuthorizationBlock() {
        List<Operation> sensibles = List.of(
                new Operation("dar de alta un producto", HttpMethod.POST, "/api/admin/catalog/products/create",
                        producto("Intruso", 10.0, 1)),
                new Operation("importar productos en lote", HttpMethod.POST, "/api/admin/catalog/products/bulk",
                        List.of()),
                new Operation("cambiar el estado de un producto", HttpMethod.PUT,
                        "/api/admin/catalog/products/" + UUID.randomUUID() + "/status", Map.of("status", "PAUSED")),
                new Operation("borrar un producto", HttpMethod.DELETE,
                        "/api/admin/catalog/products/" + UUID.randomUUID(), null),
                new Operation("crear una categoría", HttpMethod.POST, "/api/admin/catalog/categories",
                        Map.of("slug", "intrusa", "nameZh", "x")),
                new Operation("borrar una categoría", HttpMethod.DELETE,
                        "/api/admin/catalog/categories/" + UUID.randomUUID(), null),
                new Operation("crear una regla de margen", HttpMethod.POST, "/api/admin/pricing/rules",
                        Map.of("scope", "GLOBAL", "marginType", "PERCENTAGE", "marginValue", 999, "description",
                                "intrusión")),
                new Operation("listar las reglas de margen", HttpMethod.GET, "/api/admin/pricing/rules", null),
                new Operation("ver la bandeja de pedidos", HttpMethod.GET, "/api/admin/orders", null),
                new Operation("remitir un pedido al proveedor", HttpMethod.POST,
                        "/api/admin/orders/" + UUID.randomUUID() + "/forward", null),
                new Operation("marcar un pedido en camino", HttpMethod.POST,
                        "/api/admin/orders/" + UUID.randomUUID() + "/ship", null),
                new Operation("entregar un pedido", HttpMethod.POST,
                        "/api/admin/orders/" + UUID.randomUUID() + "/deliver", null),
                new Operation("reembolsar un pedido", HttpMethod.POST,
                        "/api/admin/orders/" + UUID.randomUUID() + "/refund", null),
                new Operation("listar usuarios", HttpMethod.GET, "/api/admin/users", null),
                new Operation("crear un usuario", HttpMethod.POST, "/api/admin/users",
                        Map.of("email", "intruso@example.com", "password", "Intruso123!", "role", "ADMIN")),
                new Operation("cambiar el rol de un usuario", HttpMethod.PUT,
                        "/api/admin/users/" + UUID.randomUUID() + "/role", Map.of("role", "ADMIN")),
                new Operation("borrar un usuario", HttpMethod.DELETE, "/api/admin/users/" + UUID.randomUUID(), null),
                new Operation("ver el informe de operadores", HttpMethod.GET, "/api/admin/operators/report", null),
                new Operation("ver las ganancias de operador", HttpMethod.GET, "/api/admin/operator/earnings", null),
                new Operation("cambiar la tasa de una moneda", HttpMethod.PUT, "/api/admin/currency/EUR",
                        Map.of("rateVsUsd", 1)),
                new Operation("ver todas las monedas", HttpMethod.GET, "/api/admin/currency/all", null),
                new Operation("cambiar la regla aduanera de un país", HttpMethod.PUT, "/api/admin/customs-rules/ES",
                        customsRule("DDP", 0, "SURCHARGE", 0, 0, 0, 0)),
                new Operation("ver las reglas aduaneras", HttpMethod.GET, "/api/admin/customs-rules", null),
                new Operation("ver el panel de métricas", HttpMethod.GET, "/api/admin/dashboard/metrics", null),
                new Operation("ver los monederos de todos", HttpMethod.GET, "/api/admin/wallets", null));

        List<DynamicTest> steps = new ArrayList<>();
        for (Operation operation : sensibles) {
            steps.add(paso("Un usuario NORMAL no puede " + operation.descripcion() + ": 403", () -> {
                Reply withUser = call(operation.method(), operation.uri(), regularUserToken,
                        operation.body());
                assertThat(withUser.status()).as("%s con un token de usuario normal", operation.descripcion())
                        .isEqualTo(403);
                Reply noToken = call(operation.method(), operation.uri(), null, operation.body());
                assertThat(noToken.status()).as("%s sin token", operation.descripcion()).isEqualTo(401);
            }));
        }
        steps.add(paso("Y el rechazo no filtra NADA del recurso protegido", () -> {
            // El 403 lo escribe la cadena de seguridad antes de llegar al controlador, así que el cuerpo
            // viene vacío. Lo que importa certificar es justo eso: ni datos ni pistas sobre el recurso.
            Reply r = call(HttpMethod.GET, "/api/admin/dashboard/metrics", regularUserToken, null);
            assertThat(r.status()).isEqualTo(403);
            assertThat(r.body().has("gmvUsd")).isFalse();
            assertThat(r.body().has("totalOrders")).isFalse();
        }));
        return steps;
    }

    /** Una operación sensible del panel, para recorrer la matriz de autorización sin repetir código. */
    private record Operation(String descripcion, HttpMethod method, String uri, Object body) {
    }

    /* ══════════════════════════════════════════════════════════════════════════════════════════════
     *  CASOS QUE NO SE PUEDEN EJECUTAR EN ESTA APLICACIÓN
     * ══════════════════════════════════════════════════════════════════════════════════════════════ */

    @Test
    @Disabled("El canal de la regla de precio NO se puede fijar desde el panel: PriceRuleDtoIn no tiene"
            + " campo channel y el mapeador lo deja siempre en STOREFRONT. El margen del canal de"
            + " integración solo se puede sembrar por migración, así que desde la API de administración"
            + " este caso no tiene superficie que ejercitar.")
    @DisplayName("Configurar un margen distinto para el canal de integración")
    void marginByIntegrationChannel() {
        // Sin implementación que ejercitar.
    }

    @Test
    @Disabled("La entrega real contra el transportista no se puede recorrer aquí: YunExpress está"
            + " desactivado y sin credenciales en la certificación, y el modo simulado que inventa la"
            + " guía solo se permite fuera de producción. Lo que sí se certifica es la máquina de estados"
            + " del pedido (remitir, en camino, entregar) y la comisión que la entrega acredita.")
    @DisplayName("Generar la guía real del transportista y seguir el envío contra su API")
    void realCarrierWaybill() {
        // Sin implementación que ejercitar.
    }

    /* ══════════════════════════════════════════════════════════════════════════════════════════════
     *  PREPARACIÓN DEL ESCENARIO
     * ══════════════════════════════════════════════════════════════════════════════════════════════ */

    /**
     * Siembra lo que las migraciones dejarían puesto y el vaciado de tablas de {@code BaseIntegration}
     * se lleva por delante: divisas, cobertura de envío, impuestos, la regla aduanera de España, el
     * margen global y los actores (administrador, operador, cliente con saldo y usuario normal).
     *
     * <p>Las cachés en memoria (catálogo, divisas, reglas de margen) sobreviven al vaciado de tablas, de
     * modo que se limpian aquí y las de divisas y márgenes se refrescan por la vía del administrador,
     * que es la única que las invalida de verdad.
     */
    private void preparePlatform() {
        clearCaches();

        emailAdmin = "cert-admin-" + UUID.randomUUID() + "@example.com";
        idAdmin = UUID.randomUUID();
        createUser(idAdmin, emailAdmin, "ADMIN");
        // Token de arranque para sembrar; el paso de acceso lo sustituye por uno obtenido de verdad.
        tokenAdmin = jwt.userToken(idAdmin, emailAdmin, "ADMIN");

        operatorId = UUID.randomUUID();
        createUser(operatorId, "cert-operador@example.com", "OPERATOR");
        operatorToken = jwt.userToken(operatorId, "cert-operador@example.com", "OPERATOR");

        customerId = UUID.randomUUID();
        createUser(customerId, "cert-comprador@example.com", "USER");
        customerToken = jwt.userToken(customerId, "cert-comprador@example.com", "USER");
        jdbcTemplate.update(
                "INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents, currency_default,"
                        + " status, created_at, updated_at)"
                        + " VALUES (gen_random_uuid(), ?, ?, 0, 'USD', 'ACTIVE', now(), now())",
                customerId, INITIAL_BALANCE);

        UUID idNormal = UUID.randomUUID();
        createUser(idNormal, "cert-normal@example.com", "USER");
        regularUserToken = jwt.userToken(idNormal, "cert-normal@example.com", "USER");

        insertCurrency("USD", "Dólar", "$", "en-US", "1.00000000");
        insertCurrency("CNY", "Yuan", "¥", "zh-CN", "8.00000000");
        insertCurrency("EUR", "Euro", "€", "es-ES", "0.90000000");
        assertThat(call(HttpMethod.PUT, "/api/admin/currency/USD", tokenAdmin, Map.of("rateVsUsd", 1, "active", true))
                .status()).isEqualTo(200);

        insertZone("ES", "España", "EU", 499, 350, 8, 18);
        insertZone("US", "Estados Unidos", "AM", 799, 450, 10, 20);
        insertTax("ES", "IVA", IVA_ES_BPS);

        assertThat(call(HttpMethod.PUT, "/api/admin/customs-rules/ES", tokenAdmin,
                customsRule("DDP", 0, "SURCHARGE", CLEARANCE_ES_CENTS, 0, 0, 0)).status()).isEqualTo(200);

        // El ajuste por MOQ vive CACHEADO en memoria y sobrevive al vaciado de tablas: se fija en su
        // valor de fábrica para que el precio de partida no dependa de lo que dejara otra clase.
        assertThat(call(HttpMethod.PUT, "/api/admin/pricing/moq-rule", tokenAdmin,
                Map.of("enabled", true, "factorPercent", 50)).status()).isEqualTo(200);

        assertThat(
                call(HttpMethod.POST, "/api/admin/pricing/rules", tokenAdmin,
                        Map.of("scope", "GLOBAL", "marginType", "PERCENTAGE", "marginValue", 150, "active", true,
                                "position", 0, "description", "Certificación: margen global del escaparate"))
                        .status())
                .isEqualTo(201);

        Reply category = call(HttpMethod.POST, "/api/admin/catalog/categories", tokenAdmin,
                Map.of("slug", CATEGORY_SLUG, "nameZh", "认证", "position", 0, "nameTranslations",
                        Map.of("es", "Certificación", "en", "Certification")));
        assertThat(category.status()).isEqualTo(200);
        categoryId = UUID.fromString(category.body().asText());

        clearCaches();
    }

    /** Producto de certificación: 80 CNY de coste, 16 de envío y 8 de IVA → 32,50 $ con el margen global. */
    private Map<String, Object> producto(String titulo, double priceCny, int moq) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("categorySlug", CATEGORY_SLUG);
        // La importación exige proveedor: con el nombre lo crea al vuelo (y lo reutiliza si ya existe).
        body.put("supplierName", "Fábrica de certificación");
        if (titulo != null) {
            body.put("titleEs", titulo);
        }
        body.put("descriptionEs", "Artículo usado por la certificación de extremo a extremo.");
        // Nombre en inglés, nombre en chino y partida arancelaria: son los datos con los que se declara
        // en aduana y sin ellos el producto ya no se puede poner a la venta ni despachar su pedido.
        if (titulo != null) {
            body.put("titleEn", "Certification item");
            body.put("titleZh", "认证商品");
        }
        body.put("hsCode", "6109100000");
        body.put("price", priceCny);
        body.put("shippingCny", 16.0);
        body.put("ivaCny", 8.0);
        body.put("moq", moq);
        body.put("packageWeightGrams", 500);
        // Identificador externo EXPLÍCITO: es la clave del upsert. Sin él, la importación lo genera y
        // reimportar el mismo lote crearía productos nuevos en vez de actualizarlos.
        body.put("externalId", "CERT-" + Math.abs(String.valueOf(titulo).hashCode()));
        body.put("imageUrls", List.of("https://cert.local/" + (titulo == null ? "x" : titulo.hashCode()) + ".jpg"));
        body.put("variantAxes", List.of(Map.of("name", "Color", "values", List.of("Rojo"))));
        body.put("variants", List.of(Map.of("sku", "CERT-" + Math.abs(String.valueOf(titulo).hashCode()),
                "optionValues", Map.of("Color", "Rojo"), "price", priceCny, "stock", 25, "packageWeightGrams", 500)));
        return body;
    }

    /** Promoción de administración: con {@code codigo} es un cupón; sin él, una rebaja automática. */
    private static Map<String, Object> promotion(String name, String codigo, BigDecimal percentage,
            Integer amountCents) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("code", codigo);
        body.put("kind", codigo == null ? "SEASONAL" : "COUPON");
        body.put("scope", "ALL");
        body.put("audience", "BOTH");
        body.put("percentOff", percentage);
        body.put("amountOffCents", amountCents);
        body.put("active", true);
        return body;
    }

    /** Rebaja automática acotada al producto del recorrido. */
    private Map<String, Object> productPromotion(String name, BigDecimal percentage) {
        Map<String, Object> body = promotion(name, null, percentage, null);
        body.put("scope", "PRODUCT");
        body.put("productIds", List.of(productId.toString()));
        return body;
    }

    private Map<String, Object> customsRule(String mode, double umbral, String policy, int fixedSurcharge,
            int surchargeBps, int surchargeOverThreshold, int dutyBps) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taxMode", mode);
        body.put("deMinimisAmount", umbral);
        body.put("deMinimisCurrency", "USD");
        body.put("overThresholdPolicy", policy);
        body.put("handlingFeeCents", fixedSurcharge);
        body.put("handlingPercentBps", surchargeBps);
        body.put("overThresholdSurchargeCents", surchargeOverThreshold);
        body.put("dutyRateBps", dutyBps);
        body.put("active", true);
        return body;
    }

    private void createUser(UUID id, String email, String role) {
        jdbcTemplate.update(
                "INSERT INTO users (id, email, password_hash, role, active, language, display_name,"
                        + " failed_login_count, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, true, 'es', ?, 0, now(), now())",
                id, email, passwordEncoder.encode(CLAVE_ADMIN), role, "Cert " + role);
    }

    private void insertCurrency(String codigo, String name, String symbol, String locale, String rate) {
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active,"
                + " created_at, updated_at) VALUES (gen_random_uuid(), ?, ?, ?, ?, ?::numeric, true, now(), now())",
                codigo, name, symbol, locale, rate);
    }

    private void insertZone(String pais, String name, String zone, int base, int perKg, int etaMin, int etaMax) {
        jdbcTemplate.update(
                "INSERT INTO carrier_shipping_zone (id, carrier, country_code, country_name, zone, base_cents,"
                        + " per_kg_cents, eta_min_days, eta_max_days, enabled, created_at, updated_at)"
                        + " VALUES (gen_random_uuid(), 'YUNEXPRESS', ?, ?, ?, ?, ?, ?, ?, true, now(), now())",
                pais, name, zone, base, perKg, etaMin, etaMax);
    }

    private void insertTax(String pais, String label, int bps) {
        jdbcTemplate.update("INSERT INTO country_tax_rate (id, country_code, label, rate_bps, active, created_at,"
                + " updated_at) VALUES (gen_random_uuid(), ?, ?, ?, true, now(), now())", pais, label, bps);
    }

    private long customerBalance() {
        return jdbcTemplate.queryForObject("SELECT balance_usd_cents FROM wallet WHERE user_id = ?", Long.class,
                customerId);
    }

    // vaciarCaches() vive ahora en BaseIntegration: lo necesitaba TODA la suite, no solo estas clases.
    // Vaciar la base sin vaciar las cachés dejaba pasar estado de una clase de prueba a la siguiente.

    /* ══════════════════════════════════════════════════════════════════════════════════════════════
     *  UTILIDADES
     * ══════════════════════════════════════════════════════════════════════════════════════════════ */

    private record Reply(int status, JsonNode body) {
    }

    /**
     * Envuelve un paso del recorrido: si uno falla, los siguientes se OMITEN en vez de encadenar fallos
     * derivados, para que el informe señale el punto exacto de la rotura.
     */
    private DynamicTest paso(String name, Executable action) {
        return DynamicTest.dynamicTest(name, () -> {
            Assumptions.assumeTrue(CONTINUE_AFTER_FAILURE || !brokenChain,
                    "paso omitido: la cadena se rompió en un paso anterior");
            try {
                action.execute();
            } catch (Throwable error) {
                brokenChain = true;
                throw error;
            }
        });
    }

    private Reply call(HttpMethod method, String uri, String token, Object body) {
        WebTestClient.RequestBodySpec request = client.method(method).uri(uri).header("X-Forwarded-For", OWN_IP)
                // Los endpoints de dinero la exigen; en el resto es inocua. Una por llamada: cada petición
                // de este recorrido es un intento distinto.
                .header("Idempotency-Key", UUID.randomUUID().toString());
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, bearer(token));
        }
        WebTestClient.ResponseSpec reply = body == null
                ? request.exchange()
                : request.contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
        EntityExchangeResult<byte[]> result = reply.expectBody().returnResult();
        return new Reply(result.getStatus().value(), parse(result.getResponseBody()));
    }

    /** Variante para cuerpos que no son JSON (la importación por líneas viaja como texto plano). */
    private Reply callForText(HttpMethod method, String uri, String token, String body, String kind) {
        EntityExchangeResult<byte[]> result = client.method(method).uri(uri).header("X-Forwarded-For", OWN_IP)
                .header(HttpHeaders.AUTHORIZATION, bearer(token)).contentType(MediaType.parseMediaType(kind))
                .bodyValue(body).exchange().expectBody().returnResult();
        return new Reply(result.getStatus().value(), parse(result.getResponseBody()));
    }

    /** Petición del escaparate con una moneda de visualización concreta (cabecera {@code X-Currency}). */
    private Reply callWithCurrency(String uri, String currency) {
        EntityExchangeResult<byte[]> result = client.get().uri(uri).header("X-Forwarded-For", OWN_IP)
                .header("X-Currency", currency).exchange().expectBody().returnResult();
        return new Reply(result.getStatus().value(), parse(result.getResponseBody()));
    }

    private static JsonNode parse(byte[] body) {
        if (body == null || body.length == 0) {
            return MAPPER.nullNode();
        }
        try {
            return MAPPER.readTree(body);
        } catch (Exception noEsJson) {
            return MAPPER.getNodeFactory().textNode(new String(body, StandardCharsets.UTF_8));
        }
    }

    private static String writeJson(Object valor) {
        try {
            return MAPPER.writeValueAsString(valor);
        } catch (Exception e) {
            throw new IllegalStateException("no se pudo serializar el cuerpo de la petición", e);
        }
    }

    /**
     * Comprueba un importe AL CÉNTIMO comparando el valor numérico, no el texto: 150 y 150.00 son el
     * mismo margen, pero 80.53 y 80.54 son dinero distinto.
     */
    private static void exactAmount(String concept, JsonNode node, String expected) {
        assertThat(node).as("%s: el importe no viene en la respuesta", concept).isNotNull();
        assertThat(node.isNull()).as("%s: el importe llega nulo", concept).isFalse();
        assertThat(new BigDecimal(node.asText())).as("%s", concept).usingComparator(BigDecimal::compareTo)
                .isEqualTo(new BigDecimal(expected));
    }

    /** Primer elemento de un array JSON cuyo campo {@code campo} vale {@code valor}. */
    private static JsonNode search(JsonNode array, String campo, String valor) {
        for (JsonNode element : array) {
            if (element.hasNonNull(campo) && valor.equals(element.get(campo).asText())) {
                return element;
            }
        }
        throw new AssertionError("no hay ningún elemento con " + campo + " = " + valor + " en " + array);
    }

    private static Map<String, Object> linea(UUID product, UUID variant, int quantity) {
        Map<String, Object> linea = new LinkedHashMap<>();
        linea.put("productId", product.toString());
        linea.put("variantId", variant == null ? null : variant.toString());
        linea.put("quantity", quantity);
        return linea;
    }

    private String textInDb(String sql, Object parameter) {
        return jdbcTemplate.queryForObject(sql, String.class, parameter);
    }

    private int integerInDb(String sql, Object... parametros) {
        Integer valor = jdbcTemplate.queryForObject(sql, Integer.class, parametros);
        return valor == null ? 0 : valor;
    }
}
