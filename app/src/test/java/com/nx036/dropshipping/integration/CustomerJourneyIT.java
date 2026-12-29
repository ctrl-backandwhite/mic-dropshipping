package com.nx036.dropshipping.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.config.BaseIntegration;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CERTIFICACIÓN DE EXTREMO A EXTREMO — recorrido COMPLETO de un cliente normal.
 *
 * <p>No es una batería de casos sueltos: es UN recorrido encadenado en el que el estado que deja cada
 * paso es la entrada del siguiente (el código de activación abre la sesión, la sesión marca el
 * favorito, el carrito alimenta la cotización, la cotización debe coincidir al céntimo con el cobro, el
 * cobro deja un pedido que se factura, se sigue, se cancela y devuelve el saldo). Por eso va en un
 * {@link TestFactory}: {@code BaseIntegration} vacía la base ANTES DE CADA MÉTODO de test, así que un
 * recorrido repartido en varios {@code @Test} perdería el estado entre pasos. Con pasos dinámicos hay
 * una sola limpieza, un solo escenario y un nombre legible por paso en el informe.
 *
 * <p><b>Dinero.</b> Todo importe se comprueba EXACTO, calculado a mano. Los números del escenario se
 * eligen para que la cuenta sea verificable a ojo (tasa CNY 8,00 → 1 USD; margen global del 150 %):
 * <pre>
 *   coste     = 80,00 CNY / 8 = 10,0000 USD
 *   base      = 10,0000 × (1 + 150/100) = 25,0000 USD
 *   IVA prod. =  8,00 CNY / 8 =  1,0000 USD   (se suma SIN margen)
 *   envío pr. = 16,00 CNY / 8 =  2,0000 USD   (se suma SIN margen)
 *   precio unitario = 25,00 + 2,50 + 5,00 = 32,50 USD → 3.250 céntimos (el IVA y el envío
 *   del proveedor llevan el mismo margen que el coste desde el 25-ago-2026)
 * </pre>
 *
 * <p><b>Alcance.</b> El recorrido cubre el doble factor REAL (alta, acceso con código de un solo uso,
 * código de respaldo de un único uso y anti-repetición), el cupón aplicado de punta a punta —desde que
 * la tienda lo emite hasta que queda canjeado en el pedido cobrado— y la lista de guardados ligada a la
 * cuenta, no al navegador.
 *
 * <p><b>Casos borde.</b> Cada bloque incluye sus límites (cero, uno, el máximo y el máximo + 1), el
 * valor EXACTO del borde de cada comparación, vacíos y nulos, la repetición (idempotencia), los estados
 * imposibles (operar sobre lo ya cancelado o ya consumido) y la autorización cruzada (el recurso de
 * otro usuario). Lo que la aplicación NO implementa se declara {@code @Disabled} con el motivo escrito,
 * nunca se omite en silencio.
 */
@DisplayName("Certificación e2e · recorrido completo del cliente")
@Tag("identity")
@Tag("storefront")
@Tag("orders")
class CustomerJourneyIT extends BaseIntegration {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * El filtro de tráfico limita por IP y sus cubos viven en memoria durante TODA la JVM: cinco altas
     * por hora, diez inicios de sesión por minuto y cien llamadas de escaparate por minuto. Con la IP
     * real (127.0.0.1) el recorrido competiría por esa cuota con cualquier otra clase de la misma
     * ejecución y fallaría por 429 sin que hubiera nada roto. Se declara una IP propia y aleatoria por
     * ejecución para que este recorrido tenga su cubo entero.
     */
    private static final String OWN_IP = "10." + ThreadLocalRandom.current().nextInt(1, 250) + "."
            + ThreadLocalRandom.current().nextInt(1, 250) + "." + ThreadLocalRandom.current().nextInt(1, 250);

    /**
     * Segunda IP, solo para el bloque de accesos. El limitador corta a los diez inicios de sesión por
     * minuto y por IP; separando el bloque del doble factor, la cuota del limitador no enmascara las
     * comprobaciones funcionales (y el propio limitador se certifica en su paso).
     */
    private static final String ACCESS_IP = "10.77." + ThreadLocalRandom.current().nextInt(1, 250) + "."
            + ThreadLocalRandom.current().nextInt(1, 250);

    private static final String PASSWORD = "CertCliente123!";
    private static final String NEW_PASSWORD = "CertCliente456!";
    private static final String CATEGORY_SLUG = "cert-recorrido-cliente";

    /* ── Importes del escenario, calculados a mano (céntimos USD) ───────────────────────────────── */

    /**
     * Precio unitario de venta: 25,00 de base con margen + 2,50 de IVA + 5,00 de envío del producto.
     *
     * <p>El IVA y el porte del proveedor son 1,00 y 2,00 en origen y llevan el MISMO factor de margen que
     * el coste (2,5) desde el 25-ago-2026: el margen grava el desembolso completo al proveedor, no solo
     * el precio del artículo. Casi todos los importes de esta clase se derivan de aquí.
     */
    private static final int UNIT_CENTS = 3250;
    /** Tarifa del transportista a España: 4,99 fijos + 3,50/kg. */
    private static final int BASE_SHIPPING_CENTS = 499;
    private static final int SHIPPING_PER_KG_CENTS = 350;
    /** Recargo fijo del despacho DDP configurado para España. */
    private static final int CLEARANCE_ES_CENTS = 250;
    /** IVA español en puntos básicos. */
    private static final int IVA_ES_BPS = 2100;
    /** Las dos unidades del recorrido tal y como las ve el comprador: 65,00 $ más su 21 %. */
    private static final int SHOWN_CART_CENTS = 7865;
    /** Impuesto de California, para comprobar que la tasa se resuelve por REGIÓN y no por país. */
    private static final int CA_TAX_BPS = 725;
    /** Saldo inicial del monedero: 200,00 USD. */
    private static final long INITIAL_BALANCE = 20000L;

    @Autowired
    private CacheManager cacheManager;

    /* ── Estado del recorrido: lo que deja un paso lo consume el siguiente ──────────────────────── */

    /**
     * Modo diagnóstico. En false (lo normal) un paso roto OMITE los siguientes: el informe señala el
     * punto exacto donde se rompió la cadena en vez de sepultarlo bajo fallos derivados. Ponerlo a true
     * ejecuta el recorrido entero pase lo que pase, que es lo útil cuando se está depurando y se quiere
     * ver todos los puntos rotos de una sola pasada.
     */
    private static final boolean CONTINUE_AFTER_FAILURE = false;

    private boolean brokenChain;
    private String tokenAdmin;
    private String customerEmail;
    private UUID customerId;
    private String customerToken;
    private String activationCode;
    private UUID productId;
    private UUID variantId;
    private String productSlug;
    private UUID addressId;
    private UUID orderId;
    private String secretTotp;
    private String usedOtp;
    private String visitorToken;
    private List<String> backupCodes = List.of();
    private String deletionCode;
    private UUID otherCustomerId;
    private String otherCustomerToken;
    private long orderTotalCents;
    private long totalWithCouponCents;

    /* ══════════════════════════════════════════════════════════════════════════════════════════════
     *  EL RECORRIDO
     * ══════════════════════════════════════════════════════════════════════════════════════════════ */

    @TestFactory
    @DisplayName("El cliente recorre la tienda de principio a fin")
    List<DynamicTest> customerJourney() {
        prepareStore();

        List<DynamicTest> steps = new ArrayList<>();
        steps.addAll(signUpAndActivationBlock());
        steps.addAll(sessionBlock());
        steps.addAll(twoFactorBlock());
        steps.addAll(catalogBlock());
        steps.addAll(favoritesBlock());
        steps.addAll(cartBlock());
        steps.addAll(saveForLaterBlock());
        steps.addAll(shippingByCountryBlock());
        steps.addAll(discountBlock());
        steps.addAll(couponBlock());
        steps.addAll(previewAndPaymentBlock());
        steps.addAll(orderBlock());
        steps.addAll(cancellationAndRefundBlock());
        steps.addAll(accountDeletionBlock());
        return steps;
    }

    /* ── 1. Registro y correo de activación ─────────────────────────────────────────────────────── */

    private List<DynamicTest> signUpAndActivationBlock() {
        return List.of(step("Se registra con un correo nuevo y la cuenta nace DESACTIVADA", () -> {
            customerEmail = "cert-cliente-" + UUID.randomUUID() + "@example.com";
            Reply r = call(HttpMethod.POST, "/api/auth/register", null,
                    Map.of("email", customerEmail, "password", PASSWORD, "firstName", "Ada", "lastName1", "Lovelace",
                            "country", "ES", "language", "es", "acceptedTerms", true, "acceptedTermsVersion",
                            "2026-07-31"));
            assertThat(r.status()).as("alta correcta").isEqualTo(201);
            customerId = UUID.fromString(r.body().get("userId").asText());
            // El estado REAL en base de datos, no solo el código HTTP: nace inactiva y con código.
            assertThat(booleanInDb("SELECT active FROM users WHERE id = ?", customerId))
                    .as("la cuenta recién creada no puede estar activa").isFalse();
            assertThat(textInDb("SELECT activation_code FROM users WHERE id = ?", customerId))
                    .as("código de activación generado (en la base, solo su hash)").isNotBlank();
        }),

                step("El correo de activación queda encolado con el código de 6 cifras y SIN enlace", () -> {
                    // El correo no se envía en la petición: se encola. Es lo que hay que certificar —que
                    // existe, va al destinatario correcto y transporta el código que abrirá la cuenta.
                    Map<String, Object> email = jdbcTemplate
                            .queryForMap("SELECT to_address, subject, body_html, status FROM outbound_email"
                                    + " WHERE to_address = ? ORDER BY created_at DESC LIMIT 1", customerEmail);
                    assertThat(email.get("to_address")).isEqualTo(customerEmail);
                    String body = (String) email.get("body_html");
                    Matcher codeText = Pattern.compile("letter-spacing:8px;\">(\\d{6})</p>").matcher(body);
                    assertThat(codeText.find()).as("el cuerpo del correo debe llevar el código de 6 cifras").isTrue();
                    activationCode = codeText.group(1);
                    // Desde el 17-dic-2026 no hay enlace: llevaba a la web también a quien se daba de alta en la app.
                    assertThat(body).doesNotContain("/activate?code=");
                    assertThat(textInDb("SELECT activation_code FROM users WHERE id = ?", customerId))
                            .as("la base guarda el hash, nunca el código en claro").isNotEqualTo(activationCode);
                }),

                step("Un alta repetida con el MISMO correo responde IGUAL que una buena, sin duplicar", () -> {
                    // Anti-enumeración: la respuesta es idéntica a la de un alta correcta (201 y un id
                    // efímero) para que nadie pueda distinguir "correo registrado" de "correo libre". Lo
                    // que se certifica es que el disfraz es completo Y que no se crea una segunda cuenta.
                    Reply r = call(HttpMethod.POST, "/api/auth/register", null, Map.of("email", customerEmail,
                            "password", PASSWORD, "acceptedTerms", true, "acceptedTermsVersion", "2026-07-31"));
                    assertThat(r.status()).as("mismo status que un alta correcta").isEqualTo(201);
                    assertThat(r.body().get("userId").asText()).as("el id devuelto es de usar y tirar, no el real")
                            .isNotEqualTo(customerId.toString());
                    assertThat(integerInDb("SELECT count(*) FROM users WHERE email = ?", customerEmail))
                            .as("sigue habiendo UNA sola fila").isEqualTo(1);
                    assertThat(integerInDb("SELECT count(*) FROM outbound_email WHERE to_address = ?", customerEmail))
                            .as("y no se reenvía ningún correo al titular").isEqualTo(1);
                }),

                step("Un alta con contraseña de 7 caracteres (uno por debajo del mínimo) se rechaza", () ->
                // Valor límite: el mínimo son 8; con 7 la validación del DTO responde 400.
                assertThat(call(HttpMethod.POST, "/api/auth/register", null,
                        Map.of("email", "cert-corta-" + UUID.randomUUID() + "@example.com", "password", "Ab1!efg"))
                        .status()).isEqualTo(400)),

                step("Entrar sin activar: con la contraseña buena se pide el código; con la mala, el 401 de siempre",
                        () -> {
                            // Sin el motivo, quien cerraba la app antes de teclear el código no podía volver a activar.
                            Reply good = call(HttpMethod.POST, "/api/auth/login", null,
                                    Map.of("email", customerEmail, "password", PASSWORD));
                            assertThat(good.status()).isEqualTo(403);
                            assertThat(good.body().toString()).contains("ACCOUNT_NOT_ACTIVATED");
                            Reply badOne = call(HttpMethod.POST, "/api/auth/login", null,
                                    Map.of("email", customerEmail, "password", PASSWORD + "x"));
                            assertThat(badOne.status()).isEqualTo(401);
                            // La contraseña mala cuenta para el bloqueo: si no, el 403 servía para probar contraseñas sin
                            // freno (revisión de seguridad, 17-dic-2026).
                            assertThat(integerInDb("SELECT failed_login_count FROM users WHERE id = ?", customerId))
                                    .isPositive();
                            assertThat(badOne.body() == null ? "" : badOne.body().toString())
                                    .doesNotContain("ACCOUNT_NOT_ACTIVATED");
                        }),

                step("Activar con un código inexistente no abre la cuenta", () -> {
                    assertThat(call(HttpMethod.POST, "/api/auth/activate", null,
                            Map.of("email", customerEmail, "code", anotherCodeThan(activationCode))).status())
                            .isEqualTo(422);
                    assertThat(booleanInDb("SELECT active FROM users WHERE id = ?", customerId)).isFalse();
                }),

                // Los enlaces viejos activaban solo con su testigo; desde el 17-dic-2026 el correo es obligatorio.
                step("Activar SIN correo se rechaza por validación, aunque llegue un testigo de enlace viejo",
                        () -> assertThat(
                                call(HttpMethod.POST, "/api/auth/activate", null, Map.of("code", "a".repeat(43)))
                                        .status())
                                .isEqualTo(400)),

                step("Activar con un código VACÍO se rechaza por validación",
                        () -> assertThat(call(HttpMethod.POST, "/api/auth/activate", null, Map.of("code", "")).status())
                                .isEqualTo(400)),

                step("Con el código real la cuenta queda activa y el código se consume", () -> {
                    assertThat(call(HttpMethod.POST, "/api/auth/activate", null,
                            Map.of("email", customerEmail, "code", activationCode)).status()).isEqualTo(204);
                    assertThat(booleanInDb("SELECT active FROM users WHERE id = ?", customerId)).isTrue();
                    assertThat(textInDb("SELECT activation_code FROM users WHERE id = ?", customerId))
                            .as("el código se borra al usarlo").isNull();
                }),

                step("Reutilizar el código ya consumido no vuelve a activar (estado imposible)",
                        () -> assertThat(call(HttpMethod.POST, "/api/auth/activate", null,
                                Map.of("email", customerEmail, "code", activationCode)).status()).isEqualTo(422)));
    }

