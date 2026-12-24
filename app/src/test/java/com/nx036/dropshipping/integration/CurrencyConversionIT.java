package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.orders.application.service.CheckoutPreviewService;
import com.nx036.dropshipping.orders.application.service.CheckoutTotalsService;
import com.nx036.dropshipping.orders.application.usecase.PaymentUseCase;
import com.nx036.dropshipping.orders.domain.enums.PaymentMethod;
import com.nx036.dropshipping.orders.domain.model.Payment;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Cambio de moneda e importes: conversión, formateo y coherencia extremo a extremo.
 *
 * <p><b>Por qué existe.</b> La norma del proyecto es que TODO el cálculo y el formateo de precios se
 * hace en el backend y el frontend solo pinta {@code displayFormatted}. Eso concentra el riesgo aquí:
 * si la conversión se desvía un céntimo, se desvía en el escaparate, en el carrito, en el resumen del
 * checkout, en el cobro y en la factura a la vez, y nadie lo ve hasta que un cliente reclama. Un
 * arancel cobrado de más sobrevivió semanas con la suite en verde porque los tests comprobaban «que
 * respondiera 200», no CUÁNTO. Por eso aquí cada importe se compara EXACTO, calculado a mano y al
 * céntimo, contra tasas sembradas por el propio test.
 *
 * <p><b>Cómo se hace predecible.</b> {@link BaseIntegration} vacía todas las tablas antes de cada
 * test, así que no queda ni una tasa ni una regla de margen de las semillas de Liquibase. El
 * {@code @BeforeEach} de esta clase siembra tasas «de laboratorio» (redondas a propósito: CNY=8,
 * EUR=0,92, JPY=150…) y una única regla GLOBAL del 100 %, de forma que todos los importes esperados
 * salen de una multiplicación que se puede hacer de cabeza. Las tasas NO son las reales del mercado y
 * no pretenden serlo: lo que se verifica es la aritmética, no la cotización.
 *
 * <p><b>Cachés.</b> Hay tres cachés en juego y las tres sobreviven al TRUNCATE porque viven en
 * memoria: la de {@link CurrencyRateService} (TTL 5 min), la de {@link MarginService} (TTL 5 min) y
 * las de Spring Cache (Caffeine). Se refrescan/invalidan en el {@code @BeforeEach}; sin eso los tests
 * leerían precios de la semilla de Liquibase y darían verde con números inventados.
 */
@DisplayName("Cambio de moneda: conversión exacta, formateo y coherencia de importes")
@Tag("currency")
@Tag("pricing")
@Tag("orders")
class CurrencyConversionIT extends BaseIntegration {

    /* ============================ Tasas de laboratorio (vs USD) ============================ */

    /** 1 USD = 0,92 EUR. Elegida redonda para que 20 USD → 18,40 € salga sin decimales sueltos. */
    private static final String EUR_RATE = "0.92000000";
    /** 1 USD = 150 JPY. El yen NO tiene céntimos: sirve para el caso de divisa sin decimales. */
    private static final String JPY_RATE = "150.00000000";
    /** 1 USD = 8 CNY. Es la moneda de compra del proveedor: divide exacto y el coste sale entero. */
    private static final String CNY_RATE = "8.00000000";
    /** 1 USD = 10 SEK. La corona sueca pinta el símbolo DETRÁS del número ("200,00 kr"). */
    private static final String SEK_RATE = "10.00000000";
    /** 1 USD = 3 MXN. Dividir por 3 produce decimales infinitos: es el caso de redondeo periódico. */
    private static final String MXN_RATE = "3.00000000";
    /** 1 USD = 0,33333333 PLN. Tasa con periodo en la otra dirección (multiplicar, no dividir). */
    private static final String PLN_RATE = "0.33333333";
    /** 1 USD = 0,80 GBP, pero la moneda se siembra DESACTIVADA (active = false). */
    private static final String GBP_RATE = "0.80000000";

    /**
     * Espacio duro (U+00A0). {@code NumberFormat} separa el número del símbolo con NBSP en es-ES,
     * sv-SE y pl-PL. Se escribe explícito en los literales esperados para que la comparación sea
     * EXACTA carácter a carácter y no «casi igual» con un espacio normal.
     */
    private static final String NBSP = " ";

    /** Símbolo del yen en ja-JP: es el YEN de ancho completo (U+FFE5), no el ¥ latino (U+00A5). */
    private static final String WIDE_YEN = "￥";

    private static final String CURRENCY_HEADER = "X-Currency";
    private static final String DETAIL = "/api/catalog/products/by-id/{id}";
    private static final String LISTING = "/api/catalog/products";
    private static final String CART = "/api/catalog/cart-quote";
    private static final String CHECKOUT = "/api/shipping/quote";

    /**
     * ObjectMapper propio con {@code USE_BIG_DECIMAL_FOR_FLOATS}: sin él Jackson convierte los números
     * del JSON a {@code double} y se pierde la escala (18.40 llegaría como 18.4), justo el detalle que
     * este test tiene que comprobar. Leyendo el cuerpo como texto y parseándolo aquí, el importe del
     * cable se compara tal cual viaja.
     */
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    @Autowired
    private CurrencyRateService currencyRateService;

    @Autowired
    private MarginService marginService;

    @Autowired
    private CheckoutTotalsService checkoutTotalsService;

    @Autowired
    private CheckoutPreviewService checkoutPreviewService;

    @Autowired
    private PaymentUseCase paymentUseCase;

    @Autowired
    private CacheManager cacheManager;

    /** Producto de referencia: 80 CNY de coste → 10 USD → margen 100 % → 20,00 USD de venta. */
    private Product reference;

    /** Identificadores de un producto sembrado y de su única variante activa. */
    private record Product(UUID id, UUID variantId) {
    }

    @BeforeEach
    void prepareCurrenciesCatalogAndCaches() {
        clearApplicationCaches();
        seedCurrencies();
        refreshCurrencyCache();
        seedGlobalMargin("100.0000");
        reference = seedProduct("producto-referencia", "REF-1", "80.0000", "0.0000", "0.0000");
    }

    @AfterEach
    void clearThreadCurrency() {
        // Los tests que llaman a los servicios directamente fijan la divisa en el ThreadLocal. Si no se
        // limpia, el siguiente test del mismo hilo hereda la divisa del anterior y «pasa» por accidente.
        CurrencyHolder.clear();
    }

    /* ==================================================================================== */
    /* 1. El mismo producto en distintas divisas                                            */
    /* ==================================================================================== */