    /* ── 2. Sesión ──────────────────────────────────────────────────────────────────────────────── */

    private List<DynamicTest> sessionBlock() {
        return List.of(
                step("Con contraseña incorrecta no se abre sesión",
                        () -> assertThat(call(HttpMethod.POST, "/api/auth/login", null,
                                Map.of("email", customerEmail, "password", "NoEsLaMia1!")).status()).isEqualTo(401)),

                step("Un token de Google falso no abre sesión, y el motivo viene con su código", () -> {
                    // La ruta es pública (aún no hay token) y la firma la comprueba el verificador: si la regla
                    // de seguridad la cerrara, el código sería el genérico SE002 y la app no sabría qué decir.
                    Reply r = call(HttpMethod.POST, "/api/auth/google/id-token", null,
                            Map.of("idToken", "esto.no.es-un-jwt", "nonce", "testigo"));
                    assertThat(r.status()).isEqualTo(401);
                    assertThat(r.body().get("code").asText()).isEqualTo("GOOGLE_TOKEN_INVALID");
                }),

                step("Con las credenciales correctas entra y recibe su par de tokens", () -> {
                    Reply r = call(HttpMethod.POST, "/api/auth/login", null,
                            Map.of("email", customerEmail, "password", PASSWORD));
                    assertThat(r.status()).isEqualTo(200);
                    customerToken = r.body().get("token").asText();
                    assertThat(customerToken).isNotBlank();
                    assertThat(r.body().get("refreshToken").asText()).isNotBlank();
                    assertThat(r.body().get("tokenType").asText()).isEqualTo("Bearer");
                    assertThat(r.body().get("user").get("email").asText()).isEqualTo(customerEmail);
                }),

                step("Su perfil responde con la identidad recién autenticada", () -> {
                    Reply r = call(HttpMethod.GET, "/api/me", customerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("email").asText()).isEqualTo(customerEmail);
                    assertThat(r.body().get("id").asText()).isEqualTo(customerId.toString());
                }),

                step("Sin token, el perfil responde vacío y NO filtra ningún dato", () -> {
                    // GET /api/me es, a propósito, la sonda de arranque del front: responde 200 aunque no
                    // haya sesión (así el SPA distingue "no logueado" de "servidor caído"). Lo que hay que
                    // certificar es que sin token NO sale ni un dato: cuerpo vacío.
                    Reply r = call(HttpMethod.GET, "/api/me", null, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().isNull()).as("sin sesión no puede viajar ningún perfil").isTrue();
                }),

                step("Las rutas privadas de /api/me sí exigen token: sin él, 401",
                        () -> assertThat(call(HttpMethod.GET, "/api/me/orders", null, null).status()).isEqualTo(401)));
    }

    /* ── 3. Doble factor: alta, comprobación y baja ─────────────────────────────────────────────── */

    private List<DynamicTest> twoFactorBlock() {
        return List.of(step("Antes de darlo de alta, el doble factor figura desactivado", () -> {
            Reply r = call(HttpMethod.GET, "/api/me/2fa/status", customerToken, null);
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body().get("enabled").asBoolean()).isFalse();
        }),

                step("El alta devuelve el secreto y la URL del código QR", () -> {
                    Reply r = call(HttpMethod.POST, "/api/me/2fa/setup", customerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    secretTotp = r.body().get("base32Secret").asText();
                    // 20 bytes en base32 son 32 caracteres: el secreto tiene el tamaño del estándar.
                    assertThat(secretTotp).hasSize(32);
                    assertThat(r.body().get("otpauthUrl").asText()).startsWith("otpauth://totp/")
                            .contains("secret=" + secretTotp);
                }),

                step("Un código de un dígito de más (siete) no activa el doble factor", () -> {
                    // El DTO solo exige que no venga vacío; la longitud la valida el algoritmo, así que un
                    // código de siete dígitos se rechaza como regla de negocio (422) y no por validación.
                    assertThat(call(HttpMethod.POST, "/api/me/2fa/verify", customerToken, Map.of("otp", "1234567"))
                            .status()).isEqualTo(422);
                    assertThat(call(HttpMethod.GET, "/api/me/2fa/status", customerToken, null).body().get("enabled")
                            .asBoolean()).isFalse();
                }),

                step("Un código VACÍO se rechaza por validación",
                        () -> assertThat(
                                call(HttpMethod.POST, "/api/me/2fa/verify", customerToken, Map.of("otp", "")).status())
                                .isEqualTo(400)),

                step("Un código de seis dígitos pero equivocado no activa el doble factor", () -> {
                    // "000000" solo sería válido por casualidad; se calcula el correcto y se envía OTRO.
                    String correct = totp(secretTotp, System.currentTimeMillis() / 1000);
                    String incorrect = correct.equals("000000") ? "999999" : "000000";
                    assertThat(call(HttpMethod.POST, "/api/me/2fa/verify", customerToken, Map.of("otp", incorrect))
                            .status()).isEqualTo(422);
                    assertThat(call(HttpMethod.GET, "/api/me/2fa/status", customerToken, null).body().get("enabled")
                            .asBoolean()).isFalse();
                }),

                step("Con el código correcto se activa y entrega DIEZ códigos de respaldo únicos", () -> {
                    Reply r = call(HttpMethod.POST, "/api/me/2fa/verify", customerToken,
                            Map.of("otp", totp(secretTotp, System.currentTimeMillis() / 1000)));
                    assertThat(r.status()).isEqualTo(200);
                    backupCodes = new ArrayList<>();
                    r.body().get("backupCodes").forEach(n -> backupCodes.add(n.asText()));
                    assertThat(backupCodes).hasSize(10).doesNotHaveDuplicates();
                    assertThat(call(HttpMethod.GET, "/api/me/2fa/status", customerToken, null).body().get("enabled")
                            .asBoolean()).isTrue();
                }),

                step("Repetir el alta con el doble factor ya activo se rechaza",
                        () -> assertThat(call(HttpMethod.POST, "/api/me/2fa/setup", customerToken, null).status())
                                .isEqualTo(422)),

                step("Con el doble factor activo, entrar SIN código se rechaza pidiéndolo", () -> {
                    // El primer factor es correcto: la contraseña es la suya. Aun así no se entra, y el
                    // motivo se distingue del de credenciales malas para que el front pida el código.
                    Reply r = callFrom(ACCESS_IP, HttpMethod.POST, "/api/auth/login", null,
                            Map.of("email", customerEmail, "password", PASSWORD));
                    assertThat(r.status()).isEqualTo(401);
                    assertThat(r.body().get("code").asText()).isEqualTo("MFA_REQUIRED");
                }),

                step("Con un código de un solo uso equivocado tampoco se entra", () -> {
                    String correct = totp(secretTotp, System.currentTimeMillis() / 1000);
                    String incorrect = correct.equals("000000") ? "999999" : "000000";
                    Reply r = callFrom(ACCESS_IP, HttpMethod.POST, "/api/auth/login", null,
                            Map.of("email", customerEmail, "password", PASSWORD, "otp", incorrect));
                    assertThat(r.status()).isEqualTo(401);
                    assertThat(r.body().get("code").asText()).isEqualTo("MFA_INVALID");
                }),

                step("Con la contraseña Y el código correcto sí entra", () -> {
                    // Se usa el código del step SIGUIENTE (30 s por delante, dentro de la tolerancia de
                    // deriva): el del step actual ya se gastó al dar de alta el doble factor y el
                    // anti-repetición lo rechazaría. Eso se certifica justo debajo.
                    usedOtp = totp(secretTotp, System.currentTimeMillis() / 1000 + 30);
                    Reply r = callFrom(ACCESS_IP, HttpMethod.POST, "/api/auth/login", null,
                            Map.of("email", customerEmail, "password", PASSWORD, "otp", usedOtp));
                    assertThat(r.status()).isEqualTo(200);
                    customerToken = r.body().get("token").asText();
                    assertThat(customerToken).isNotBlank();
                }),

                step("Ese MISMO código ya no vale una segunda vez: no hay repetición posible", () -> {
                    // Anti-repetición: aunque el código siga dentro de su ventana de 30 s, su contador ya
                    // está consumido. Sin esto, quien viera el código por encima del hombro entraría.
                    Reply r = callFrom(ACCESS_IP, HttpMethod.POST, "/api/auth/login", null,
                            Map.of("email", customerEmail, "password", PASSWORD, "otp", usedOtp));
                    assertThat(r.status()).isEqualTo(401);
                    assertThat(r.body().get("code").asText()).isEqualTo("MFA_INVALID");
                }),

                step("Si pierde el móvil, un código de respaldo también le abre la sesión", () -> {
                    Reply r = callFrom(ACCESS_IP, HttpMethod.POST, "/api/auth/login", null,
                            Map.of("email", customerEmail, "password", PASSWORD, "otp", backupCodes.get(0)));
                    assertThat(r.status()).isEqualTo(200);
                    customerToken = r.body().get("token").asText();
                }),

                step("Ese código de respaldo es de UN SOLO uso: repetirlo ya no vale", () -> {
                    Reply r = callFrom(ACCESS_IP, HttpMethod.POST, "/api/auth/login", null,
                            Map.of("email", customerEmail, "password", PASSWORD, "otp", backupCodes.get(0)));
                    assertThat(r.status()).isEqualTo(401);
                    assertThat(r.body().get("code").asText()).isEqualTo("MFA_INVALID");
                }),

                step("Regenerar los códigos de respaldo invalida el juego anterior", () -> {
                    // Con la sesión no basta, ni recién abierta: quien la robe se llevaría diez llaves nuevas.
                    assertThat(call(HttpMethod.POST, "/api/me/2fa/backup-codes/regenerate", customerToken, null).body()
                            .get("code").asText()).isEqualTo("REAUTH_REQUIRED");
                    Reply r = call(HttpMethod.POST, "/api/me/2fa/backup-codes/regenerate", customerToken,
                            Map.of("password", PASSWORD));
                    assertThat(r.status()).isEqualTo(200);
                    List<String> newOnes = new ArrayList<>();
                    r.body().get("backupCodes").forEach(n -> newOnes.add(n.asText()));
                    assertThat(newOnes).hasSize(10).doesNotContainAnyElementsOf(backupCodes);
                    backupCodes = newOnes;
                }),

                step("La baja del doble factor con contraseña equivocada se rechaza", () -> {
                    assertThat(call(HttpMethod.POST, "/api/me/2fa/disable", customerToken,
                            Map.of("password", "NoEsLaMia1!")).status()).isEqualTo(422);
                    assertThat(call(HttpMethod.GET, "/api/me/2fa/status", customerToken, null).body().get("enabled")
                            .asBoolean()).isTrue();
                }),

                step("Con su contraseña, la baja del doble factor sí se completa", () -> {
                    assertThat(call(HttpMethod.POST, "/api/me/2fa/disable", customerToken, Map.of("password", PASSWORD))
                            .status()).isEqualTo(204);
                    assertThat(call(HttpMethod.GET, "/api/me/2fa/status", customerToken, null).body().get("enabled")
                            .asBoolean()).isFalse();
                    assertThat(integerInDb("SELECT count(*) FROM totp_secret WHERE user_id = ?", customerId))
                            .as("el secreto se borra de la base al dar de baja").isZero();
                }),

                step("Dada de baja, regenerar códigos de respaldo ya no es posible",
                        () -> assertThat(call(HttpMethod.POST, "/api/me/2fa/backup-codes/regenerate", customerToken,
                                Map.of("password", PASSWORD)).status()).isEqualTo(404)),

                step("Y sin doble factor vuelve a entrar solo con su contraseña", () -> {
                    Reply r = callFrom(ACCESS_IP, HttpMethod.POST, "/api/auth/login", null,
                            Map.of("email", customerEmail, "password", PASSWORD));
                    assertThat(r.status()).isEqualTo(200);
                    customerToken = r.body().get("token").asText();
                }),

                step("El limitador corta la fuerza bruta: el intento 11 en un minuto ya no se atiende", () -> {
                    // Diez intentos por minuto y por IP. Se usa una IP de usar y tirar para no gastar la
                    // cuota del recorrido, que es justo lo que el limitador está para impedir.
                    String attackerIp = "10.66.66." + ThreadLocalRandom.current().nextInt(1, 250);
                    int lastStatus = 0;
                    for (int attempt = 1; attempt <= 11; attempt++) {
                        lastStatus = callFrom(attackerIp, HttpMethod.POST, "/api/auth/login", null,
                                Map.of("email", customerEmail, "password", "NoEsLaMia1!")).status();
                    }
                    assertThat(lastStatus).as("el intento que pasa del tope se corta con 429").isEqualTo(429);
                }));
    }