    @Test
    @DisplayName("El mismo producto en distintas divisas se convierte EXACTO con la tasa vigente")
    void sameProductInSeveralCurrencies_convertsAtTheCurrentRate() {
        // 80 CNY / 8 = 10,00 USD de coste; margen global 100 % → 20,00 USD de venta (canónico).
        // El coste y el canónico solo se sirven al admin, de ahí la ficha con ese rol.
        JsonNode enUsd = adminProductSheet("USD");
        assertThat(enUsd.get("retailUsd").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(enUsd.get("costUsd").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(enUsd.get("displayPrice").decimalValue()).isEqualByComparingTo("20.00");

        // A partir de aquí SOLO cambia la tasa: el canónico en dólares no se mueve nunca.
        assertThat(productSheetInCurrency("EUR").get("displayPrice").decimalValue()).isEqualByComparingTo("18.40");
        assertThat(productSheetInCurrency("CNY").get("displayPrice").decimalValue()).isEqualByComparingTo("160.00");
        assertThat(productSheetInCurrency("SEK").get("displayPrice").decimalValue()).isEqualByComparingTo("200.00");
        assertThat(productSheetInCurrency("MXN").get("displayPrice").decimalValue()).isEqualByComparingTo("60.00");
        // 20 × 0,33333333 = 6,6666666 → un ÚNICO redondeo final a 2 decimales.
        assertThat(productSheetInCurrency("PLN").get("displayPrice").decimalValue()).isEqualByComparingTo("6.67");
        // El yen no tiene céntimos: 20 × 150 = 3000 exactos, sin parte decimal.
        assertThat(productSheetInCurrency("JPY").get("displayPrice").decimalValue()).isEqualByComparingTo("3000");

        // El canónico USD es el MISMO en todas: la divisa es presentación, no negocio.
        for (String currency : List.of("EUR", "CNY", "SEK", "MXN", "PLN", "JPY")) {
            assertThat(adminProductSheet(currency).get("retailUsd").decimalValue())
                    .as("retailUsd con X-Currency=%s", currency).isEqualByComparingTo("20.00");
        }
    }

    @Test
    @DisplayName("Cambiar de divisa no sirve un precio cacheado de la divisa anterior")
    void switchingCurrency_doesNotServeCachedPriceOfAnotherCurrency() {
        // La ficha se cachea (Caffeine). Si la clave no incluyera la divisa, el segundo visitante vería
        // el precio del primero: el euro pintado con el número del dólar.
        assertThat(productSheetInCurrency("USD").get("displayFormatted").asText()).isEqualTo("$20.00");
        assertThat(productSheetInCurrency("EUR").get("displayFormatted").asText()).isEqualTo("18,40" + NBSP + "€");
        assertThat(productSheetInCurrency("USD").get("displayFormatted").asText()).isEqualTo("$20.00");
    }

    /* ==================================================================================== */
    /* 2. displayFormatted coincide con el número                                           */
    /* ==================================================================================== */

    @Test
    @DisplayName("displayFormatted coincide con el número: símbolo, separadores y decimales del locale")
    void displayFormatted_matchesTheNumber() {
        // en-US: símbolo delante, coma de miles, punto decimal.
        assertThat(productSheetInCurrency("USD").get("displayFormatted").asText()).isEqualTo("$20.00");
        // es-ES: símbolo DETRÁS con espacio duro, punto de miles, coma decimal.
        assertThat(productSheetInCurrency("EUR").get("displayFormatted").asText()).isEqualTo("18,40" + NBSP + "€");
        // zh-CN: yuan con símbolo delante y punto decimal.
        assertThat(productSheetInCurrency("CNY").get("displayFormatted").asText()).isEqualTo("¥160.00");
        // sv-SE: "kr" DETRÁS del número, coma decimal.
        assertThat(productSheetInCurrency("SEK").get("displayFormatted").asText()).isEqualTo("200,00" + NBSP + "kr");
        // pl-PL: "zł" detrás; 6,67 es el único redondeo de 6,6666666.
        assertThat(productSheetInCurrency("PLN").get("displayFormatted").asText()).isEqualTo("6,67" + NBSP + "zł");
        // ja-JP: SIN decimales y con el yen de ancho completo.
        assertThat(productSheetInCurrency("JPY").get("displayFormatted").asText()).isEqualTo(WIDE_YEN + "3,000");

        // Y el símbolo suelto que expone la API es el de la BD, no uno inventado por el front.
        assertThat(productSheetInCurrency("EUR").get("displaySymbol").asText()).isEqualTo("€");
        assertThat(productSheetInCurrency("SEK").get("displaySymbol").asText()).isEqualTo("kr");
    }

    @Test
    @DisplayName("El texto formateado y el número son el MISMO importe (no se formatea otra cifra)")
    void formattedTextAndNumber_areTheSameAmount() {
        // La comprobación que faltaba cuando se coló el arancel: el string y el número podían divergir
        // sin que nadie lo notara, porque cada uno salía de una rama distinta del código.
        for (String currency : List.of("USD", "EUR", "CNY", "SEK", "MXN", "PLN", "JPY")) {
            JsonNode sheet = productSheetInCurrency(currency);
            BigDecimal number = sheet.get("displayPrice").decimalValue();
            String text = sheet.get("displayFormatted").asText();
            assertThat(text).as("displayFormatted en %s", currency)
                    .isEqualTo(currencyRateService.formatDisplay(number, currency));
        }
    }

    @Test
    @DisplayName("Los miles se agrupan según el locale también en importes grandes")
    void largeAmounts_groupThousandsByLocale() {
        // 8.000.000 CNY / 8 = 1.000.000 USD de coste → margen 100 % → 2.000.000 USD de venta.
        Product expensive = seedProduct("producto-caro", "CARO-1", "8000000.0000", "0.0000", "0.0000");

        JsonNode enUsd = productSheetInCurrency(expensive.id(), "USD");
        assertThat(enUsd.get("displayPrice").decimalValue()).isEqualByComparingTo("2000000.00");
        assertThat(enUsd.get("displayFormatted").asText()).isEqualTo("$2,000,000.00");

        JsonNode enEuros = productSheetInCurrency(expensive.id(), "EUR");
        assertThat(enEuros.get("displayPrice").decimalValue()).isEqualByComparingTo("1840000.00");
        assertThat(enEuros.get("displayFormatted").asText()).isEqualTo("1.840.000,00" + NBSP + "€");
    }

    /* ==================================================================================== */
    /* 3. Coherencia extremo a extremo                                                      */
    /* ==================================================================================== */

    @Test
    @DisplayName("Catálogo, ficha, carrito, vista previa del checkout y pedido dan EL MISMO importe")
    void endToEndConsistency_sameAmountAcrossTheWholeChain() {
        String expectedEur = "18,40" + NBSP + "€";
        // El mismo comprador recorre toda la cadena: el listado exige sesión (ver más abajo) y el
        // resumen del checkout y el pedido tienen que ser suyos para que los importes sean comparables.
        UUID comprador = UUID.randomUUID();

        // (1) Catálogo (listado). Exige producto ACTIVE con imagen espejada, que es lo que siembra el
        // fixture, y AUTENTICACIÓN: GET /api/catalog/products está detrás del muro anti-clonado, porque
        // es el endpoint que permite enumerar el catálogo entero (100 productos por llamada, con precio
        // y métricas de venta). Sin token responde 401, que es lo correcto; el que hacía falta corregir
        // era este test, que lo pedía como anónimo.
        JsonNode listing = json(get(LISTING, "EUR", comprador));
        JsonNode fila = searchInListing(listing, reference.id());
        assertThat(fila).as("el producto de referencia debe aparecer en el listado").isNotNull();
        assertThat(fila.get("displayPrice").decimalValue()).isEqualByComparingTo("18.40");
        assertThat(fila.get("displayFormatted").asText()).isEqualTo(expectedEur);

        // (2) Ficha de producto.
        JsonNode sheet = productSheetInCurrency("EUR");
        assertThat(sheet.get("displayPrice").decimalValue()).isEqualByComparingTo("18.40");
        assertThat(sheet.get("displayFormatted").asText()).isEqualTo(expectedEur);

        // (3) Carrito (re-cotización al precio actual).
        JsonNode cart = json(quoteCart("EUR", reference, 1));
        assertThat(cart.get("currency").asText()).isEqualTo("EUR");
        assertThat(cart.get("items").get(0).get("unit").decimalValue()).isEqualByComparingTo("18.40");
        assertThat(cart.get("items").get(0).get("unitFormatted").asText()).isEqualTo(expectedEur);
        assertThat(cart.get("subtotal").decimalValue()).isEqualByComparingTo("18.40");
        assertThat(cart.get("subtotalFormatted").asText()).isEqualTo(expectedEur);

        // (4) Vista previa del checkout. Sin zonas de envío ni IVA sembrados el destino sale "no
        // soportado": envío 0 e impuesto 0. Es deliberado — así el total del resumen ES el subtotal y
        // cualquier desviación de un céntimo sería del cambio de moneda, no del transporte.
        JsonNode preview = json(previewCheckout("EUR", comprador, reference, 1));
        assertThat(preview.get("totalFormatted").asText()).isEqualTo(expectedEur);
        assertThat(preview.get("taxRateBps").asInt()).isZero();

        // (5) Importe CANÓNICO que se cobra: 2.000 céntimos de dólar.
        CheckoutPreviewService.Preview canonical = inCurrency("EUR", () -> checkoutPreviewService.compute("ES", null,
                List.of(new CheckoutPreviewService.Line(reference.id(), reference.variantId(), 1)), comprador));
        assertThat(canonical.subtotalUsdCents()).isEqualTo(2000);
        assertThat(canonical.totalDisplay()).isEqualByComparingTo("18.40");

        // (6) Pedido ya cobrado por esos 2.000 céntimos: la ficha del cliente enseña el MISMO importe.
        UUID order = seedChargedOrder(comprador, 2000);
        JsonNode orderDetail = json(get("/api/me/orders/" + order, "EUR", comprador));
        assertThat(orderDetail.get("total").decimalValue()).isEqualByComparingTo("18.40");
        assertThat(orderDetail.get("totalFormatted").asText()).isEqualTo(expectedEur);
        assertThat(orderDetail.get("items").get(0).get("unitPrice").decimalValue()).isEqualByComparingTo("18.40");
    }

    @Test
    @DisplayName("La cadena completa también cuadra en yenes, que no tienen céntimos")
    void endToEndConsistency_inYen() {
        String expectedJpy = WIDE_YEN + "3,000";
        UUID comprador = UUID.randomUUID();

        assertThat(productSheetInCurrency("JPY").get("displayFormatted").asText()).isEqualTo(expectedJpy);

        JsonNode cart = json(quoteCart("JPY", reference, 1));
        assertThat(cart.get("subtotal").decimalValue()).isEqualByComparingTo("3000");
        assertThat(cart.get("subtotalFormatted").asText()).isEqualTo(expectedJpy);

        JsonNode preview = json(previewCheckout("JPY", comprador, reference, 1));
        assertThat(preview.get("totalFormatted").asText()).isEqualTo(expectedJpy);

        UUID order = seedChargedOrder(comprador, 2000);
        JsonNode orderDetail = json(get("/api/me/orders/" + order, "JPY", comprador));
        assertThat(orderDetail.get("total").decimalValue()).isEqualByComparingTo("3000");
        assertThat(orderDetail.get("totalFormatted").asText()).isEqualTo(expectedJpy);
    }

    @Test
    @DisplayName("El IVA y el envío del producto entran en el precio y el desglose es solo para el admin")
    void vatAndShipping_areIncludedInThePriceAndTheBreakdownIsAdminOnly() {
        // 80 CNY base + 4 CNY de IVA + 12 CNY de envío. El margen grava el desembolso COMPLETO:
        //   base   80/8 = 10,00 USD × 2 = 20,0000
        //   IVA     4/8 =  0,50 USD × 2 =  1,0000
        //   envío  12/8 =  1,50 USD × 2 =  3,0000
        //   canónico = 20,00 + 1,00 + 3,00 = 24,00 USD  →  24 × 0,92 = 22,08 €
        Product withExtras = seedProduct("producto-con-extras", "EXTRA-1", "80.0000", "4.0000", "12.0000");

        JsonNode forClient = productSheetInCurrency(withExtras.id(), "EUR");
        assertThat(forClient.get("displayPrice").decimalValue()).isEqualByComparingTo("22.08");
        assertThat(forClient.get("displayFormatted").asText()).isEqualTo("22,08" + NBSP + "€");
        assertThat(forClient.get("baseFormatted").isNull()).as("el desglose no es para el cliente").isTrue();
        assertThat(forClient.get("retailUsd").isNull()).as("el canónico tampoco").isTrue();

        // El admin ve el desglose en CINCO líneas desde el 27-sep-2026, y las cuatro primeras van SIN
        // margen: la base es lo que se paga al proveedor —10,00 $ = 9,20 €—, no lo que se cobra, y el
        // margen comercial salió a su propia línea. El total sigue siendo el mismo; lo que cambió es
        // que ahora se puede leer cuánto se gana sin restar a mano.
        JsonNode forAdmin = adminProductSheet(withExtras.id(), "EUR");
        assertThat(forAdmin.get("retailUsd").decimalValue()).isEqualByComparingTo("24.00");
        assertThat(forAdmin.get("baseFormatted").asText()).isEqualTo("9,20" + NBSP + "€");
        assertThat(forAdmin.get("margenInternoFormatted").asText()).isEqualTo("0,46" + NBSP + "€");
        assertThat(forAdmin.get("shippingFormatted").asText()).isEqualTo("1,38" + NBSP + "€");
    }

    /* ==================================================================================== */
    /* 4. Wallet: recarga en divisa activa y liquidación                                    */
    /* ==================================================================================== */

    @Test
    @DisplayName("Recarga con tarjeta en euros: se cobra EXACTAMENTE lo tecleado (EUR→EUR)")
    void cardTopUpInEuros_settlesInEurosWithoutLosingCents() {
        UUID user = seedUser("recarga-eur@nx036.local");

        Payment payment = paymentUseCase.initiateRecharge(user, PaymentMethod.CARD, null, "EUR",
                new BigDecimal("50.00"), UUID.randomUUID().toString(), null);

        // Se cobra lo que el cliente escribió, ni un céntimo más: no se reconvierte EUR→USD→EUR.
        assertThat(payment.getSettlementCurrency()).isEqualTo("EUR");
        assertThat(payment.getSettlementAmount()).isEqualByComparingTo("50.00");
        // El saldo se acredita en el USD canónico: 50 / 0,92 = 54,3478 → 5.435 céntimos.
        assertThat(payment.getAmountUsdCents()).isEqualTo(5435L);
    }

    @Test
    @DisplayName("Recarga con tarjeta en dólares: liquida en dólares por el mismo importe (USD→USD)")
    void cardTopUpInDollars_settlesInDollars() {
        UUID user = seedUser("recarga-usd@nx036.local");

        Payment payment = paymentUseCase.initiateRecharge(user, PaymentMethod.CARD, null, "USD",
                new BigDecimal("50.00"), UUID.randomUUID().toString(), null);

        assertThat(payment.getSettlementCurrency()).isEqualTo("USD");
        assertThat(payment.getSettlementAmount()).isEqualByComparingTo("50.00");
        assertThat(payment.getAmountUsdCents()).isEqualTo(5000L);
    }

    @Test
    @DisplayName("Recarga en cualquier otra divisa: liquida en dólares (SEK→USD) sin perder céntimos")
    void topUpInAnotherCurrency_settlesInDollars() {
        UUID user = seedUser("recarga-sek@nx036.local");

        // 500 SEK / 10 = 50,0000 USD exactos: la corona se eligió con tasa redonda para que el importe
        // canónico no tenga cola decimal y el céntimo perdido, si lo hubiera, se viera a simple vista.
        Payment payment = paymentUseCase.initiateRecharge(user, PaymentMethod.CARD, null, "SEK",
                new BigDecimal("500.00"), UUID.randomUUID().toString(), null);

        assertThat(payment.getSettlementCurrency()).isEqualTo("USD");
        assertThat(payment.getSettlementAmount()).isEqualByComparingTo("50.00");
        assertThat(payment.getAmountUsdCents()).isEqualTo(5000L);
    }

    @Test
    @DisplayName("PayPal en euros liquida en dólares: el equivalente exacto del canónico")
    void payPalTopUpInEuros_settlesInDollars() {
        UUID user = seedUser("recarga-paypal@nx036.local");

        Payment payment = paymentUseCase.initiateRecharge(user, PaymentMethod.PAYPAL, null, "EUR",
                new BigDecimal("50.00"), UUID.randomUUID().toString(), null);

        // Solo Stripe puede cobrar en euros; PayPal liquida siempre en la divisa canónica.
        assertThat(payment.getSettlementCurrency()).isEqualTo("USD");
        assertThat(payment.getAmountUsdCents()).isEqualTo(5435L);
        assertThat(payment.getSettlementAmount()).isEqualByComparingTo("54.35");
    }

    /* ==================================================================================== */
    /* 5. Geolocalización: divisa por defecto según país                                    */
    /* ==================================================================================== */

    @Test
    @DisplayName("La divisa por país sale de currency_rate; un país sin divisa configurada cae a USD")
    void currencyByCountry_andCountryWithoutCurrencyFallsBackToDollars() {
        // El mapa país → divisa es la columna country_code de currency_rate, y solo cuentan las ACTIVAS.
        assertThat(activeCurrencyForCountry("ES")).isEqualTo("EUR");
        assertThat(activeCurrencyForCountry("JP")).isEqualTo("JPY");
        assertThat(activeCurrencyForCountry("CN")).isEqualTo("CNY");
        // Reino Unido tiene divisa en la tabla, pero DESACTIVADA: no puede ser la divisa por defecto.
        assertThat(activeCurrencyForCountry("GB")).isEqualTo("USD");
        // Vietnam no está configurado en absoluto → el valor por defecto del sistema.
        assertThat(activeCurrencyForCountry("VN")).isEqualTo("USD");

        // Y el endpoint público que consume el front expone ese país junto a cada divisa activa.
        JsonNode activeOnes = json(get("/api/currency/rates", null));
        List<String> codes = new ArrayList<>();
        activeOnes.forEach(node -> codes.add(node.get("code").asText()));
        assertThat(codes).contains("EUR", "USD", "JPY").doesNotContain("GBP");
    }

    @Test
    @Disabled("En esta rama no existe /api/geo (ni lectura de CF-IPCountry): la detección por IP se "
            + "añadió después. Cuando exista, este test debe pedir /api/geo con CF-IPCountry=ES y esperar "
            + "EUR, y con CF-IPCountry=VN esperar USD.")
    @DisplayName("GEO: /api/geo devuelve la divisa del país por IP y USD si no está configurada")
    void geoReturnsTheCountryCurrencyByIp() {
        // Sin endpoint que probar; el contrato queda escrito arriba para cuando se porte.
    }

    /* ==================================================================================== */
    /* 6. Divisa desactivada, inexistente o cabecera con basura                             */
    /* ==================================================================================== */

    @Test
    @DisplayName("Cabecera X-Currency vacía, ausente o en minúsculas: se normaliza sin romper")
    void xCurrencyHeader_emptyAbsentOrLowercase() {
        // Ausente → USD por defecto.
        assertThat(json(get(DETAIL.replace("{id}", reference.id().toString()), null)).get("displayFormatted").asText())
                .isEqualTo("$20.00");
        // Vacía → USD por defecto (no revienta ni deja el importe a cero).
        assertThat(productSheetInCurrency("").get("displayFormatted").asText()).isEqualTo("$20.00");
        // En minúsculas → se normaliza a mayúsculas: es la misma divisa.
        assertThat(productSheetInCurrency("eur").get("displayFormatted").asText()).isEqualTo("18,40" + NBSP + "€");
        // El recorte de espacios se comprueba en el ThreadLocal y no por HTTP: Netty rechaza de plano un
        // valor de cabecera que empiece por espacio, así que ese caso no llega nunca a la aplicación.
        CurrencyHolder.set("  eur  ");
        assertThat(CurrencyHolder.get()).isEqualTo("EUR");
    }

    @Test
    @DisplayName("Cabecera X-Currency con basura: cae a dólares, con el importe y la etiqueta en dólares")
    void xCurrencyHeader_withGarbage() {
        // «###» no es un código de divisa, así que no está en currency_rate y el filtro lo descarta: la
        // petición se sirve en la divisa por defecto. Antes la cabecera se aceptaba tal cual y el
        // formateador caía a su rama de códigos no ISO («$ 20.00», con el símbolo separado del número):
        // el importe era correcto pero se pintaba distinto que cualquier otra respuesta en dólares.
        JsonNode garbage = productSheetInCurrency("###");
        assertThat(garbage.get("displayCurrency").asText()).isEqualTo("USD");
        assertThat(garbage.get("displayPrice").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(garbage.get("displayFormatted").asText()).isEqualTo("$20.00");
        assertThat(garbage.get("displaySymbol").asText()).isEqualTo("$");

        // XYZ sí es un código con forma de ISO 4217, pero tampoco está sembrado: mismo desenlace. Lo que
        // decide es que la divisa EXISTA en la tabla y esté activa, no que el código parezca válido.
        JsonNode madeUp = productSheetInCurrency("XYZ");
        assertThat(madeUp.get("displayCurrency").asText()).isEqualTo("USD");
        assertThat(madeUp.get("displayPrice").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(madeUp.get("displayFormatted").asText()).isEqualTo("$20.00");
    }

    @Test
    @DisplayName("Una divisa ISO sin tasa cae a dólares: importe Y etiqueta en la misma moneda")
    void isoCurrencyWithoutRate_amountAndLabelFallBackToDollars() {
        // CHF no está sembrada en currency_rate. Hasta el 14-ago-2026 la cabecera se aceptaba sin
        // comprobar nada: la conversión no encontraba tasa y devolvía el importe en DÓLARES tal cual
        // (20,00), pero el formateador SÍ reconocía CHF como ISO 4217 y lo etiquetaba como francos. Al
        // cliente se le enseñaban «CHF20.00» cuando 20 USD no son 20 CHF — un precio que miente, y que
        // ni el cliente ni el soporte podían detectar mirando la pantalla.
        //
        // Ahora el filtro solo acepta la divisa si existe y está activa, así que importe y etiqueta van
        // SIEMPRE en la misma moneda: 20,00 USD pintados como dólares.
        JsonNode noRate = productSheetInCurrency("CHF");
        assertThat(noRate.get("displayCurrency").asText()).isEqualTo("USD");
        assertThat(noRate.get("displayPrice").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(noRate.get("displayFormatted").asText()).isEqualTo("$20.00");
        assertThat(noRate.get("displaySymbol").asText()).isEqualTo("$");
    }

    @Test
    @DisplayName("Una divisa DESACTIVADA no convierte: cae a dólares aunque tenga tasa en la tabla")
    void disabledCurrency_fallsBackToDollars() {
        // GBP está en currency_rate con tasa 0,80 pero con active = false, así que NO aparece en el
        // selector de divisas del escaparate. Antes la conversión leía la caché sin mirar el flag: quien
        // mandara la cabecera a mano —o arrastrara la preferencia de antes de desactivarla— seguía
        // viendo 16,00 £, precios en una moneda que la tienda ya no vende.
        //
        // Desactivar una divisa tiene que apagarla de verdad, no solo esconderla del selector.
        JsonNode enLibras = productSheetInCurrency("GBP");
        assertThat(enLibras.get("displayCurrency").asText()).isEqualTo("USD");
        assertThat(enLibras.get("displayPrice").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(enLibras.get("displayFormatted").asText()).isEqualTo("$20.00");
        // La tasa sigue en la tabla y sigue siendo correcta: lo que se corta es SERVIR precios con ella.
        assertThat(currencyRateService.usdTo(new BigDecimal("20.00"), "GBP")).isEqualByComparingTo("16.00");
    }

    @Test
    @DisplayName("Convertir DESDE una divisa sin tasa es un fallo de configuración (500), no un 404")
    void convertFromCurrencyWithoutRate_failsInAControlledWay() {
        // La dirección contraria (moneda del proveedor → USD) NO puede inventarse un 1:1: cobrar
        // 80 «CHF» como si fueran 80 dólares sería un error de dinero, así que se corta.
        //
        // Lo que cambió es CÓMO se corta. Antes lanzaba NotFoundException, que el manejador traduce a
        // 404: al faltar la tasa de CNY el catálogo entero respondía «no existe», y ni el cliente ni el
        // panel podían saber que lo que fallaba era la tabla de tasas. Que falte la tasa de la divisa de
        // ORIGEN es configuración ausente en el servidor, no un recurso que el cliente haya pedido mal:
        // como IllegalStateException sale con 500 y queda en el log de errores, que es donde se mira.
        assertThatThrownBy(() -> currencyRateService.toUsd(new BigDecimal("80.00"), "CHF"))
                .isInstanceOf(IllegalStateException.class).isNotInstanceOf(NotFoundException.class)
                .hasMessageContaining("CHF").hasMessageContaining("currency_rate");
        // Y hacia el display nunca devuelve null ni cero: devuelve el importe canónico.
        assertThat(currencyRateService.usdTo(new BigDecimal("80.00"), "CHF")).isEqualByComparingTo("80.00");
    }

    /* ==================================================================================== */
    /* 7. Casos borde de redondeo                                                           */
    /* ==================================================================================== */

    @Test
    @DisplayName("Tasa con decimales infinitos: se redondea UNA sola vez, al final, y siempre igual")
    void rateWithInfiniteDecimals_roundsOnlyOnceAndAlwaysTheSame() {
        // Dividir por 3 (MXN) no termina nunca. La conversión a USD trabaja con 4 decimales.
        BigDecimal toDollars = currencyRateService.toUsd(new BigDecimal("100.00"), "MXN");
        assertThat(toDollars).isEqualByComparingTo("33.3333");

        // Multiplicar por 0,33333333 (PLN) tampoco: 100 × 0,33333333 = 33,333333 → 33,33.
        BigDecimal aZlotys = currencyRateService.usdTo(new BigDecimal("100.00"), "PLN");
        assertThat(aZlotys).isEqualByComparingTo("33.33");

        // Determinismo: la misma entrada da SIEMPRE la misma salida (nada de acumular estado).
        for (int i = 0; i < 5; i++) {
            assertThat(currencyRateService.toUsd(new BigDecimal("100.00"), "MXN")).isEqualByComparingTo("33.3333");
            assertThat(currencyRateService.usdTo(new BigDecimal("100.00"), "PLN")).isEqualByComparingTo("33.33");
        }

        // Y un único redondeo al final: 240 CNY → 30 USD → margen 100 % → 60 USD → 60 × 0,33333333
        // = 19,9999998 → 20,00. Redondear antes (30 → 10,00 zł ×2) daría 20,00 igual, pero por otro
        // camino; lo que se fija aquí es que el resultado publicado es 20,00 exacto.
        Product thirds = seedProduct("producto-tercios", "TERCIO-1", "240.0000", "0.0000", "0.0000");
        JsonNode sheet = adminProductSheet(thirds.id(), "PLN");
        assertThat(sheet.get("retailUsd").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(sheet.get("displayPrice").decimalValue()).isEqualByComparingTo("20.00");
        assertThat(sheet.get("displayFormatted").asText()).isEqualTo("20,00" + NBSP + "zł");
    }

    @Test
    @DisplayName("Importes de un céntimo, de cero y muy grandes se convierten sin sorpresas")
    void oneCentZeroAndVeryLargeAmounts() {
        // Un céntimo de dólar en euros: 0,0092 → 0,01 (HALF_UP redondea hacia arriba desde 0,005).
        assertThat(currencyRateService.usdTo(new BigDecimal("0.01"), "EUR")).isEqualByComparingTo("0.01");
        assertThat(currencyRateService.formatDisplay(new BigDecimal("0.01"), "EUR")).isEqualTo("0,01" + NBSP + "€");

        // Un céntimo de dólar en yenes: 1,50 ¥ → 2 (el yen no admite decimales; HALF_UP sube el 0,5).
        assertThat(currencyRateService.usdTo(new BigDecimal("0.01"), "JPY")).isEqualByComparingTo("2");

        // Medio céntimo: en euros desaparece (0,0046 → 0,00) y en dólares sube a 0,01. Es el borde
        // exacto de HALF_UP, el que decide si un pedido de muchas líneas se desvía o no.
        assertThat(currencyRateService.usdTo(new BigDecimal("0.005"), "EUR")).isEqualByComparingTo("0.00");
        assertThat(currencyRateService.usdTo(new BigDecimal("0.005"), "USD")).isEqualByComparingTo("0.01");

        // Cero es cero en todas las divisas: nunca null, nunca un símbolo suelto.
        assertThat(currencyRateService.usdTo(BigDecimal.ZERO, "EUR")).isEqualByComparingTo("0.00");
        assertThat(currencyRateService.usdTo(BigDecimal.ZERO, "JPY")).isEqualByComparingTo("0");
        assertThat(currencyRateService.formatDisplay(new BigDecimal("0.00"), "USD")).isEqualTo("$0.00");
        assertThat(currencyRateService.formatDisplay(new BigDecimal("0"), "JPY")).isEqualTo(WIDE_YEN + "0");

        // Muy grande: 99.999.999,99 × 0,92 = 91.999.999,9908 → 91.999.999,99 (sin desbordar ni perder
        // precisión: BigDecimal, no double).
        assertThat(currencyRateService.usdTo(new BigDecimal("99999999.99"), "EUR")).isEqualByComparingTo("91999999.99");
        assertThat(currencyRateService.formatDisplay(new BigDecimal("91999999.99"), "EUR"))
                .isEqualTo("91.999.999,99" + NBSP + "€");
    }

    @Test
    @DisplayName("Divisa sin decimales (JPY): la unidad y la línea cuadran entre sí")
    void zeroDecimalCurrency_unitAndLineAgree() {
        // El fallo histórico: el importe se guardaba con céntimos y se pintaba redondeado, así que el
        // cliente veía 2.776 ¥ la unidad y 11.102 ¥ por cuatro. Redondeando a los decimales REALES de
        // la moneda, unidad e importe de línea vuelven a cuadrar.
        //
        // Aquí unidad × cantidad SÍ da el importe de línea, pero por una razón concreta: 20 USD son
        // 3.000 ¥ exactos, sin cola decimal que redondear. La regla general es la otra —la línea se
        // multiplica en dólares y se convierte una sola vez, ver
        // precioDeMedioCentimo_seRedondeaUnaSolaVezYNoDesvia—; lo que se comprueba en este caso es que
        // el yen no arrastra decimales inexistentes por ninguno de los dos caminos.
        JsonNode cart = json(quoteCart("JPY", reference, 4));
        BigDecimal unit = cart.get("items").get(0).get("unit").decimalValue();
        BigDecimal line = cart.get("items").get(0).get("lineTotal").decimalValue();

        assertThat(unit).isEqualByComparingTo("3000");
        assertThat(line).isEqualByComparingTo("12000");
        assertThat(line).isEqualByComparingTo(unit.multiply(new BigDecimal("4")));
        assertThat(cart.get("items").get(0).get("lineTotalFormatted").asText()).isEqualTo(WIDE_YEN + "12,000");
        // Y sin parte decimal en ninguno de los dos: el yen no tiene céntimos.
        assertThat(cart.get("items").get(0).get("unitFormatted").asText()).doesNotContain(".");
    }

    @Test
    @DisplayName("El redondeo no se acumula: 100 unidades del mismo precio no desvían el total")
    void roundingDoesNotAccumulate_oneHundredUnitsOfTheSamePrice() {
        // Con un precio que convierte exacto (18,40 €) la línea de 100 unidades tiene que ser
        // exactamente 100 × 18,40 = 1.840,00 €, sin arrastrar ni un céntimo por el camino.
        JsonNode cart = json(quoteCart("EUR", reference, 100));
        assertThat(cart.get("items").get(0).get("unit").decimalValue()).isEqualByComparingTo("18.40");
        assertThat(cart.get("items").get(0).get("lineTotal").decimalValue()).isEqualByComparingTo("1840.00");
        assertThat(cart.get("subtotal").decimalValue()).isEqualByComparingTo("1840.00");
        assertThat(cart.get("subtotalFormatted").asText()).isEqualTo("1.840,00" + NBSP + "€");

        // Y el canónico en dólares convertido de una sola vez da lo MISMO: 2.000,00 USD × 0,92.
        assertThat(currencyRateService.usdTo(new BigDecimal("2000.00"), "EUR")).isEqualByComparingTo("1840.00");
    }

    @Test
    @DisplayName("Con precios de medio céntimo, 100 unidades NO desvían: se redondea una sola vez, al final")
    void halfCentPrice_isRoundedOnlyOnceAndDoesNotDrift() {
        // 0,60 CNY / 8 = 0,075 USD de coste → margen 100 % → 0,15 USD la unidad (canónico).
        // En euros: 0,15 × 0,92 = 0,138 → 0,14 € por unidad (HALF_UP sube el medio céntimo).
        //
        // Hasta el 14-ago-2026 el importe de línea era «unitario redondeado × cantidad»: 0,14 € × 100 =
        // 14,00 €, cuando lo que se compra son 15,00 USD, que valen 13,80 €. Veinte céntimos de más, un
        // +1,45 % sistemático que la pasarela liquidaba de verdad, porque el medio céntimo redondeado
        // hacia arriba se multiplicaba por la cantidad en vez de compensarse.
        //
        // Ahora la línea multiplica en DÓLARES y convierte al final, una sola vez
        // ({@code OrderAmounts.lineSubtotal}): 100 × 0,15 USD = 15,00 USD × 0,92 = 13,80 € EXACTOS.
        Product cheap = seedProduct("producto-medio-centimo", "MEDIO-1", "0.6000", "0.0000", "0.0000");

        JsonNode sheet = adminProductSheet(cheap.id(), "EUR");
        assertThat(sheet.get("retailUsd").decimalValue()).isEqualByComparingTo("0.15");
        // El unitario que se PINTA no cambia: es el precio que el cliente eligió y reconoce.
        assertThat(sheet.get("displayPrice").decimalValue()).isEqualByComparingTo("0.14");

        JsonNode cart = json(quoteCart("EUR", cheap, 100));
        assertThat(cart.get("items").get(0).get("unit").decimalValue()).isEqualByComparingTo("0.14");
        // La contrapartida de la corrección: el importe de línea ya NO es «lo que ves × la cantidad»,
        // por eso se publica junto al unitario para que el cliente pueda cuadrar el subtotal sumando.
        assertThat(cart.get("items").get(0).get("lineTotal").decimalValue())
                .as("100 × 0,15 $ = 15,00 $ → 13,80 €; 0,14 € × 100 = 14,00 € era el cobro inflado")
                .isEqualByComparingTo("13.80");
        assertThat(cart.get("subtotal").decimalValue()).isEqualByComparingTo("13.80");

        // Canónico: 100 × 15 céntimos = 1.500 céntimos = 15,00 USD = 13,80 €.
        UUID comprador = UUID.randomUUID();
        CheckoutPreviewService.Preview canonical = inCurrency("EUR", () -> checkoutPreviewService.compute("ES", null,
                List.of(new CheckoutPreviewService.Line(cheap.id(), cheap.variantId(), 100)), comprador));
        assertThat(canonical.subtotalUsdCents()).isEqualTo(1500);
        assertThat(currencyRateService.usdTo(new BigDecimal("15.00"), "EUR")).isEqualByComparingTo("13.80");

        // Desviación CERO sobre el canónico: es EL número que fija esta prueba. Cualquier otro valor
        // significa que alguien ha vuelto a redondear el unitario antes de multiplicar.
        assertThat(canonical.subtotalDisplay().subtract(new BigDecimal("13.80")))
                .as("desviación del subtotal mostrado sobre el canónico convertido de una vez")
                .isEqualByComparingTo("0.00");

        // Y lo que ve en el carrito es lo que ve en el resumen del checkout: el mismo número.
        assertThat(canonical.subtotalDisplay()).isEqualByComparingTo(cart.get("subtotal").decimalValue());
    }

    @Test
    @DisplayName("Ida y vuelta USD→EUR→USD devuelve el mismo importe; con tasa periódica la desviación es conocida")
    void roundTripBetweenCurrencies() {
        BigDecimal hundred = new BigDecimal("100.00");

        // Tasas que dividen exacto: la vuelta es idéntica al céntimo.
        assertThat(currencyRateService.toUsd(currencyRateService.usdTo(hundred, "EUR"), "EUR"))
                .isEqualByComparingTo("100.0000");
        assertThat(currencyRateService.toUsd(currencyRateService.usdTo(hundred, "JPY"), "JPY"))
                .isEqualByComparingTo("100.0000");
        assertThat(currencyRateService.toUsd(currencyRateService.usdTo(hundred, "MXN"), "MXN"))
                .isEqualByComparingTo("100.0000");

        // Con tasa periódica (0,33333333) la ida pierde información al redondear a 2 decimales:
        // 100 → 33,33 zł → 33,33 / 0,33333333 = 99,9900 USD. La desviación esperada es de 1 céntimo
        // por cada 100 USD; se documenta en vez de tolerarse con un "casi igual".
        BigDecimal plnRoundTrip = currencyRateService.toUsd(currencyRateService.usdTo(hundred, "PLN"), "PLN");
        assertThat(plnRoundTrip).isEqualByComparingTo("99.9900");
        assertThat(hundred.subtract(plnRoundTrip)).isEqualByComparingTo("0.0100");
    }

    @Test
    @DisplayName("El desglose del checkout suma exactamente el total en la divisa activa")
    void checkoutBreakdown_addsUpExactlyToTheTotal() {
        // Sin país configurado no hay impuesto ni despacho: el desglose es 0 + 0 y el total es el
        // subtotal. Lo que se comprueba es que la resta/suma se hace con los MISMOS componentes ya
        // redondeados que se enseñan, y no con otros calculados aparte.
        CheckoutTotalsService.CheckoutTotals totales = checkoutTotalsService.compute("ES", null, 2000, 0, List.of());
        assertThat(totales.taxCents()).isZero();
        assertThat(totales.customsHandlingCents()).isZero();
        assertThat(totales.shippingCents()).isZero();
        assertThat(totales.totalCents(2000)).isEqualTo(2000);

        UUID comprador = UUID.randomUUID();
        CheckoutPreviewService.Preview preview = inCurrency("EUR", () -> checkoutPreviewService.compute("ES", null,
                List.of(new CheckoutPreviewService.Line(reference.id(), reference.variantId(), 3)), comprador));

        assertThat(preview.subtotalDisplay()).isEqualByComparingTo("55.20"); // 3 × 18,40
        assertThat(preview.discountDisplay()).isEqualByComparingTo("0.00");
        assertThat(preview.shippingDisplay()).isEqualByComparingTo("0.00");
        assertThat(preview.taxDisplay()).isEqualByComparingTo("0.00");
        assertThat(preview.totalDisplay()).isEqualByComparingTo("55.20");
        assertThat(preview.subtotalUsdCents()).isEqualTo(6000);
    }

    /* ==================================================================================== */
    /* Utilidades del test                                                                  */
    /* ==================================================================================== */

    /** Ficha del producto de referencia en la divisa dada (cabecera {@code X-Currency}). */
    private JsonNode productSheetInCurrency(String currency) {
        return productSheetInCurrency(reference.id(), currency);
    }

    private JsonNode productSheetInCurrency(UUID productId, String currency) {
        return json(get(DETAIL.replace("{id}", productId.toString()), currency));
    }

    /**
     * Ficha vista por un ADMIN. Hace falta para leer {@code costUsd}, {@code retailUsd} y el desglose
     * base/IVA/envío: al cliente final se le sirven a null a propósito (no debe ver el coste ni el
     * margen), así que los importes canónicos solo se pueden comprobar con este rol.
     */
    private JsonNode adminProductSheet(UUID productId, String currency) {
        return json(get(DETAIL.replace("{id}", productId.toString()), currency, bearer(jwt.userToken("ADMIN"))));
    }

    private JsonNode adminProductSheet(String currency) {
        return adminProductSheet(reference.id(), currency);
    }

    /** GET anónimo con (o sin) cabecera de divisa; devuelve el cuerpo como texto. */
    private String get(String uri, String currency) {
        return get(uri, currency, (String) null);
    }

    /** GET autenticado como el usuario dado (token de USER con ese {@code sub}). */
    private String get(String uri, String currency, UUID user) {
        return get(uri, currency, bearer(jwt.userToken(user, "comprador@nx036.local", "USER")));
    }

    private String get(String uri, String currency, String authorization) {
        WebTestClient.RequestHeadersSpec<?> request = client.get().uri(uri);
        if (currency != null) {
            request = request.header(CURRENCY_HEADER, currency);
        }
        if (authorization != null) {
            request = request.header("Authorization", authorization);
        }
        return request.exchange().expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();
    }

    /** POST a /api/catalog/cart-quote (permitAll) con una única línea. */
    private String quoteCart(String currency, Product product, int quantity) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("productId", product.id().toString());
        line.put("variantId", product.variantId().toString());
        line.put("quantity", quantity);
        return client.post().uri(CART).header(CURRENCY_HEADER, currency).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(List.of(line)).exchange().expectStatus().isOk().expectBody(String.class).returnResult()
                .getResponseBody();
    }

    /** POST a /api/shipping/quote (requiere autenticación) con una única línea. */
    private String previewCheckout(String currency, UUID comprador, Product product, int quantity) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("productId", product.id().toString());
        line.put("variantId", product.variantId().toString());
        line.put("quantity", quantity);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("country", "ES");
        body.put("region", null);
        body.put("items", List.of(line));
        return client.post().uri(CHECKOUT).header(CURRENCY_HEADER, currency)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header("Authorization", bearer(jwt.userToken(comprador, "comprador@nx036.local", "USER")))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
    }

    private static JsonNode json(String body) {
        try {
            return JSON.readTree(body);
        } catch (JacksonException e) {
            throw new IllegalStateException("Respuesta no es JSON válido: " + body, e);
        }
    }

    /** Fila del listado paginado correspondiente al producto dado, o {@code null} si no aparece. */
    private static JsonNode searchInListing(JsonNode currentPage, UUID productId) {
        JsonNode items = currentPage.has("content") ? currentPage.get("content") : currentPage.get("items");
        if (items == null) {
            return null;
        }
        for (JsonNode fila : items) {
            if (productId.toString().equals(fila.get("id").asText())) {
                return fila;
            }
        }
        return null;
    }

    /**
     * Ejecuta código de servicio con una divisa activa concreta. Los servicios leen la divisa del
     * {@link CurrencyHolder} (que en producción rellena el filtro a partir de la cabecera); en una
     * llamada directa hay que ponerla a mano y quitarla después.
     */
    private <T> T inCurrency(String currency, Supplier<T> action) {
        CurrencyHolder.set(currency);
        try {
            return action.get();
        } finally {
            CurrencyHolder.clear();
        }
    }

    /** Divisa ACTIVA asociada a un país en {@code currency_rate}, o USD si no hay ninguna. */
    private String activeCurrencyForCountry(String countryCode) {
        List<String> codes = jdbcTemplate.queryForList(
                "SELECT code FROM currency_rate WHERE country_code = ? AND active = true", String.class, countryCode);
        return codes.isEmpty() ? "USD" : codes.get(0);
    }

    /* ============================ Siembra de datos ============================ */

    /**
     * Tasas de laboratorio. Se insertan por SQL (no por la API de admin) para que el test controle el
     * valor EXACTO de cada tasa y pueda predecir todos los importes a mano.
     */
    private void seedCurrencies() {
        insertCurrency("USD", "US Dollar", "$", "US", "en-US", "1.00000000", true);
        insertCurrency("EUR", "Euro", "€", "ES", "es-ES", EUR_RATE, true);
        insertCurrency("JPY", "Japanese Yen", "¥", "JP", "ja-JP", JPY_RATE, true);
        insertCurrency("CNY", "Chinese Yuan", "¥", "CN", "zh-CN", CNY_RATE, true);
        insertCurrency("SEK", "Swedish Krona", "kr", "SE", "sv-SE", SEK_RATE, true);
        insertCurrency("MXN", "Mexican Peso", "$", "MX", "es-MX", MXN_RATE, true);
        insertCurrency("PLN", "Polish Zloty", "zł", "PL", "pl-PL", PLN_RATE, true);
        // Desactivada a propósito: no sale en el selector del escaparate.
        insertCurrency("GBP", "British Pound", "£", "GB", "en-GB", GBP_RATE, false);
        // CHF NO se siembra: es el caso «tasa ausente en currency_rate».
    }

    private void insertCurrency(String codeText, String name, String symbol, String country, String locale, String rate,
            boolean active) {
        jdbcTemplate.update("""
                INSERT INTO currency_rate (id, code, name, symbol, country_code, locale, rate_vs_usd, active,
                                           last_synced_at, created_at, updated_at)
                VALUES (gen_random_uuid(), ?, ?, ?, ?, ?, CAST(? AS NUMERIC), ?, now(), now(), now())
                """, codeText, name, symbol, country, locale, rate, active);
    }

    /**
     * Fuerza el refresco de la caché de tasas (TTL 5 min) sin esperar. {@code applyBulkSync} es la
     * única puerta pública que releé la tabla entera: se le pasan las MISMAS tasas ya insertadas, así
     * que no cambia ningún dato — solo repuebla la caché con lo que hay en la BD tras el TRUNCATE.
     */
    private void refreshCurrencyCache() {
        Map<String, BigDecimal> rates = new HashMap<>();
        rates.put("USD", new BigDecimal("1.00000000"));
        rates.put("EUR", new BigDecimal(EUR_RATE));
        rates.put("JPY", new BigDecimal(JPY_RATE));
        rates.put("CNY", new BigDecimal(CNY_RATE));
        rates.put("SEK", new BigDecimal(SEK_RATE));
        rates.put("MXN", new BigDecimal(MXN_RATE));
        rates.put("PLN", new BigDecimal(PLN_RATE));
        rates.put("GBP", new BigDecimal(GBP_RATE));
        currencyRateService.applyBulkSync(rates);
    }

    /** Regla de margen GLOBAL del canal escaparate. Con el 100 % el precio de venta es el coste ×2. */
    private void seedGlobalMargin(String percentage) {
        jdbcTemplate.update("""
                INSERT INTO price_rule (id, scope, scope_id, margin_type, margin_value, active, position,
                                        channel, description, created_at, updated_at)
                VALUES (gen_random_uuid(), 'GLOBAL', NULL, 'PERCENTAGE', CAST(? AS NUMERIC), true, 0,
                        'STOREFRONT', 'Margen de laboratorio del test de divisas', now(), now())
                """, percentage);
        // La caché de reglas también sobrevive al TRUNCATE (TTL 5 min): sin invalidarla el precio se
        // calcularía con la regla del 35 % que sembró Liquibase y ya no existe.
        marginService.invalidateCache();
    }

    /**
     * Producto vendible por el escaparate: ACTIVE, con imagen espejada (el listado exige {@code cdn_url}
     * no nulo) y con una variante activa al mismo precio que la base.
     *
     * @param basePriceCny precio de proveedor en CNY; con la tasa 8 el coste en USD sale exacto
     */
    /**
     * Qué porcentaje del coste representa ese importe en yuanes.
     *
     * <p>El margen interno se guarda en {@code margen_interno_pct} desde la migración v174; la vieja
     * {@code iva_cny} sigue EXISTIENDO en la base, así que sembrarla no daba error y el producto
     * nacía sin margen interno. Aquí costaba 0,92 EUR por ficha y la prueba acusaba al conversor.
     */
    private static BigDecimal inPercentage(String amountCny, String baseCny) {
        BigDecimal amount = new BigDecimal(amountCny);
        BigDecimal base = new BigDecimal(baseCny);
        if (amount.signum() == 0 || base.signum() == 0) {
            return BigDecimal.ZERO;
        }
        return amount.multiply(BigDecimal.valueOf(100)).divide(base, 3, RoundingMode.HALF_UP);
    }

    private Product seedProduct(String slug, String externalId, String basePriceCny, String ivaCny,
            String shippingCny) {
        UUID supplierId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO supplier (id, external_id, source, name, country, created_at, updated_at)
                VALUES (?, ?, '1688', 'Proveedor de prueba', 'CN', now(), now())
                """, supplierId, "SUP-" + externalId);

        UUID categoryId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO category (id, slug, source, external_id, name_zh, position, active, created_at, updated_at)
                VALUES (?, ?, '1688', ?, '测试', 0, true, now(), now())
                """, categoryId, "categoria-" + slug, "CAT-" + externalId);

        UUID productId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO product (id, slug, external_id, source, supplier_id, category_id, title_zh,
                                     base_price, currency, margen_interno_pct, shipping_cny, moq, status,
                                     weight_grams, created_at, updated_at)
                VALUES (?, ?, ?, '1688', ?, ?, '测试产品', CAST(? AS NUMERIC), 'CNY', CAST(? AS NUMERIC),
                        CAST(? AS NUMERIC), 1, 'ACTIVE', 500, now(), now())
                """, productId, slug, externalId, supplierId, categoryId, basePriceCny,
                inPercentage(ivaCny, basePriceCny), shippingCny);

        jdbcTemplate.update("""
                INSERT INTO product_image (id, product_id, position, role, source_url, cdn_url, mirror_status,
                                           created_at, updated_at)
                VALUES (gen_random_uuid(), ?, 0, 'MAIN', 'https://origen.invalid/a.jpg',
                        'https://cdn.invalid/a.jpg', 'MIRRORED', now(), now())
                """, productId);

        UUID variantId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO product_variant (id, product_id, external_id, sku, title, price, stock, active,
                                             weight_grams, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'Variante única', CAST(? AS NUMERIC), 100, true, 500, now(), now())
                """, variantId, productId, "V-" + externalId, "SKU-" + externalId, basePriceCny);

        return new Product(productId, variantId);
    }

    /** Usuario mínimo (la recarga exige que exista en {@code users} antes de crear la wallet). */
    private UUID seedUser(String email) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO users (id, email, role, active, language, created_at, updated_at)
                VALUES (?, ?, 'USER', true, 'es', now(), now())
                """, id, email);
        return id;
    }

    /**
     * Pedido ya cobrado por {@code totalUsdCents} céntimos de dólar canónicos, con una única línea. Se
     * siembra por SQL porque lo que se verifica es la CONVERSIÓN del importe ya cobrado, no el flujo de
     * compra (que tiene su propia certificación).
     */
    private UUID seedChargedOrder(UUID comprador, int totalUsdCents) {
        UUID addressId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO address (id, full_name, line1, city, state, postal_code, country, created_at)
                VALUES (?, 'Comprador de prueba', 'Calle Falsa 123', 'Madrid', 'M', '28001', 'ES', now())
                """, addressId);

        UUID orderId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO customer_order (id, order_number, user_id, shipping_address_id, status,
                                            subtotal_cents, shipping_cents, tax_cents, discount_cents,
                                            total_cents, currency, source, fulfillment_attempts,
                                            placed_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'PAID', ?, 0, 0, 0, ?, 'USD', 'PLATFORM', 0, now(), now(), now())
                """, orderId, "TEST-" + orderId.toString().substring(0, 8), comprador, addressId, totalUsdCents,
                totalUsdCents);

        jdbcTemplate.update("""
                INSERT INTO order_item (id, order_id, product_id, variant_id, title_snapshot, sku_snapshot,
                                        unit_price_cents, cost_cents, quantity, line_total_cents)
                VALUES (gen_random_uuid(), ?, ?, ?, 'Producto de prueba', 'SKU-REF-1', ?, 1000, 1, ?)
                """, orderId, reference.id(), reference.variantId(), totalUsdCents, totalUsdCents);

        return orderId;
    }

    /**
     * Vacía las cachés de Spring (Caffeine). Sobreviven al TRUNCATE de {@link BaseIntegration} porque
     * viven en memoria: sin esto, un test leería la página de catálogo que dejó el anterior.
     */
    private void clearApplicationCaches() {
        for (String name : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
            }
        }
    }
}