    /* ── 4. Catálogo, búsqueda y ficha ──────────────────────────────────────────────────────────── */

    private List<DynamicTest> catalogBlock() {
        return List.of(step("El listado del escaparate ya NO es anónimo: sin sesión responde 401", () ->
        // Anti-clonado: volcar el catálogo entero exige estar identificado. La ficha suelta
        // sigue siendo pública (se comprueba más abajo), que es lo que necesita el SEO.
        assertThat(call(HttpMethod.GET, "/api/catalog/products?lang=es", null, null).status()).isEqualTo(401)),

                step("El escaparate lista el producto con su precio EXACTO, IVA incluido: 39,33 $", () -> {
                    Reply r = call(HttpMethod.GET, "/api/catalog/products?lang=es&size=24", customerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("totalElements").asInt()).isEqualTo(1);
                    JsonNode sheet = r.body().get("items").get(0);
                    assertThat(sheet.get("id").asText()).isEqualTo(productId.toString());
                    assertThat(sheet.get("title").asText()).isEqualTo("Camiseta de certificación");
                    // 80 CNY / 8 = 10 USD de coste → ×2,5 = 25 de base; el IVA (1) y el envío (2) llevan el
                    // mismo factor 2,5 → +2,50 +5,00 = 32,50. Con el 21 % español dentro, 39,33.
                    exactAmount("precio mostrado en el listado", sheet.get("displayPrice"), "39.33");
                    assertThat(sheet.get("displayCurrency").asText()).isEqualTo("USD");
                    assertThat(sheet.get("displayFormatted").asText()).isEqualTo("$39.33");
                }),

                step("La segunda página del listado viene vacía pero con el total correcto", () -> {
                    Reply r = call(HttpMethod.GET, "/api/catalog/products?lang=es&page=1&size=24", customerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("items")).isEmpty();
                    assertThat(r.body().get("totalElements").asInt()).isEqualTo(1);
                }),

                step("Buscar por una palabra del título encuentra el producto", () -> {
                    Reply r = call(HttpMethod.GET, "/api/catalog/products?lang=es&q=camiseta", customerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("totalElements").asInt()).isEqualTo(1);
                }),

                step("Buscar una palabra que no existe devuelve un listado vacío, no un error", () -> {
                    Reply r = call(HttpMethod.GET, "/api/catalog/products?lang=es&q=zzzznoexiste", customerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("totalElements").asInt()).isZero();
                }),

                step("El buscador global responde aunque el motor de búsqueda no esté (degradación limpia)", () -> {
                    // La certificación corre a propósito SIN motor de búsqueda (ver la anotación de
                    // la clase): lo que se exige es que el endpoint no reviente y devuelva un
                    // resultado vacío bien formado en vez de un 500 en la cara del cliente. La
                    // búsqueda funcional del escaparate, que va por SQL, se certifica arriba.
                    Reply r = call(HttpMethod.GET, "/api/search?q=camiseta&lang=es", customerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("total").asLong()).isZero();
                    assertThat(r.body().get("items")).isEmpty();
                }),

                step("La ficha del producto trae su variante y el mismo precio que el listado", () -> {
                    Reply r = call(HttpMethod.GET, "/api/catalog/products/" + productSlug + "?lang=es", customerToken,
                            null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("slug").asText()).isEqualTo(productSlug);
                    assertThat(r.body().get("moq").asInt()).isEqualTo(1);
                    exactAmount("precio mostrado en la ficha", r.body().get("displayPrice"), "39.33");
                    assertThat(r.body().get("displayFormatted").asText()).isEqualTo("$39.33");
                    assertThat(r.body().get("variants")).hasSize(1);
                    variantId = UUID.fromString(r.body().get("variants").get(0).get("id").asText());
                    assertThat(r.body().get("variants").get(0).get("active").asBoolean()).isTrue();
                }),

                step("La ficha NO le filtra al cliente el coste, el margen ni el desglose del precio", () -> {
                    // Es lo que separa el precio de venta de la información interna: coste de compra,
                    // porcentaje de margen y descomposición base/IVA/envío son solo para administración.
                    Reply r = call(HttpMethod.GET, "/api/catalog/products/" + productSlug + "?lang=es", null, null);
                    for (String internalField : List.of("costUsd", "retailUsd", "appliedMarginPercent", "baseFormatted",
                            "margenInternoFormatted", "shippingFormatted")) {
                        assertThat(r.body().get(internalField).isNull())
                                .as("%s no puede salir al cliente", internalField).isTrue();
                    }
                }),

                step("Una ficha con un identificador inventado responde 404", () -> assertThat(
                        call(HttpMethod.GET, "/api/catalog/products/no-existe-este-slug?lang=es", null, null).status())
                        .isEqualTo(404)));
    }

    /* ── 5. Favoritos (la lista "para más tarde" que sí existe) ─────────────────────────────────── */

    private List<DynamicTest> favoritesBlock() {
        return List.of(step("Marca el producto como favorito", () -> {
            Reply r = call(HttpMethod.POST, "/api/me/favorites/" + productId, customerToken, null);
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body().get("favorite").asBoolean()).isTrue();
            assertThat(integerInDb("SELECT count(*) FROM product_favorite WHERE user_id = ?", customerId)).isEqualTo(1);
        }),

                step("Marcarlo dos veces no lo duplica (idempotencia)", () -> {
                    assertThat(call(HttpMethod.POST, "/api/me/favorites/" + productId, customerToken, null).body()
                            .get("favorite").asBoolean()).isTrue();
                    assertThat(integerInDb("SELECT count(*) FROM product_favorite WHERE user_id = ?", customerId))
                            .as("sigue habiendo un único favorito").isEqualTo(1);
                }),

                step("Su lista de favoritos devuelve exactamente ese producto", () -> {
                    Reply ids = call(HttpMethod.GET, "/api/me/favorites/ids", customerToken, null);
                    assertThat(ids.status()).isEqualTo(200);
                    assertThat(ids.body()).hasSize(1);
                    assertThat(ids.body().get(0).asText()).isEqualTo(productId.toString());

                    Reply list = call(HttpMethod.GET, "/api/me/favorites?lang=es", customerToken, null);
                    assertThat(list.body().get("totalElements").asInt()).isEqualTo(1);
                    exactAmount("precio en la lista de favoritos", list.body().get("items").get(0).get("displayPrice"),
                            "39.33");
                }),

                step("Los favoritos de otro cliente no se mezclan con los suyos", () -> {
                    // Autorización cruzada por diseño: la lista se resuelve por el token, no por parámetro.
                    Reply r = call(HttpMethod.GET, "/api/me/favorites/ids", otherCustomerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body()).as("el otro cliente no ve el favorito ajeno").isEmpty();
                }),

                step("Quitar el favorito lo elimina, y quitarlo otra vez no falla", () -> {
                    assertThat(call(HttpMethod.DELETE, "/api/me/favorites/" + productId, customerToken, null).body()
                            .get("favorite").asBoolean()).isFalse();
                    assertThat(call(HttpMethod.DELETE, "/api/me/favorites/" + productId, customerToken, null).body()
                            .get("favorite").asBoolean()).as("borrar dos veces es idempotente").isFalse();
                    assertThat(integerInDb("SELECT count(*) FROM product_favorite WHERE user_id = ?", customerId))
                            .isZero();
                }),

                step("Lo vuelve a marcar: se lo lleva al carrito desde su lista",
                        () -> assertThat(call(HttpMethod.POST, "/api/me/favorites/" + productId, customerToken, null)
                                .body().get("favorite").asBoolean()).isTrue()));
    }

    /* ── 6. Carrito ─────────────────────────────────────────────────────────────────────────────── */

    private List<DynamicTest> cartBlock() {
        return List.of(step("Añade DOS unidades al carrito y el subtotal es exactamente 78,65 $, IVA incluido", () -> {
            Reply r = call(HttpMethod.POST, "/api/catalog/cart-quote", customerToken,
                    List.of(line(productId, variantId, 2)));
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body().get("currency").asText()).isEqualTo("USD");
            assertThat(r.body().get("items")).hasSize(1);
            exactAmount("precio unitario del carrito", r.body().get("items").get(0).get("unit"), "39.33");
            exactAmount("total de la línea", r.body().get("items").get(0).get("lineTotal"), "78.65");
            // 3.250 × 2 = 6.500 céntimos. Ni uno más.
            exactAmount("subtotal del carrito", r.body().get("subtotal"), "78.65");
            assertThat(r.body().get("subtotalFormatted").asText()).isEqualTo("$78.65");
        }),

                step("Con UNA unidad (el mínimo) el subtotal es el precio unitario", () -> {
                    Reply r = call(HttpMethod.POST, "/api/catalog/cart-quote", customerToken,
                            List.of(line(productId, variantId, 1)));
                    exactAmount("subtotal de una unidad", r.body().get("subtotal"), "39.33");
                }),

                step("Un carrito VACÍO cotiza a cero sin romperse", () -> {
                    Reply r = call(HttpMethod.POST, "/api/catalog/cart-quote", customerToken, List.of());
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("items")).isEmpty();
                    exactAmount("subtotal de un carrito vacío", r.body().get("subtotal"), "0.00");
                }),

                step("Una línea de un producto que ya no existe se descarta y no suma", () -> {
                    Reply r = call(HttpMethod.POST, "/api/catalog/cart-quote", customerToken,
                            List.of(line(productId, variantId, 1), line(UUID.randomUUID(), null, 5)));
                    assertThat(r.body().get("items")).as("solo cotiza la línea vendible").hasSize(1);
                    exactAmount("subtotal ignorando la línea rota", r.body().get("subtotal"), "39.33");
                }),

                step("Recupera el carrito: volver a cotizarlo da EXACTAMENTE el mismo importe", () -> {
                    // El carrito activo vive en el navegador; lo que la plataforma garantiza es que
                    // re-cotizarlo no cambia el precio mientras no cambie el catálogo.
                    Reply r = call(HttpMethod.POST, "/api/catalog/cart-quote", customerToken,
                            List.of(line(productId, variantId, 2)));
                    exactAmount("subtotal al recuperar el carrito", r.body().get("subtotal"), "78.65");
                }));
    }

    /* ── 6-bis. Guardar para más tarde (lista ligada a la cuenta, no al navegador) ──────────────── */

    private List<DynamicTest> saveForLaterBlock() {
        return List.of(step("Su lista de guardados nace vacía", () -> {
            Reply r = call(HttpMethod.GET, "/api/me/saved-cart", customerToken, null);
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body()).isEmpty();
        }),

                step("Guarda el producto para más tarde y la respuesta trae la lista entera", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/me/saved-cart", customerToken, savedLine(1));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body()).hasSize(1);
                    JsonNode stored = r.body().get(0);
                    assertThat(stored.get("productId").asText()).isEqualTo(productId.toString());
                    assertThat(stored.get("quantity").asInt()).isEqualTo(1);
                    assertThat(stored.get("sourceCurrency").asText()).isEqualTo("CNY");
                    exactAmount("precio de proveedor congelado", stored.get("unitPriceSource"), "80.0000");
                }),

                step("Guardar la MISMA línea otra vez SUMA cantidad en vez de duplicarla", () -> {
                    Reply r = call(HttpMethod.PUT, "/api/me/saved-cart", customerToken, savedLine(2));
                    assertThat(r.body()).hasSize(1);
                    assertThat(r.body().get(0).get("quantity").asInt()).as("1 + 2 = 3").isEqualTo(3);
                    assertThat(integerInDb("SELECT count(*) FROM saved_cart_item WHERE user_id = ?", customerId))
                            .isEqualTo(1);
                }),

                step("La lista sobrevive a la sesión: es de la CUENTA, no del navegador", () -> {
                    // Se lee con un token recién emitido para el mismo usuario: si viviera en el cliente,
                    // aquí no habría nada. Esto es lo que permite seguir la compra desde otro dispositivo.
                    String otherDevice = jwt.userToken(customerId, customerEmail, "USER");
                    Reply r = call(HttpMethod.GET, "/api/me/saved-cart", otherDevice, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body()).hasSize(1);
                    assertThat(r.body().get(0).get("quantity").asInt()).isEqualTo(3);
                }),

                step("Guardar CERO unidades se rechaza por validación", () -> {
                    Map<String, Object> zero = savedLine(1);
                    zero.put("quantity", 0);
                    assertThat(call(HttpMethod.PUT, "/api/me/saved-cart", customerToken, zero).status()).isEqualTo(400);
                }),

                step("Guardar una unidad por encima del tope (100.001) se rechaza por validación", () -> {
                    Map<String, Object> past = savedLine(1);
                    past.put("quantity", 100_001);
                    assertThat(call(HttpMethod.PUT, "/api/me/saved-cart", customerToken, past).status()).isEqualTo(400);
                }),

                step("Guardar un producto que no existe responde 404", () -> {
                    Map<String, Object> ghost = savedLine(1);
                    ghost.put("productId", UUID.randomUUID().toString());
                    Reply r = call(HttpMethod.PUT, "/api/me/saved-cart", customerToken, ghost);
                    assertThat(r.status()).isEqualTo(404);
                    assertThat(r.body().get("code").asText()).isEqualTo("ENF001");
                }),

                step("Al entrar, el carrito del invitado se FUNDE con lo que ya tenía guardado", () -> {
                    // Es el caso real: navegaba sin sesión, tenía una unidad en el carrito local y al
                    // identificarse no puede perderla ni pisar lo que ya había guardado: se suman.
                    Reply r = call(HttpMethod.POST, "/api/me/saved-cart/merge", customerToken, List.of(savedLine(2)));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body()).hasSize(1);
                    assertThat(r.body().get(0).get("quantity").asInt()).as("3 + 2 = 5").isEqualTo(5);
                }),

                step("Fundir una lista VACÍA no cambia nada", () -> {
                    Reply r = call(HttpMethod.POST, "/api/me/saved-cart/merge", customerToken, List.of());
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get(0).get("quantity").asInt()).isEqualTo(5);
                }),

                step("La lista de otro cliente no se mezcla con la suya", () -> {
                    Reply r = call(HttpMethod.GET, "/api/me/saved-cart", otherCustomerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body()).isEmpty();
                }),

                step("Quita el guardado y la lista se queda vacía", () -> {
                    Reply r = call(HttpMethod.DELETE, "/api/me/saved-cart/" + productId + "?variantId=" + variantId,
                            customerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body()).isEmpty();
                    assertThat(integerInDb("SELECT count(*) FROM saved_cart_item WHERE user_id = ?", customerId))
                            .isZero();
                }),

                step("Quitarlo otra vez no falla (idempotente)",
                        () -> assertThat(
                                call(HttpMethod.DELETE, "/api/me/saved-cart/" + productId + "?variantId=" + variantId,
                                        customerToken, null).status())
                                .isEqualTo(200)));
    }

    /* ── 7. Envío por país ──────────────────────────────────────────────────────────────────────── */

    private List<DynamicTest> shippingByCountryBlock() {
        return List.of(step("Cotiza a España: 8,49 $ de porte más 2,50 $ de despacho = 10,99 $", () -> {
            Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                    Map.of("country", "ES", "items", List.of(line(productId, variantId, 2))));
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body().get("supported").asBoolean()).isTrue();
            // 2 unidades × 500 g = 1 kg → 499 + 350×1 = 849; más 250 de despacho DDP = 1.099.
            int expectedShipping = BASE_SHIPPING_CENTS + SHIPPING_PER_KG_CENTS + CLEARANCE_ES_CENTS;
            assertThat(expectedShipping).isEqualTo(1099);
            assertThat(r.body().get("amountUsdCents").asInt()).isEqualTo(expectedShipping);
            assertThat(r.body().get("saleTax").get("mode").asText()).isEqualTo("INCLUDED");
            assertThat(r.body().get("shippingFormatted").asText()).as("10,99 con su 21 % dentro").isEqualTo("$13.30");
            assertThat(r.body().get("taxMode").asText()).isEqualTo("DDP");
            assertThat(r.body().get("customsThresholdExceeded").asBoolean()).isFalse();
        }),

                step("Cotiza a Estados Unidos con California: la tasa se resuelve por REGIÓN", () -> {
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "US", "region", "CA", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("supported").asBoolean()).isTrue();
                    // Estados Unidos: 7,99 fijos + 4,50/kg, sin regla aduanera → 799 + 450 = 1.249.
                    assertThat(r.body().get("amountUsdCents").asInt()).isEqualTo(1249);
                    assertThat(r.body().get("subtotalFormatted").asText())
                            .as("manda la tasa de California, no la nacional").isEqualTo(shownWithTax(CA_TAX_BPS));
                }),

                step("Sin región, Estados Unidos cae a la tasa NACIONAL", () -> {
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "US", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.body().get("subtotalFormatted").asText()).isEqualTo(shownWithTax(400));
                }),

                step("A un destino desactivado no se envía y el importe es cero", () -> {
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "JP", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("supported").asBoolean()).isFalse();
                    assertThat(r.body().get("amountUsdCents").asInt()).isZero();
                }),

                step("Con el país VACÍO tampoco hay envío, y no es un error del servidor", () -> {
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "", "items", List.of(line(productId, variantId, 1))));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("supported").asBoolean()).isFalse();
                }),

                step("La cobertura publica España y Estados Unidos, y NUNCA el destino desactivado", () -> {
                    Reply r = call(HttpMethod.GET, "/api/shipping/countries", null, null);
                    assertThat(r.status()).isEqualTo(200);
                    List<String> countries = new ArrayList<>();
                    r.body().forEach(n -> countries.add(n.get("countryCode").asText()));
                    assertThat(countries).containsExactlyInAnyOrder("ES", "US");
                }),

                step("El peso del bulto escala el porte: 1 unidad (500 g) paga menos que 2 (1 kg)", () -> {
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "ES", "items", List.of(line(productId, variantId, 1))));
                    // 0,5 kg → 499 + round(350 × 0,5) = 499 + 175 = 674; más 250 de despacho = 924.
                    assertThat(r.body().get("amountUsdCents").asInt()).isEqualTo(924);
                }));
    }

    /* ── 8. Descuento aplicado al carrito ───────────────────────────────────────────────────────── */

    private List<DynamicTest> discountBlock() {
        return List.of(step("Sin ninguna atribución, el descuento del carrito es CERO", () -> {
            Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                    Map.of("country", "ES", "items", List.of(line(productId, variantId, 2))));
            assertThat(r.body().get("discountCents").asInt()).isZero();
            assertThat(r.body().get("discountFormatted").asText()).isEqualTo("$0.00");
        }),

                step("El descuento de referido es del 10 % EXACTO, y exige que el afiliado esté APROBADO", () -> {
                    // Alta de afiliado: queda PENDIENTE hasta que un administrador la aprueba, así que un
                    // clic con su código todavía no atribuye nada. Se certifica ese paso intermedio antes
                    // de comprobar el descuento.
                    Reply signUp = call(HttpMethod.POST, "/api/me/affiliate/join", otherCustomerToken, null);
                    assertThat(signUp.status()).isEqualTo(200);
                    assertThat(signUp.body().get("status").asText()).as("recién solicitado no puede estar activo")
                            .isEqualTo("PENDING");
                    String codeText = signUp.body().get("codes").get(0).get("code").asText();
                    assertThat(codeText).isNotBlank();

                    Map<String, Object> earlyClick = new LinkedHashMap<>();
                    earlyClick.put("ref", codeText);
                    earlyClick.put("visitorToken", null);
                    assertThat(call(HttpMethod.POST, "/api/affiliate/track", null, earlyClick).body().get("attributed")
                            .asBoolean()).as("un afiliado sin aprobar no atribuye").isFalse();

                    UUID affiliateId = UUID.fromString(signUp.body().get("id").asText());
                    assertThat(call(HttpMethod.POST, "/api/admin/affiliates/" + affiliateId + "/status", tokenAdmin,
                            Map.of("status", "ACTIVE")).status()).isEqualTo(204);

                    Map<String, Object> click = new LinkedHashMap<>();
                    click.put("ref", codeText);
                    click.put("visitorToken", null);
                    Reply tracking = call(HttpMethod.POST, "/api/affiliate/track", null, click);
                    assertThat(tracking.status()).isEqualTo(200);
                    assertThat(tracking.body().get("attributed").asBoolean()).isTrue();
                    String visitor = tracking.body().get("visitorToken").asText();
                    visitorToken = visitor;

                    assertThat(call(HttpMethod.POST, "/api/me/affiliate/bind", customerToken,
                            Map.of("visitorToken", visitor)).status()).isEqualTo(204);

                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "ES", "items", List.of(line(productId, variantId, 2))));
                    // 10 % de 6.500 = 650 céntimos exactos.
                    assertThat(r.body().get("discountCents").asInt()).isEqualTo(650);
                    assertThat(r.body().get("discountFormatted").asText()).isEqualTo("$7.87");
                }),

                step("Un código de referido inexistente no atribuye nada", () -> {
                    Map<String, Object> click = new LinkedHashMap<>();
                    click.put("ref", "CODIGO-QUE-NO-EXISTE");
                    click.put("visitorToken", null);
                    Reply r = call(HttpMethod.POST, "/api/affiliate/track", null, click);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("attributed").asBoolean()).isFalse();
                }),

                step("Se retira la atribución para que el cupón compita en igualdad", () -> {
                    // El descuento de referido ya está certificado al céntimo. Se retira porque el cupón NO
                    // se suma al referido: compite con él y gana el mayor, y eso se certifica aparte.
                    jdbcTemplate.update(
                            "UPDATE affiliate_attribution SET referred_user_id = NULL" + " WHERE referred_user_id = ?",
                            customerId);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                            Map.of("country", "ES", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.body().get("discountCents").asInt()).isZero();
                }));
    }

    /* ── 8-bis. Cupones ─────────────────────────────────────────────────────────────────────────── */

    private List<DynamicTest> couponBlock() {
        return List.of(step("La tienda emite un cupón del 10 % para el recorrido", () -> {
            Reply r = call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin,
                    coupon("CERT10", new BigDecimal("10"), null));
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body().get("code").asText()).isEqualTo("CERT10");
            assertThat(r.body().get("usedCount").asInt()).isZero();
            assertThat(r.body().get("live").asBoolean()).isTrue();
        }),

                step("Con el cupón puesto, el carrito descuenta 7,87 $ EXACTOS y el total baja a 84,08 $", () -> {
                    // 10 % de 6.500 = 650 (truncado a la baja, a favor de la tienda).
                    // Base imponible = (6.500 − 650) + 849 de porte + 250 de despacho = 6.949 → IVA 21 % =
                    // 1.459,29 → 1.459. El despacho cobrado también grava (anexo de la Comisión, 6-oct-2026).
                    // Total = 5.850 + (849 + 250) + 1.459 = 8.408.
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken, Map.of("country", "ES",
                            "couponCode", "CERT10", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("couponCode").asText()).isEqualTo("CERT10");
                    assertThat(r.body().get("couponError").isNull()).isTrue();
                    assertThat(r.body().get("discountCents").asInt()).isEqualTo(650);
                    assertThat(r.body().get("discountFormatted").asText()).as("6,50 con su IVA").isEqualTo("$7.87");
                    assertThat(r.body().get("totalFormatted").asText()).isEqualTo("$84.08");
                    totalWithCouponCents = 8408L;
                }),

                step("El porcentaje se trunca a la BAJA: 3,33 % de 65,00 $ son 2,16 $ y no 2,17 $ (2,61 $ con IVA)",
                        () -> {
                            // 3,33 × 6.500 / 100 = 216,45 → el redondeo es DOWN, así que el cliente recibe 216.
                            assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin,
                                    coupon("CERTFRAC", new BigDecimal("3.33"), null)).status()).isEqualTo(200);
                            Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken, Map.of("country",
                                    "ES", "couponCode", "CERTFRAC", "items", List.of(line(productId, variantId, 2))));
                            assertThat(r.body().get("discountCents").asInt()).isEqualTo(216);
                            assertThat(r.body().get("discountFormatted").asText()).isEqualTo("$2.61");
                        }),

                step("Un cupón de importe fijo MAYOR que el carrito se topa en el MARGEN", () -> {
                    // Valor límite: 999,00 $ de descuento sobre 65,00 $ de producto. El tope ya no es
                    // el subtotal sino el MARGEN DE GANANCIA de la línea (27-sep-2026,
                    // OrderUseCaseImpl.cuponTopadoAlMargen): un cupón no puede llevarse lo que se paga
                    // al proveedor, solo lo que se gana encima.
                    //
                    // Con el 150 % de margen del recorrido, la ganancia por unidad es
                    // (25,00−10,00) + (5,00−2,00) + (2,50−1,00) = 19,50 $, o sea 39,00 por las dos.
                    // Antes el tope eran los 65,00 del subtotal y el producto salía gratis.
                    assertThat(
                            call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin, coupon("CERTMAX", null, 99900))
                                    .status())
                            .isEqualTo(200);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken, Map.of("country", "ES",
                            "couponCode", "CERTMAX", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.body().get("discountCents").asInt())
                            .as("el cupón se come la ganancia entera y ni un céntimo más").isEqualTo(3900);
                    // El producto ya NO sale gratis: quedan los 26,00 $ que se pagan al proveedor.
                    // 65,00 − 39,00 = 26,00 de subtotal, más 10,99 de porte y despacho, más el IVA del 21 %
                    // sobre todo lo cobrado (26,00 + 8,49 + 2,50 = 36,99 → 7,77). Total 26,00 + 10,99 + 7,77 =
                    // 44,76.
                    assertThat(r.body().get("totalFormatted").asText()).isEqualTo("$44.76");
                }),

                step("Un cupón que no existe no descuenta y lo dice sin romper el carrito", () -> {
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken, Map.of("country", "ES",
                            "couponCode", "NO-EXISTE-9999", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("couponCode").isNull()).isTrue();
                    assertThat(r.body().get("couponError").asText()).isEqualTo("Ese código no existe.");
                    assertThat(r.body().get("discountCents").asInt()).isZero();
                    assertThat(r.body().get("totalFormatted").asText()).as("el total es el de siempre")
                            .isEqualTo("$91.95");
                }),

                step("Un cupón CADUCADO se rechaza con su motivo", () -> {
                    Map<String, Object> expired = coupon("CERTVIEJO", new BigDecimal("50"), null);
                    expired.put("startsAt", Instant.now().minus(10, ChronoUnit.DAYS).toString());
                    expired.put("endsAt", Instant.now().minus(1, ChronoUnit.DAYS).toString());
                    assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin, expired).status())
                            .isEqualTo(200);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken, Map.of("country", "ES",
                            "couponCode", "CERTVIEJO", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.body().get("couponError").asText()).isEqualTo("Ese cupón ha caducado.");
                    assertThat(r.body().get("discountCents").asInt()).isZero();
                }),

                step("Un cupón que aún NO ha empezado tampoco vale", () -> {
                    Map<String, Object> future = coupon("CERTFUTURO", new BigDecimal("50"), null);
                    future.put("startsAt", Instant.now().plus(1, ChronoUnit.DAYS).toString());
                    future.put("endsAt", Instant.now().plus(10, ChronoUnit.DAYS).toString());
                    assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin, future).status())
                            .isEqualTo(200);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken, Map.of("country", "ES",
                            "couponCode", "CERTFUTURO", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.body().get("couponError").asText()).isEqualTo("Ese cupón todavía no ha empezado.");
                }),

                step("Un cupón AGOTADO se rechaza con su motivo", () -> {
                    // Valor límite del contador: con cero usos permitidos ya está agotado en el uso cero.
                    Map<String, Object> soldOut = coupon("CERTAGOTADO", new BigDecimal("50"), null);
                    soldOut.put("maxUses", 0);
                    assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin, soldOut).status())
                            .isEqualTo(200);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken, Map.of("country", "ES",
                            "couponCode", "CERTAGOTADO", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.body().get("couponError").asText()).isEqualTo("Ese cupón se ha agotado.");
                }),

                step("Un cupón con pedido mínimo por encima del carrito no se puede usar", () -> {
                    // El mínimo se compara con lo que ve el comprador. Borde exacto: 7.865 y mínimo 7.866 → falta un céntimo.
                    Map<String, Object> minimum = coupon("CERTMINIMO", new BigDecimal("50"), null);
                    minimum.put("minOrderCents", SHOWN_CART_CENTS + 1);
                    assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin, minimum).status())
                            .isEqualTo(200);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken, Map.of("country", "ES",
                            "couponCode", "CERTMINIMO", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.body().get("couponError").asText()).startsWith("Ese cupón necesita un pedido");
                    assertThat(r.body().get("discountCents").asInt()).isZero();
                }),

                step("Con el mínimo EXACTAMENTE igual al carrito, el cupón sí entra", () -> {
                    // El otro lado del borde: 7.865 no es menor que 7.865, así que la condición no salta.
                    Map<String, Object> exact = coupon("CERTJUSTO", new BigDecimal("50"), null);
                    exact.put("minOrderCents", SHOWN_CART_CENTS);
                    assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin, exact).status())
                            .isEqualTo(200);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken, Map.of("country", "ES",
                            "couponCode", "CERTJUSTO", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.body().get("couponError").isNull()).isTrue();
                    assertThat(r.body().get("discountCents").asInt()).isEqualTo(UNIT_CENTS);
                }),

                step("Un cupón NOMINATIVO de otra cuenta no se lo puede poner", () -> {
                    Map<String, Object> someoneElses = coupon("CERTAJENO", new BigDecimal("50"), null);
                    someoneElses.put("userId", otherCustomerId.toString());
                    assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin, someoneElses).status())
                            .isEqualTo(200);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken, Map.of("country", "ES",
                            "couponCode", "CERTAJENO", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.body().get("couponError").asText())
                            .isEqualTo("Ese cupón no está disponible para tu cuenta.");
                    assertThat(r.body().get("discountCents").asInt()).isZero();
                }),

                step("El cupón NO se suma al descuento de referido: gana el mayor de los dos", () -> {
                    // Se devuelve la atribución de referido (10 % = 650) y se prueba un cupón del 5 %
                    // (325). Como 325 no supera a 650, el cupón se descarta entero y el descuento sigue
                    // siendo 650: nunca 975.
                    jdbcTemplate.update(
                            "UPDATE affiliate_attribution SET referred_user_id = ?" + " WHERE visitor_token = ?",
                            customerId, visitorToken);
                    assertThat(call(HttpMethod.POST, "/api/admin/promotions", tokenAdmin,
                            coupon("CERTPEOR", new BigDecimal("5"), null)).status()).isEqualTo(200);
                    Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken, Map.of("country", "ES",
                            "couponCode", "CERTPEOR", "items", List.of(line(productId, variantId, 2))));
                    assertThat(r.body().get("discountCents").asInt())
                            .as("ni 975 (suma) ni 325 (cupón): manda el mejor de los dos").isEqualTo(650);
                    assertThat(r.body().get("couponError").asText())
                            .isEqualTo("Ya tienes un descuento mejor aplicado.");
                    jdbcTemplate.update(
                            "UPDATE affiliate_attribution SET referred_user_id = NULL" + " WHERE referred_user_id = ?",
                            customerId);
                }),

                step("Un código de cupón más largo de lo permitido se rechaza por validación",
                        () -> assertThat(call(HttpMethod.POST, "/api/me/orders/checkout", customerToken,
                                checkout(1, "WALLET", "X".repeat(41))).status()).isEqualTo(400)));
    }

    /* ── 9. Vista previa del checkout y pago con el monedero ────────────────────────────────────── */

    private List<DynamicTest> previewAndPaymentBlock() {
        return List.of(step("Guarda su dirección de envío", () -> {
            Reply r = call(HttpMethod.POST, "/api/me/addresses", customerToken,
                    Map.of("fullName", "Ada Lovelace", "line1", "Calle Mayor 1", "city", "Madrid", "postalCode",
                            "28001", "country", "ES", "phone", "+34600000001", "isDefault", true));
            assertThat(r.status()).isEqualTo(201);
            addressId = UUID.fromString(r.body().get("id").asText());
        }),

                step("Una dirección sin ciudad se rechaza por validación",
                        () -> assertThat(call(HttpMethod.POST, "/api/me/addresses", customerToken,
                                Map.of("fullName", "Ada", "line1", "Calle Mayor 1", "country", "ES")).status())
                                .isEqualTo(400)),

                step("La vista previa del checkout cuadra al céntimo: 78,65 + 13,30 = 91,95 $, con el IVA dentro",
                        () -> {
                            Reply r = call(HttpMethod.POST, "/api/shipping/quote", customerToken,
                                    Map.of("country", "ES", "items", List.of(line(productId, variantId, 2))));
                            assertThat(r.status()).isEqualTo(200);
                            // Base imponible = 6.500 + 849 de porte + 250 de despacho = 7.599: el despacho cobrado al
                            // comprador es contraprestación y grava (anexo de la Comisión, 6-oct-2026).
                            // Impuesto = 7.599 × 2.100 / 10.000 = 1.595,79 → 1.596 al céntimo más cercano.
                            int taxableBase = UNIT_CENTS * 2 + BASE_SHIPPING_CENTS + SHIPPING_PER_KG_CENTS
                                    + CLEARANCE_ES_CENTS;
                            assertThat(taxableBase).isEqualTo(7599);
                            int tax = Math.round(taxableBase * IVA_ES_BPS / 10000.0f);
                            assertThat(tax).isEqualTo(1596);
                            orderTotalCents = (long) UNIT_CENTS * 2 + BASE_SHIPPING_CENTS + SHIPPING_PER_KG_CENTS
                                    + CLEARANCE_ES_CENTS + tax;
                            assertThat(orderTotalCents).isEqualTo(9195L);

                            assertThat(r.body().get("subtotalFormatted").asText()).isEqualTo("$78.65");
                            assertThat(r.body().get("shippingFormatted").asText()).isEqualTo("$13.30");
                            assertThat(r.body().get("totalFormatted").asText()).as("lo que se enseña antes de pagar")
                                    .isEqualTo("$91.95");
                        }),

                step("Sin monedero, pagar con saldo se rechaza y NO deja ningún pedido", () -> {
                    Reply r = call(HttpMethod.POST, "/api/me/orders/checkout", customerToken, checkout(2, "WALLET"));
                    assertThat(r.status()).isEqualTo(404);
                    assertThat(integerInDb("SELECT count(*) FROM customer_order WHERE user_id = ?", customerId))
                            .as("un pago fallido no puede dejar pedidos sueltos").isZero();
                }),

                step("Con un céntimo MENOS del total, el pago se rechaza por saldo insuficiente", () -> {
                    // El borde exacto de la comparación: 8.052 no llega, 8.053 sí.
                    createWallet(orderTotalCents - 1);
                    Reply r = call(HttpMethod.POST, "/api/me/orders/checkout", customerToken, checkout(2, "WALLET"));
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(r.body().get("code").asText()).isEqualTo("WALLET_INSUFFICIENT_BALANCE");
                    assertThat(balance()).as("el saldo no se toca en un pago rechazado").isEqualTo(orderTotalCents - 1);
                    assertThat(integerInDb("SELECT count(*) FROM customer_order WHERE user_id = ?", customerId))
                            .isZero();
                }),

                step("Con el importe EXACTO del pedido, el pago sí entra y deja el saldo a cero", () -> {
                    jdbcTemplate.update("UPDATE wallet SET balance_usd_cents = ? WHERE user_id = ?", orderTotalCents,
                            customerId);
                    Reply r = call(HttpMethod.POST, "/api/me/orders/checkout", customerToken, checkout(2, "WALLET"));
                    assertThat(r.status()).isEqualTo(201);
                    assertThat(balance()).as("pagar el importe justo deja el monedero a cero").isZero();
                    // Ese pedido era solo para probar el borde: se descarta devolviendo el importe.
                    call(HttpMethod.POST, "/api/me/orders/" + r.body().get("id").asText() + "/cancel", customerToken,
                            null);
                    assertThat(balance()).isEqualTo(orderTotalCents);
                }),

                step("Pedir CERO unidades se rechaza por validación", () -> {
                    Reply r = call(HttpMethod.POST, "/api/me/orders/checkout", customerToken, checkout(0, "WALLET"));
                    assertThat(r.status()).isEqualTo(400);
                    assertThat(r.body().get("code").asText()).isEqualTo("VE001");
                }),

                step("Pedir una unidad por encima del tope (100.001) se rechaza por validación",
                        () -> assertThat(call(HttpMethod.POST, "/api/me/orders/checkout", customerToken,
                                checkout(100_001, "WALLET")).status()).isEqualTo(400)),

                step("Un carrito SIN líneas se rechaza por validación", () -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("shippingAddressId", addressId.toString());
                    body.put("items", List.of());
                    body.put("paymentMethod", "WALLET");
                    assertThat(call(HttpMethod.POST, "/api/me/orders/checkout", customerToken, body).status())
                            .isEqualTo(400);
                }),

                step("Comprar con la dirección de OTRO cliente responde 404, nunca 403", () -> {
                    // Un 403 confirmaría al atacante que esa dirección existe; el 404 no dice nada.
                    Reply foreign = call(HttpMethod.POST, "/api/me/addresses", otherCustomerToken, Map.of("fullName",
                            "Otro", "line1", "Gran Via 2", "city", "Madrid", "postalCode", "28013", "country", "ES"));
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("shippingAddressId", foreign.body().get("id").asText());
                    body.put("items", List.of(line(productId, variantId, 1)));
                    body.put("paymentMethod", "WALLET");
                    assertThat(call(HttpMethod.POST, "/api/me/orders/checkout", customerToken, body).status())
                            .isEqualTo(404);
                }),

                step("Paga el pedido bueno CON el cupón: 84,08 $ EXACTOS", () -> {
                    jdbcTemplate.update("UPDATE wallet SET balance_usd_cents = ? WHERE user_id = ?", INITIAL_BALANCE,
                            customerId);
                    Reply r = call(HttpMethod.POST, "/api/me/orders/checkout", customerToken,
                            checkout(2, "WALLET", "CERT10"), "cert-recorrido-001");
                    assertThat(r.status()).isEqualTo(201);
                    orderId = UUID.fromString(r.body().get("id").asText());
                    assertThat(r.body().get("status").asText()).isEqualTo("PAID");
                    exactAmount("subtotal del pedido", r.body().get("subtotal"), "78.65");
                    exactAmount("descuento del cupón", r.body().get("discount"), "7.87");
                    // 10,99 se cotizan, pero el pedido los guarda partidos: 8,49 de porte y 2,50 de
                    // despacho. Un tributo que se recauda para la aduana no puede figurar como transporte.
                    exactAmount("envío del pedido", r.body().get("shipping"), "10.27");
                    exactAmount("arancel del pedido", r.body().get("customsDuty"), "3.03");
                    exactAmount("impuesto aparte: ninguno, va dentro", r.body().get("tax"), "0.00");
                    assertThat(integerInDb("SELECT tax_cents FROM customer_order WHERE id = ?", orderId))
                            .as("el pedido guarda cuánto es").isEqualTo(1459);
                    exactAmount("TOTAL del pedido", r.body().get("total"), "84.08");
                    assertThat(r.body().get("totalFormatted").asText())
                            .as("lo cobrado es EXACTAMENTE lo que enseñó la vista previa").isEqualTo("$84.08");
                }),

                step("El monedero queda en 115,92 $: ni un céntimo de más ni de menos", () ->
                // 20.000 − 8.408 = 11.592. Comprobado contra el saldo REAL, no contra la respuesta.
                assertThat(balance()).isEqualTo(INITIAL_BALANCE - totalWithCouponCents)),

                step("El cupón queda CANJEADO: un uso contado y su apunte de canje", () -> {
                    assertThat(integerInDb("SELECT used_count FROM promotion WHERE code = ?", "CERT10")).isEqualTo(1);
                    Map<String, Object> redemption = jdbcTemplate
                            .queryForMap("SELECT r.user_id, r.order_id, r.amount_cents FROM promotion_redemption r"
                                    + " JOIN promotion p ON p.id = r.promotion_id WHERE p.code = ?", "CERT10");
                    assertThat(redemption.get("user_id")).hasToString(customerId.toString());
                    assertThat(redemption.get("order_id")).hasToString(orderId.toString());
                    assertThat(((Number) redemption.get("amount_cents")).intValue())
                            .as("se anota el descuento realmente aplicado").isEqualTo(650);
                }),

                step("El apunte del monedero registra el cargo exacto y su saldo posterior", () -> {
                    Map<String, Object> ledgerEntry = jdbcTemplate.queryForMap(
                            "SELECT t.kind, t.amount_usd_cents, t.balance_after_cents FROM wallet_transaction t"
                                    + " JOIN wallet w ON w.id = t.wallet_id WHERE w.user_id = ?"
                                    + " ORDER BY t.created_at DESC LIMIT 1",
                            customerId);
                    assertThat(ledgerEntry.get("kind")).isEqualTo("PAYMENT");
                    assertThat(((Number) ledgerEntry.get("amount_usd_cents")).longValue())
                            .isEqualTo(-totalWithCouponCents);
                    assertThat(((Number) ledgerEntry.get("balance_after_cents")).longValue())
                            .isEqualTo(INITIAL_BALANCE - totalWithCouponCents);
                }),

                step("Repetir el checkout con la MISMA clave devuelve el pedido original y no vuelve a cobrar", () -> {
                    // Es la protección contra el doble clic y contra el reintento del navegador: la
                    // misma clave tiene que devolver EL MISMO pedido, sin crear otro ni tocar el saldo.
                    long before = balance();
                    Reply r = call(HttpMethod.POST, "/api/me/orders/checkout", customerToken,
                            checkout(2, "WALLET", "CERT10"), "cert-recorrido-001");
                    assertThat(r.status()).isEqualTo(201);
                    assertThat(r.body().get("id").asText()).as("mismo pedido, no uno nuevo")
                            .isEqualTo(orderId.toString());
                    assertThat(balance()).as("no se cobra dos veces").isEqualTo(before);
                    assertThat(integerInDb(
                            "SELECT count(*) FROM customer_order WHERE user_id = ?" + " AND status = 'PAID'",
                            customerId)).as("y no aparece un segundo pedido pagado").isEqualTo(1);
                    assertThat(integerInDb("SELECT used_count FROM promotion WHERE code = ?", "CERT10"))
                            .as("ni el cupón se canjea dos veces").isEqualTo(1);
                }));
    }

    /* ── 10. El pedido: consulta, factura y seguimiento ─────────────────────────────────────────── */

    private List<DynamicTest> orderBlock() {
        return List.of(step("Su lista de pedidos muestra el pedido recién pagado, y uno solo está PAGADO", () -> {
            // En la lista conviven el pedido bueno y el que se usó para probar el borde del saldo,
            // que quedó CANCELADO. Lo que se certifica es que hay exactamente UN pedido pagado y
            // que sus importes son los del cobro.
            Reply r = call(HttpMethod.GET, "/api/me/orders", customerToken, null);
            assertThat(r.status()).isEqualTo(200);
            List<JsonNode> paidOnes = new ArrayList<>();
            r.body().forEach(n -> {
                if ("PAID".equals(n.get("status").asText())) {
                    paidOnes.add(n);
                }
            });
            assertThat(paidOnes).hasSize(1);
            JsonNode row = paidOnes.get(0);
            assertThat(row.get("id").asText()).isEqualTo(orderId.toString());
            assertThat(row.get("totalCents").asLong()).isEqualTo(totalWithCouponCents);
            assertThat(row.get("totalFormatted").asText()).isEqualTo("$84.08");
        }),

                step("El detalle del pedido conserva la dirección y la línea comprada", () -> {
                    Reply r = call(HttpMethod.GET, "/api/me/orders/" + orderId + "?lang=es", customerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("shippingAddress").get("city").asText()).isEqualTo("Madrid");
                    assertThat(r.body().get("shippingAddress").get("country").asText()).isEqualTo("ES");
                    assertThat(r.body().get("items")).hasSize(1);
                    JsonNode line = r.body().get("items").get(0);
                    assertThat(line.get("quantity").asInt()).isEqualTo(2);
                    exactAmount("precio unitario congelado", line.get("unitPrice"), "39.33");
                    exactAmount("total de la línea", line.get("lineTotal"), "78.65");
                    assertThat(line.get("productTitle").asText()).isEqualTo("Camiseta de certificación");
                }),

                step("El pedido de otro cliente responde 404 (no se filtra su existencia)",
                        () -> assertThat(
                                call(HttpMethod.GET, "/api/me/orders/" + orderId, otherCustomerToken, null).status())
                                .isEqualTo(404)),

                step("Un pedido inexistente también responde 404", () -> assertThat(
                        call(HttpMethod.GET, "/api/me/orders/" + UUID.randomUUID(), customerToken, null).status())
                        .isEqualTo(404)),

                step("Descarga su factura en PDF", () -> {
                    EntityExchangeResult<byte[]> r = client.get().uri("/api/me/orders/" + orderId + "/invoice.pdf")
                            .header("X-Forwarded-For", OWN_IP).header(HttpHeaders.AUTHORIZATION, bearer(customerToken))
                            .exchange().expectBody().returnResult();
                    assertThat(r.getStatus().value()).isEqualTo(200);
                    assertThat(r.getResponseHeaders().getContentType().toString()).startsWith("application/pdf");
                    byte[] pdf = r.getResponseBody();
                    assertThat(pdf).isNotEmpty();
                    // Un PDF de verdad empieza por la cabecera %PDF: se comprueba el contenido, no el 200.
                    assertThat(new String(pdf, 0, 4, StandardCharsets.ISO_8859_1)).isEqualTo("%PDF");
                }),

                step("La factura de otro cliente no se descarga",
                        () -> assertThat(client.get().uri("/api/me/orders/" + orderId + "/invoice.pdf")
                                .header("X-Forwarded-For", OWN_IP)
                                .header(HttpHeaders.AUTHORIZATION, bearer(otherCustomerToken)).exchange().expectBody()
                                .returnResult().getStatus().value()).isEqualTo(404)),

                step("Consulta el seguimiento del envío antes de que exista guía", () -> {
                    Reply r = call(HttpMethod.GET, "/api/me/orders/" + orderId + "/tracking", customerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("status").asText()).isEqualTo("PAID");
                    assertThat(r.body().get("trackingNumber").isNull())
                            .as("aún no se ha enviado: no puede haber número de seguimiento").isTrue();
                }),

                step("El seguimiento del pedido de otro cliente responde 404", () -> assertThat(
                        call(HttpMethod.GET, "/api/me/orders/" + orderId + "/tracking", otherCustomerToken, null)
                                .status())
                        .isEqualTo(404)));
    }

    /* ── 11. Cancelación y devolución del saldo ─────────────────────────────────────────────────── */

    private List<DynamicTest> cancellationAndRefundBlock() {
        return List.of(step("Cancela el pedido y elige que le devuelvan el dinero al monedero", () -> {
            Reply r = call(HttpMethod.POST, "/api/me/orders/" + orderId + "/cancel", customerToken, null);
            assertThat(r.status()).isEqualTo(200);
            assertThat(r.body().get("status").asText()).isEqualTo("CANCELLED");
            assertThat(r.body().get("cancelledAt").isNull()).isFalse();
        }),

                step("El saldo vuelve EXACTAMENTE a los 200,00 $ de partida", () ->
                // 11.947 + 8.053 = 20.000. La devolución es del total, ni un céntimo más.
                assertThat(balance()).isEqualTo(INITIAL_BALANCE)),

                step("El apunte de la devolución es por el importe exacto del pedido", () -> {
                    Map<String, Object> ledgerEntry = jdbcTemplate
                            .queryForMap("SELECT t.kind, t.amount_usd_cents FROM wallet_transaction t"
                                    + " JOIN wallet w ON w.id = t.wallet_id WHERE w.user_id = ?"
                                    + " ORDER BY t.created_at DESC LIMIT 1", customerId);
                    assertThat(ledgerEntry.get("kind")).isEqualTo("DEPOSIT");
                    assertThat(((Number) ledgerEntry.get("amount_usd_cents")).longValue())
                            .isEqualTo(totalWithCouponCents);
                }),

                step("Cancelar un pedido YA cancelado se rechaza y no devuelve dinero otra vez", () -> {
                    long before = balance();
                    Reply r = call(HttpMethod.POST, "/api/me/orders/" + orderId + "/cancel", customerToken, null);
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(r.body().get("code").asText()).isEqualTo("ORDER_NOT_CANCELLABLE");
                    assertThat(balance()).as("un estado imposible no puede pagar dos veces").isEqualTo(before);
                }),

                step("Cancelar el pedido de otro cliente responde 404",
                        () -> assertThat(
                                call(HttpMethod.POST, "/api/me/orders/" + orderId + "/cancel", otherCustomerToken, null)
                                        .status())
                                .isEqualTo(404)),

                step("El pedido cancelado sigue siendo consultable y facturable", () -> {
                    Reply r = call(HttpMethod.GET, "/api/me/orders/" + orderId + "?lang=es", customerToken, null);
                    assertThat(r.status()).isEqualTo(200);
                    assertThat(r.body().get("status").asText()).isEqualTo("CANCELLED");
                    exactAmount("el importe cancelado no se reescribe", r.body().get("total"), "84.08");
                }));
    }

    /* ── 12. Baja de la cuenta ──────────────────────────────────────────────────────────────────── */

    private List<DynamicTest> accountDeletionBlock() {
        return List.of(step("Pide la baja y recibe un código de confirmación de seis dígitos", () -> {
            // 202: la baja se ACEPTA y queda pendiente de que el usuario confirme con el código.
            assertThat(call(HttpMethod.POST, "/api/me/delete/request", customerToken, null).status()).isEqualTo(202);
            deletionCode = lastCodeByEmail();
            // En la base solo queda su huella: quien lea la tabla no puede dar de baja a nadie.
            assertThat(textInDb("SELECT deletion_code FROM users WHERE id = ?", customerId)).hasSize(64)
                    .doesNotContain(deletionCode);
        }),

                step("Confirmar la baja con un código equivocado no da de baja la cuenta", () -> {
                    String bad = deletionCode.equals("000000") ? "111111" : "000000";
                    Reply r = call(HttpMethod.POST, "/api/me/delete/confirm", customerToken, Map.of("code", bad));
                    assertThat(r.status()).isEqualTo(422);
                    assertThat(r.body().get("code").asText()).isEqualTo("DELETION_CODE_INVALID");
                    assertThat(booleanInDb("SELECT active FROM users WHERE id = ?", customerId)).isTrue();
                }),

                step("Con el código correcto la cuenta se da de baja SIN borrar la fila", () -> {
                    assertThat(
                            call(HttpMethod.POST, "/api/me/delete/confirm", customerToken, Map.of("code", deletionCode))
                                    .status())
                            .isEqualTo(204);
                    // Borrado LÓGICO: la fila sigue ahí (el histórico de pedidos y facturas depende de ella).
                    assertThat(integerInDb("SELECT count(*) FROM users WHERE id = ?", customerId)).isEqualTo(1);
                    assertThat(booleanInDb("SELECT active FROM users WHERE id = ?", customerId)).isFalse();
                    assertThat(textInDb("SELECT deleted_at::text FROM users WHERE id = ?", customerId))
                            .as("queda marcada la fecha de baja").isNotNull();
                    assertThat(textInDb("SELECT deletion_code FROM users WHERE id = ?", customerId))
                            .as("el código se consume").isNull();
                }),

                step("Tras la baja ya no puede volver a entrar con su contraseña",
                        () -> assertThat(call(HttpMethod.POST, "/api/auth/login", null,
                                Map.of("email", customerEmail, "password", PASSWORD)).status()).isEqualTo(401)),

                step("Tras la baja, su token queda REVOCADO: ya no sirve para nada", () -> {
                    // La baja cierra las sesiones abiertas; el token que tenía en la mano deja de valer,
                    // que es lo que impide seguir operando con una cuenta dada de baja.
                    assertThat(call(HttpMethod.POST, "/api/me/delete/confirm", customerToken, Map.of("code", "000000"))
                            .status()).isEqualTo(401);
                    assertThat(call(HttpMethod.GET, "/api/me/orders", customerToken, null).status()).isEqualTo(401);
                }));
    }

    /* ══════════════════════════════════════════════════════════════════════════════════════════════
     *  CASOS QUE NO SE PUEDEN EJECUTAR EN ESTA APLICACIÓN (no se omiten: se declaran y se explican)
     * ══════════════════════════════════════════════════════════════════════════════════════════════ */

    @Test
    @Disabled("No hay petición de reembolso por parte del cliente: el reembolso es una operación de"
            + " administración (POST /api/admin/orders/{id}/refund) y el contrato del cliente"
            + " (MeOrderApi) solo expone checkout, listado, detalle y cancelación. Lo autoservicio es la"
            + " cancelación con devolución, certificada en el recorrido; el reembolso del administrador se"
            + " certifica en AdminJourneyIT.")
    @DisplayName("El cliente solicita el reembolso de un pedido ya enviado")
    void refundRequestByTheCustomer() {
        // Sin implementación que ejercitar.
    }

    @Test
    @Disabled("El pago con tarjeta/PayPal/USDT no se puede recorrer de extremo a extremo aquí: deja el"
            + " pedido en PENDING y exige completar el cobro en la pasarela externa"
            + " (/api/me/orders/{id}/payment-intent), que en la certificación está apagada"
            + " (nexadrop.stripe.enabled=false y sin credenciales). El pago con monedero, que es el que"
            + " mueve dinero real de la plataforma, sí queda certificado al céntimo.")
    @DisplayName("Pagar el pedido con tarjeta y volver de la pasarela")
    void paymentWithExternalGateway() {
        // Sin implementación que ejercitar.
    }

    /* ══════════════════════════════════════════════════════════════════════════════════════════════
     *  PREPARACIÓN DEL ESCENARIO (la tienda ya existe cuando el cliente llega)
     * ══════════════════════════════════════════════════════════════════════════════════════════════ */

    /**
     * Deja la tienda montada con números elegidos para que la aritmética sea comprobable a mano.
     *
     * <p>{@code BaseIntegration} vacía TODAS las tablas antes de cada test, incluidas las que siembran
     * las migraciones (divisas, zonas de envío, impuestos). Por eso aquí se siembra todo explícitamente:
     * lo que no se siembre, no existe. Las cachés en memoria (Caffeine del catálogo, la de divisas y la
     * de reglas de margen) sobreviven al vaciado, así que se vacían o se refrescan por la vía del
     * administrador, que es la que las invalida de verdad.
     */
    private void prepareStore() {
        tokenAdmin = jwt.userToken("ADMIN");
        clearCaches();

        // Divisas. La tasa es "unidades por dólar": 8 CNY = 1 USD hace que 80 CNY sean 10 USD exactos.
        insertCurrency("USD", "Dólar", "$", "en-US", "1.00000000");
        insertCurrency("CNY", "Yuan", "¥", "zh-CN", "8.00000000");
        // El PUT del administrador es lo que refresca la caché de divisas del servicio de conversión.
        assertThat(call(HttpMethod.PUT, "/api/admin/currency/USD", tokenAdmin, Map.of("rateVsUsd", 1, "active", true))
                .status()).isEqualTo(200);

        // Cobertura de envío: España y Estados Unidos abiertos, Japón cubierto pero DESACTIVADO.
        insertZone("ES", "España", "EU", BASE_SHIPPING_CENTS, SHIPPING_PER_KG_CENTS, 8, 18, true);
        insertZone("US", "Estados Unidos", "AM", 799, 450, 10, 20, true);
        insertZone("JP", "Japón", "AS", 999, 500, 12, 22, false);

        // Impuestos: 21 % nacional en España, 4 % nacional en Estados Unidos y 7,25 % en California.
        insertTax("ES", "IVA", IVA_ES_BPS);
        insertTax("US", "Sales tax", 400);
        jdbcTemplate.update(
                "INSERT INTO country_region (id, country_code, region_code, region_name, rate_bps,"
                        + " active, position, created_at, updated_at)"
                        + " VALUES (gen_random_uuid(), 'US', 'CA', 'California', ?, true, 0, now(), now())",
                CA_TAX_BPS);

        // Regla aduanera de España: 2,50 $ fijos de despacho DDP y umbral SIN configurar (0 = no evaluar).
        assertThat(call(HttpMethod.PUT, "/api/admin/customs-rules/ES", tokenAdmin,
                Map.of("taxMode", "DDP", "deMinimisAmount", 0, "deMinimisCurrency", "EUR", "overThresholdPolicy",
                        "SURCHARGE", "handlingFeeCents", CLEARANCE_ES_CENTS, "handlingPercentBps", 0,
                        "overThresholdSurchargeCents", 0, "dutyRateBps", 0, "active", true))
                .status()).isEqualTo(200);

        // Margen global del 150 %. Se crea por la API del administrador porque es la vía que invalida la
        // caché de reglas del servicio de márgenes; un INSERT directo la dejaría con la foto anterior.
        // Ajuste de MOQ en su valor de fábrica (activo, a la mitad). Es un estado CACHEADO en memoria que
        // sobrevive al vaciado de tablas, así que se fija explícitamente para que el precio no dependa de
        // lo que dejara otra clase de la misma ejecución. El producto del recorrido tiene MOQ 1 —no le
        // afecta—; la rebaja por MOQ se certifica al céntimo en AdminJourneyIT.
        assertThat(call(HttpMethod.PUT, "/api/admin/pricing/moq-rule", tokenAdmin,
                Map.of("enabled", true, "factorPercent", 50)).status()).isEqualTo(200);

        assertThat(
                call(HttpMethod.POST, "/api/admin/pricing/rules", tokenAdmin,
                        Map.of("scope", "GLOBAL", "marginType", "PERCENTAGE", "marginValue", 150, "active", true,
                                "position", 0, "description", "Certificación: margen global del escaparate"))
                        .status())
                .isEqualTo(201);

        // Categoría y producto.
        Reply category = call(HttpMethod.POST, "/api/admin/catalog/categories", tokenAdmin,
                Map.of("slug", CATEGORY_SLUG, "nameZh", "认证", "position", 0, "nameTranslations",
                        Map.of("es", "Certificación", "en", "Certification")));
        assertThat(category.status()).isEqualTo(200);

        Map<String, Object> product = new LinkedHashMap<>();
        product.put("categorySlug", CATEGORY_SLUG);
        // La importación exige proveedor: con el nombre lo crea al vuelo (y lo reutiliza si ya existe).
        product.put("supplierName", "Fábrica de certificación");
        product.put("titleEs", "Camiseta de certificación");
        product.put("titleEn", "Certification t-shirt");
        product.put("descriptionEs", "Camiseta de algodón usada por la certificación de extremo a extremo.");
        product.put("price", 80.0); // CNY
        product.put("shippingCny", 16.0); // 2,00 USD, se suman SIN margen
        product.put("ivaCny", 8.0); // 1,00 USD, se suman SIN margen
        product.put("moq", 1);
        // Una camiseta con su partida (prendas de punto): sin ella ningún canal la admite y no se cotiza.
        product.put("hsCode", "610910");
        product.put("packageWeightGrams", 500);
        product.put("imageUrls", List.of("https://cert.local/camiseta.jpg"));
        product.put("variantAxes", List.of(Map.of("name", "Color", "values", List.of("Rojo"))));
        product.put("variants", List.of(Map.of("sku", "CERT-ROJO", "optionValues", Map.of("Color", "Rojo"), "price",
                80.0, "stock", 25, "packageWeightGrams", 500)));
        Reply created = call(HttpMethod.POST, "/api/admin/catalog/products/create", tokenAdmin, product);
        assertThat(created.status()).as("alta del producto de certificación").isEqualTo(200);
        productId = UUID.fromString(created.body().asText());

        // El espejado de imágenes sube el fichero a S3/MinIO, que no existe en la certificación. El
        // escaparate solo lista productos con una imagen ya espejada (cdn_url no nulo), así que se
        // marca a mano: es preparación del escenario, no una comprobación.
        jdbcTemplate.update("UPDATE product_image SET cdn_url = source_url WHERE cdn_url IS NULL");

        Reply detail = call(HttpMethod.GET, "/api/admin/catalog/products/" + productId + "?lang=es", tokenAdmin, null);
        assertThat(detail.status()).isEqualTo(200);
        productSlug = detail.body().get("slug").asText();

        // Un segundo cliente, para los cruces de autorización. Se crea directamente en base de datos: el
        // alta pública está limitada a cinco por hora y por IP, y esa cuota es para el recorrido real.
        otherCustomerId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, email, password_hash, role, active, language, display_name,"
                        + " failed_login_count, created_at, updated_at)"
                        + " VALUES (?, ?, '$2a$10$notusedbecauseweminttokens0000000000000000000000000000', 'USER',"
                        + " true, 'es', 'Otro Cliente', 0, now(), now())",
                otherCustomerId, "cert-otro-" + otherCustomerId + "@example.com");
        otherCustomerToken = jwt.userToken(otherCustomerId, "cert-otro-" + otherCustomerId + "@example.com", "USER");

        clearCaches();
    }

    private void insertCurrency(String codeText, String name, String symbol, String locale, String rate) {
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active,"
                + " created_at, updated_at) VALUES (gen_random_uuid(), ?, ?, ?, ?, ?::numeric, true, now(), now())",
                codeText, name, symbol, locale, rate);
    }

    private void insertZone(String country, String name, String zone, int base, int perKg, int etaMin, int etaMax,
            boolean active) {
        jdbcTemplate.update(
                "INSERT INTO carrier_shipping_zone (id, carrier, country_code, country_name, zone, base_cents,"
                        + " per_kg_cents, eta_min_days, eta_max_days, enabled, created_at, updated_at)"
                        + " VALUES (gen_random_uuid(), 'YUNEXPRESS', ?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                country, name, zone, base, perKg, etaMin, etaMax, active);
    }

    /** Las dos unidades del recorrido con ese impuesto dentro, tal y como se escriben en dólares. */
    private static String shownWithTax(int bps) {
        BigDecimal shown = BigDecimal.valueOf(2L * UNIT_CENTS * (10_000 + bps)).movePointLeft(6);
        return "$" + shown.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private void insertTax(String country, String label, int bps) {
        jdbcTemplate.update("INSERT INTO country_tax_rate (id, country_code, label, rate_bps, active, created_at,"
                + " updated_at) VALUES (gen_random_uuid(), ?, ?, ?, true, now(), now())", country, label, bps);
    }

    private void createWallet(long balanceCents) {
        jdbcTemplate.update(
                "INSERT INTO wallet (id, user_id, balance_usd_cents, hold_usd_cents, currency_default,"
                        + " status, created_at, updated_at)"
                        + " VALUES (gen_random_uuid(), ?, ?, 0, 'USD', 'ACTIVE', now(), now())",
                customerId, balanceCents);
    }

    private long balance() {
        return jdbcTemplate.queryForObject("SELECT balance_usd_cents FROM wallet WHERE user_id = ?", Long.class,
                customerId);
    }

    // vaciarCaches() vive ahora en BaseIntegration: lo necesitaba TODA la suite, no solo estas clases.
    // Vaciar la base sin vaciar las cachés dejaba pasar estado de una clase de prueba a la siguiente.

    /* ══════════════════════════════════════════════════════════════════════════════════════════════
     *  UTILIDADES
     * ══════════════════════════════════════════════════════════════════════════════════════════════ */

    /** Status + cuerpo ya interpretado, que es lo único que necesitan los pasos. */
    private record Reply(int status, JsonNode body) {
    }

    /**
     * Envuelve un paso del recorrido. Si un paso anterior falló, los siguientes se OMITEN en vez de
     * arrastrar fallos derivados: el informe señala así el punto exacto donde se rompió la cadena.
     */
    private DynamicTest step(String name, Executable action) {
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
        return call(method, uri, token, body, null);
    }

    /** Igual que {@link #call}, pero declarando otra IP de origen (cubos del limitador separados). */
    private Reply callFrom(String ip, HttpMethod method, String uri, String token, Object body) {
        WebTestClient.RequestBodySpec request = client.method(method).uri(uri).header("X-Forwarded-For", ip);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, bearer(token));
        }
        WebTestClient.ResponseSpec reply = body == null
                ? request.exchange()
                : request.contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
        EntityExchangeResult<byte[]> result = reply.expectBody().returnResult();
        return new Reply(result.getStatus().value(), parse(result.getResponseBody()));
    }

    private Reply call(HttpMethod method, String uri, String token, Object body, String idempotencyKey) {
        WebTestClient.RequestBodySpec request = client.method(method).uri(uri).header("X-Forwarded-For", OWN_IP);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, bearer(token));
        }
        {
            // Clave SIEMPRE: los endpoints de dinero la exigen. Nueva por llamada salvo reenvío explícito.
            request.header("Idempotency-Key", idempotencyKey != null ? idempotencyKey : UUID.randomUUID().toString());
        }
        WebTestClient.ResponseSpec reply = body == null
                ? request.exchange()
                : request.contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
        EntityExchangeResult<byte[]> result = reply.expectBody().returnResult();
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

    /**
     * Comprueba un importe AL CÉNTIMO. Se compara el valor numérico con {@code compareTo} para que la
     * escala no enmascare una diferencia real (80.5 y 80.50 son el mismo dinero; 80.53 y 80.54 no).
     */
    private static void exactAmount(String concept, JsonNode node, String expected) {
        assertThat(node).as("%s: el importe no viene en la respuesta", concept).isNotNull();
        assertThat(node.isNull()).as("%s: el importe llega nulo", concept).isFalse();
        assertThat(new BigDecimal(node.asText())).as("%s", concept).usingComparator(BigDecimal::compareTo)
                .isEqualTo(new BigDecimal(expected));
    }

    private static Map<String, Object> line(UUID product, UUID variant, int quantity) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("productId", product.toString());
        line.put("variantId", variant == null ? null : variant.toString());
        line.put("quantity", quantity);
        return line;
    }

    private Map<String, Object> checkout(int quantity, String paymentMethod) {
        return checkout(quantity, paymentMethod, null);
    }

    private Map<String, Object> checkout(int quantity, String paymentMethod, String coupon) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("shippingAddressId", addressId == null ? null : addressId.toString());
        body.put("items", List.of(line(productId, variantId, quantity)));
        body.put("paymentMethod", paymentMethod);
        body.put("couponCode", coupon);
        return body;
    }

    /** Un cupón de administración: porcentaje O importe fijo, nunca los dos (lo rechaza el servidor). */
    private static Map<String, Object> coupon(String codeText, BigDecimal percentage, Integer amountCents) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "Certificación " + codeText);
        body.put("code", codeText);
        body.put("kind", "COUPON");
        body.put("scope", "ALL");
        body.put("percentOff", percentage);
        body.put("amountOffCents", amountCents);
        body.put("active", true);
        return body;
    }

    /** Una línea de la lista de guardados, con el precio del proveedor tal y como lo manda el front. */
    private Map<String, Object> savedLine(int quantity) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("productId", productId.toString());
        body.put("variantId", variantId.toString());
        body.put("slug", productSlug);
        body.put("title", "Camiseta de certificación");
        body.put("unitPriceSource", 80.0);
        body.put("sourceCurrency", "CNY");
        body.put("quantity", quantity);
        return body;
    }

    /** El código de 6 cifras del último correo al cliente. */
    private String lastCodeByEmail() {
        Matcher codeText = Pattern.compile(">\\s*(\\d{6})\\s*<")
                .matcher(textInDb(
                        "SELECT body_html FROM outbound_email WHERE to_address = ? ORDER BY created_at DESC LIMIT 1",
                        customerEmail));
        assertThat(codeText.find()).as("el correo lleva el código de 6 cifras").isTrue();
        return codeText.group(1);
    }

    private String textInDb(String sql, Object parameter) {
        return jdbcTemplate.queryForObject(sql, String.class, parameter);
    }

    private boolean booleanInDb(String sql, Object parameter) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(sql, Boolean.class, parameter));
    }

    private int integerInDb(String sql, Object parameter) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, parameter);
        return value == null ? 0 : value;
    }

    /* ── Generador de códigos de un solo uso (RFC 6238), para poder ejercitar el doble factor ───── */

    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    /**
     * Reproduce el mismo cálculo que la aplicación (HMAC-SHA1, seis dígitos, ventana de 30 s) para poder
     * presentar un código válido. Sin esto el alta del doble factor no se podría certificar de verdad.
     */
    /** Un código de 6 cifras distinto del bueno: gasta un intento de los 5, así que el bueno sigue valiendo. */
    private static String anotherCodeThan(String codeText) {
        return "000000".equals(codeText) ? "000001" : "000000";
    }

    private static String totp(String base32Secret, long seconds) {
        try {
            long counter = seconds / 30;
            byte[] data = new byte[8];
            for (int i = 7; i >= 0; i--) {
                data[i] = (byte) (counter & 0xFF);
                counter >>= 8;
            }
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(base32(base32Secret), "HmacSHA1"));
            byte[] hash = mac.doFinal(data);
            int offset = hash[hash.length - 1] & 0x0F;
            int codeText = ((hash[offset] & 0x7F) << 24) | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8) | (hash[offset + 3] & 0xFF);
            return String.format("%06d", codeText % 1_000_000);
        } catch (Exception e) {
            throw new IllegalStateException("no se pudo generar el código de un solo uso", e);
        }
    }

    private static byte[] base32(String text) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int bits = 0;
        int value = 0;
        for (char c : text.toUpperCase().toCharArray()) {
            int index = BASE32.indexOf(c);
            if (index < 0) {
                continue;
            }
            value = (value << 5) | index;
            bits += 5;
            if (bits >= 8) {
                output.write((value >> (bits - 8)) & 0xFF);
                bits -= 8;
            }
        }
        return output.toByteArray();
    }
}
