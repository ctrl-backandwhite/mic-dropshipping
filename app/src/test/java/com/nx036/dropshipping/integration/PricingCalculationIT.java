package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.PriceTierView;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductPriceTierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.ProductMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.application.service.PricingChannelHolder;
import com.nx036.dropshipping.common.domain.enums.PriceRuleChannel;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Certificación CALC-PRE: el precio que se enseña y el que se cobra, comprobados AL CÉNTIMO contra un
 * importe calculado a mano.
 *
 * <p><b>Datos de partida</b> (sembrados aquí para que la cuenta sea reproducible; son las mismas tasas que
 * trae la migración v2):
 * <ul>
 *   <li>CNY = 7,24 por dólar · EUR = 0,92 por dólar.</li>
 *   <li>Producto tipo: base 72,40 CNY (= 10,00 $ de coste), IVA 7,24 CNY (= 1,00 $), envío 14,48 CNY (= 2,00 $).</li>
 *   <li>Margen del escaparate 150 %, margen de integración 75 %, ajuste MOQ 50 %.</li>
 * </ul>
 *
 * <p>De ahí sale el precio de referencia: 10,00 × 2,5 = 25,00 de base con margen, más 1,00 de IVA y 2,00 de
 * envío (que NO llevan margen) = <b>28,00 $</b>. Cada caso parte de esa cuenta y cambia una sola variable.
 *
 * <p>El coste del proveedor —en yuanes— es información interna: no puede viajar en ninguna respuesta que
 * vea un cliente, porque revela el margen y con él la lista de proveedores.
 */
@Tag("pricing")
class PricingCalculationIT extends BaseIntegration {

    /** 72,40 CNY ÷ 7,24 = 10,00 $ de coste. Todo el resto de importes de la clase deriva de aquí. */
    private static final BigDecimal BASE_CNY = new BigDecimal("72.40");
    private static final BigDecimal IVA_CNY = new BigDecimal("7.24");
    private static final BigDecimal SHIPPING_CNY = new BigDecimal("14.48");

    @Autowired
    private PricingService prices;
    @Autowired
    private MarginService margins;
    @Autowired
    private CurrencyRateService currencies;
    @Autowired
    private ProductRepository products;
    @Autowired
    private ProductPriceTierRepository tiers;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private TransactionTemplate transactions;

    @BeforeEach
    void seedCurrenciesRulesAndSettings() {
        transactions = new TransactionTemplate(transactionManager);
        seedCurrency("USD", "US Dollar", "$", "en-US", "1.00");
        seedCurrency("EUR", "Euro", "€", "es-ES", "0.92");
        seedCurrency("CNY", "Chinese Yuan", "¥", "zh-CN", "7.24");
        // La caché de divisas (TTL 5 min) sobrevive al TRUNCATE de BaseIntegration; `overrideRate` es el
        // único punto público que la vuelve a leer de la tabla, y con USD = 1 la operación es neutra.
        currencies.overrideRate("USD", BigDecimal.ONE);

        seedGlobalMargin("STOREFRONT", "150.00");
        seedGlobalMargin("INTEGRATION", "75.00");
        jdbcTemplate.update("INSERT INTO moq_margin_setting (id, enabled, factor_percent) VALUES (1, TRUE, 50) "
                + "ON CONFLICT (id) DO UPDATE SET enabled = TRUE, factor_percent = 50");
        margins.invalidateCache();
    }

    @AfterEach
    void clearThreadContext() {
        // Divisa y canal viven en ThreadLocal: sin limpiarlos, un test contagia al siguiente el euro o el
        // canal de integración y los importes dejan de ser los que dice el nombre del caso.
        CurrencyHolder.clear();
        PricingChannelHolder.clear();
    }

    /* ==================================================================================
     * 1. Margen: por canal, por especificidad y por MOQ
     * ================================================================================== */

    @Test
    @DisplayName("Precio de escaparate: (10,00 $ + 1,00 de IVA + 2,00 de envío) × 150 % = 32,50 $")
    void theStorefrontPriceComesOutExact() {
        UUID product = seedProduct("camiseta-basica", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);

        PricedAmount p = priceOf(product);

        assertThat(p.costUsd()).isEqualByComparingTo("10.0000");
        assertThat(p.appliedMarginPercent()).isEqualByComparingTo("150.00");
        assertThat(p.baseRetailUsd()).isEqualByComparingTo("25.0000");
        // El IVA y el porte del proveedor llevan el MISMO factor de 2,5 que la base.
        assertThat(p.internalMarginUsd()).isEqualByComparingTo("2.5000");
        assertThat(p.shippingUsd()).isEqualByComparingTo("5.0000");
        // Y lo que se le paga al proveedor por el porte sigue siendo 2,00: eso no lleva margen.
        assertThat(p.supplierShippingUsd()).isEqualByComparingTo("2.0000");
        assertThat(p.retailUsd()).isEqualByComparingTo("32.50");
        assertThat(p.displayAmount()).isEqualByComparingTo("32.50");
        assertThat(p.displayCurrency()).isEqualTo("USD");
        // El string lo compone el backend: el frontend solo lo pinta, así que aquí se fija su forma exacta.
        assertThat(p.displayFormatted()).isEqualTo("$32.50");
    }

    @Test
    @DisplayName("El margen se aplica al desembolso COMPLETO del proveedor: base, IVA y envío")
    void theMarginAppliesToTheFullSupplierOutlay() {
        UUID product = seedProduct("desembolso-completo", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);

        PricedAmount p = priceOf(product);

        // (10 + 1 + 2) × 2,5 = 32,50 $. Hasta el 25-ago-2026 el margen gravaba solo la base y el resultado
        // era 28,00 $: el IVA y el porte viajaban sin margen, y el porte pesa más que muchos artículos.
        assertThat(p.retailUsd()).isEqualByComparingTo("32.50");
        assertThat(p.retailUsd()).isNotEqualByComparingTo("28.00");
        // La ganancia es lo cobrado menos TODO lo que se le debe al proveedor: 32,50 − (10 + 1 + 2).
    }

    @Test
    @DisplayName("El canal de integración aplica su propio margen (75 %): 22,75 $, no 32,50 $")
    void theIntegrationChannelUsesItsOwnMargin() {
        UUID product = seedProduct("mismo-producto-dos-canales", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);

        PricedAmount storefront = priceOf(product);

        PricingChannelHolder.set(PriceRuleChannel.INTEGRATION);
        PricedAmount integration = priceOf(product);

        assertThat(storefront.retailUsd()).isEqualByComparingTo("32.50");
        // 10,00 × 1,75 = 17,50 de base + 1,00 + 2,00 = 20,50.
        assertThat(integration.retailUsd()).isEqualByComparingTo("22.75");
        assertThat(integration.appliedMarginPercent()).isEqualByComparingTo("75.00");
    }

    @Test
    @DisplayName("Un producto con MOQ > 1 aplica la MITAD del margen: 22,75 $")
    void aProductWithMoqAppliesHalfTheMargin() {
        UUID product = seedProduct("pack-de-cinco", BASE_CNY, IVA_CNY, SHIPPING_CNY, 5);

        PricedAmount p = priceOf(product);

        // 150 % × 50 % = 75 % efectivo → 10,00 × 1,75 = 17,50 + 1,00 + 2,00 = 20,50.
        assertThat(p.appliedMarginPercent()).isEqualByComparingTo("75.000000");
        assertThat(p.retailUsd()).isEqualByComparingTo("22.75");
    }

    @Test
    @DisplayName("El porcentaje del ajuste MOQ es configurable: al 25 % el precio baja a 17,88 $")
    void theMoqAdjustmentPercentageIsConfigurable() {
        UUID product = seedProduct("pack-al-veinticinco", BASE_CNY, IVA_CNY, SHIPPING_CNY, 5);

        margins.updateMoqMargin(true, new BigDecimal("25"));

        // 150 % × 25 % = 37,5 % efectivo → 10,00 × 1,375 = 13,75 + 1,00 + 2,00 = 16,75.
        // 150 % × 25 % = 37,5 % → factor 1,375 sobre los tres componentes: 13,75 + 1,38 + 2,75.
        assertThat(priceOf(product).retailUsd()).isEqualByComparingTo("17.88");
    }

    @Test
    @DisplayName("Con el ajuste MOQ desactivado, un producto con MOQ > 1 cobra el margen completo")
    void withTheMoqAdjustmentDisabledTheFullMarginIsCharged() {
        UUID product = seedProduct("pack-sin-ajuste", BASE_CNY, IVA_CNY, SHIPPING_CNY, 5);

        margins.updateMoqMargin(false, new BigDecimal("50"));

        assertThat(priceOf(product).retailUsd()).isEqualByComparingTo("32.50");
    }

    @Test
    @DisplayName("MOQ exactamente 1 no reduce nada: el ajuste solo aplica a partir de 2 unidades")
    void aMoqOfOneUnitDoesNotReduceTheMargin() {
        assertThat(priceOf(seedProduct("moq-uno", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1)).retailUsd())
                .isEqualByComparingTo("32.50");
        assertThat(priceOf(seedProduct("moq-dos", BASE_CNY, IVA_CNY, SHIPPING_CNY, 2)).retailUsd())
                .isEqualByComparingTo("22.75");
    }

    @Test
    @DisplayName("Una regla de PRODUCTO gana a la GLOBAL: 300 % de margen → 52,00 $")
    void theMostSpecificRuleBeatsTheGlobalOne() {
        UUID product = seedProduct("con-regla-propia", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);
        jdbcTemplate.update("INSERT INTO price_rule (id, scope, scope_id, margin_type, margin_value, active, "
                + "position, channel, description) VALUES (gen_random_uuid(), 'PRODUCT', ?, 'PERCENTAGE', "
                + "300.00, TRUE, 0, 'STOREFRONT', 'regla del producto')", product);
        margins.invalidateCache();

        // 10,00 × 4 = 40,00 de base + 1,00 + 2,00 = 43,00.
        // (10 + 1 + 2) × 4 = 52,00 $.
        assertThat(priceOf(product).retailUsd()).isEqualByComparingTo("52.00");
    }

    /* ==================================================================================
     * 2. Divisa de visualización y redondeo
     * ================================================================================== */

    @Test
    @DisplayName("Al cambiar a euros el importe se recalcula con la tasa vigente: 29,90 €")
    void changingCurrencyRecalculatesWithTheCurrentRate() {
        UUID product = seedProduct("en-euros", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);

        CurrencyHolder.set("EUR");
        PricedAmount p = priceOf(product);

        // 32,50 $ × 0,92 = 29,90 €.
        assertThat(p.displayAmount()).isEqualByComparingTo("29.90");
        assertThat(p.displayCurrency()).isEqualTo("EUR");
        assertThat(p.displaySymbol()).isEqualTo("€");
        // Separadores del locale de la divisa (es-ES): coma decimal y símbolo detrás.
        assertThat(normalized(p.displayFormatted())).isEqualTo("29,90 €");
        // El cobro canónico NO cambia con la divisa que mire el cliente: se cobra en dólares.
        assertThat(p.retailUsd()).isEqualByComparingTo("32.50");
    }

    @Test
    @DisplayName("El importe canónico en dólares es el mismo mire el cliente la divisa que mire")
    void theCanonicalAmountDoesNotDependOnTheViewedCurrency() {
        UUID product = seedProduct("canonico-estable", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);

        CurrencyHolder.set("USD");
        BigDecimal inDollars = priceOf(product).retailUsd();
        CurrencyHolder.set("EUR");
        BigDecimal enEuros = priceOf(product).retailUsd();
        CurrencyHolder.set("CNY");
        BigDecimal inYuan = priceOf(product).retailUsd();

        assertThat(enEuros).isEqualByComparingTo(inDollars);
        assertThat(inYuan).isEqualByComparingTo(inDollars);
        assertThat(inDollars).isEqualByComparingTo("32.50");
    }

    @Test
    @DisplayName("El total se redondea UNA sola vez, sobre el importe canónico, no sumando componentes")
    void theTotalIsRoundedOnlyOnceOnTheCanonicalAmount() {
        // IVA de 0,0362 CNY = 0,0050 $: medio céntimo exacto, el peor caso para el redondeo.
        UUID product = seedProduct("medio-centimo", BASE_CNY, new BigDecimal("0.0362"), SHIPPING_CNY, 1);

        CurrencyHolder.set("EUR");
        PricedAmount p = priceOf(product);

        assertThat(p.baseRetailUsd()).isEqualByComparingTo("25.0000");
        // 0,0050 × 2,5 = 0,0125: el medio céntimo sigue siéndolo tras aplicarle el margen.
        assertThat(p.internalMarginUsd()).isEqualByComparingTo("0.0125");
        assertThat(p.shippingUsd()).isEqualByComparingTo("5.0000");
        // Canónico: 25,00 + 0,01 (medio céntimo hacia arriba) + 5,00 = 30,01 $.
        assertThat(p.retailUsd()).isEqualByComparingTo("30.01");
        // Y el precio que se enseña sale de ESE importe: 30,01 × 0,92 = 27,6092 → 27,61 €.
        assertThat(p.displayAmount()).isEqualByComparingTo("27.61");

        // El desglose que ve el admin va en CINCO líneas desde el 27-sep-2026, y las cuatro primeras
        // van SIN margen: la base es lo que se paga al proveedor (10,00 $ = 9,20 €), no lo que se
        // cobra, y el margen comercial salió a su propia línea. Antes la base llevaba el margen
        // dentro y no se podía saber cuánto se ganaba sin restar a mano.
        assertThat(normalized(p.baseFormatted())).isEqualTo("9,20 €");
        assertThat(normalized(p.shippingFormatted())).isEqualTo("1,84 €");
        // Y el total que se enseña sigue saliendo del canónico de una sola vez.
        assertThat(normalized(p.displayFormatted())).isEqualTo("27,61 €");
    }

    @Test
    @DisplayName("Un producto sin precio no se tarifica: todo a null, nunca 0 (que se leería como gratis)")
    void aProductWithoutPriceIsNotPriced() {
        UUID product = seedProduct("sin-precio", null, null, null, 1);

        PricedAmount p = priceOf(product);

        assertThat(p.costUsd()).isNull();
        assertThat(p.retailUsd()).isNull();
        assertThat(p.displayAmount()).isNull();
        assertThat(p.displayFormatted()).isNull();
    }

    /* ==================================================================================
     * 3. Variantes y tramos por cantidad
     * ================================================================================== */

    @Test
    @DisplayName("El precio de cabecera sale de la variante ACTIVA más barata, no del base_price")
    void theHeadlinePriceComesFromTheCheapestVariant() {
        UUID product = seedProduct("con-variantes", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);
        seedVariant(product, "SKU-CARA", new BigDecimal("72.40"), true);
        seedVariant(product, "SKU-BARATA", new BigDecimal("50.68"), true);
        // Una variante inactiva más barata todavía no puede tirar del precio hacia abajo: no se puede comprar.
        seedVariant(product, "SKU-INACTIVA", new BigDecimal("14.48"), false);

        // 50,68 CNY ÷ 7,24 = 7,00 $ de coste. El margen interno es un PORCENTAJE del coste desde la
        // migración v174 —aquí el 10 %—, así que ESCALA con la variante: 0,70 $ y no el 1,00 $ fijo de
        // la ficha. (7,00 + 0,70 + 2,00) × 2,5 = 24,25 $.
        //
        // Es la diferencia que importa del cambio: con un importe fijo en yuanes, una variante barata
        // cargaba con el mismo margen interno que una cara y salía proporcionalmente más cara.
        assertThat(priceOf(product).retailUsd()).isEqualByComparingTo("24.25");
    }

    /**
     * La escalera necesita DOS peldaños para que haya proporción que medir.
     *
     * <p>El tramo no se tarifica desde su propio coste suelto: se aplica como una PROPORCIÓN sobre el
     * precio de la variante, y esa proporción se mide contra el primer escalón. Por eso un producto
     * con un único tramo cotiza ese tramo al mismo precio que la ficha —«no hay proporción que medir
     * contra sí mismo», dice {@code PricingService}— y sembrar uno solo no prueba nada del mayoreo.
     *
     * <p>Y se pide por la vía de DOS argumentos, que es la única que usa producción: el atajo de un
     * argumento envuelve el tramo en una escalera de un elemento y vuelve al caso de arriba.
     */
    private List<PriceTierView> ladderOf(UUID product) {
        return transactions.execute(status -> {
            List<ProductPriceTierEntity> ladder = tiers.findByProductIdOrderByMinQtyAsc(product);
            return ladder.stream().map(t -> productMapper.toPriceTierView(t, ladder)).toList();
        });
    }

    @Test
    @DisplayName("Un tramo por cantidad se tarifica igual que la ficha: IVA y envío incluidos")
    void theQuantityTierCarriesVatAndShippingLikeTheProductSheet() {
        UUID product = seedProduct("con-tramos", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);
        seedTier(product, 1, BASE_CNY);
        seedTier(product, 10, new BigDecimal("36.20"));

        List<PriceTierView> ladder = ladderOf(product);

        // El primer escalón vale lo mismo que la cifra grande de la ficha: no descuenta nada.
        assertThat(ladder.get(0).minQty()).isEqualTo(1);
        assertThat(ladder.get(0).unitPrice()).isEqualByComparingTo("32.50");

        // El segundo cuesta la mitad en origen: 36,20 de 72,40. Sobre ese coste de 5,00 $ se montan el
        // margen interno —10 % del coste, 0,50 $— y el envío, que NO escala con la cantidad: 2,00 $.
        // (5,00 + 0,50 + 2,00) × 2,5 = 18,75 $.
        //
        // Lo que esta prueba defiende es que el tramo lleve IVA y envío como la ficha: sin ellos
        // anunciaría 12,50 $ y al pagar se cobrarían 18,75, un 50 % más de lo prometido en la tabla.
        assertThat(ladder.get(1).minQty()).isEqualTo(10);
        assertThat(ladder.get(1).unitPrice()).isEqualByComparingTo("18.75");
        assertThat(ladder.get(1).currency()).isEqualTo("USD");
        assertThat(ladder.get(1).unitPriceFormatted()).isEqualTo("$18.75");
    }

    @Test
    @DisplayName("Al alcanzar el tramo el unitario BAJA respecto del precio de una unidad")
    void reachingTheTierLowersTheUnitPrice() {
        UUID product = seedProduct("tramo-mas-barato", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);
        seedTier(product, 1, BASE_CNY);
        seedTier(product, 10, new BigDecimal("36.20"));

        BigDecimal oneUnit = priceOf(product).retailUsd();
        List<PriceTierView> ladder = ladderOf(product);

        assertThat(oneUnit).isEqualByComparingTo("32.50");
        assertThat(ladder.get(1).unitPrice()).isEqualByComparingTo("18.75");
        assertThat(ladder.get(1).unitPrice()).isLessThan(oneUnit);
    }

    /* ==================================================================================
     * 4. El coste en yuanes no puede salir en una respuesta de usuario
     * ================================================================================== */

    @Test
    @DisplayName("La ficha de un usuario no lleva coste, retail en dólares, margen ni desglose")
    void aUsersProductSheetCarriesNoCostOrMargin() {
        UUID product = seedProduct("ficha-usuario", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);

        client.get().uri("/api/catalog/products/by-id/{id}?lang=es", product)
                .header("Authorization", bearer(jwt.userToken("USER"))).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.costUsd").doesNotExist().jsonPath("$.retailUsd").doesNotExist()
                .jsonPath("$.appliedMarginPercent").doesNotExist().jsonPath("$.baseFormatted").doesNotExist()
                .jsonPath("$.margenInternoFormatted").doesNotExist().jsonPath("$.shippingFormatted").doesNotExist()
                // Lo que sí ve: el precio de venta ya compuesto y formateado.
                .jsonPath("$.displayFormatted").isEqualTo("$32.50").jsonPath("$.displayPrice")
                .value(v -> amountJson(v, "32.50"));
    }

    /**
     * Ojo con el contrato: esta ruta devuelve {@code StorefrontViews.VariantView}, que lleva el importe
     * ({@code price}) pero NO un precio ya formateado — el {@code priceFormatted} vive en las variantes
     * que van dentro de la ficha ({@code CatalogDtos.VariantView}), y ese lo comprueba la ficha. Aquí se
     * mide lo que sí depende de esta ruta: que el número publicado sea el de VENTA y no el coste en
     * yuanes del proveedor.
     */
    @Test
    @DisplayName("La lista de variantes devuelve el PRECIO DE VENTA (32,50 $), nunca el coste en yuanes")
    void theVariantListDoesNotReturnTheCostInYuan() {
        UUID product = seedProduct("variantes-usuario", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);
        seedVariant(product, "SKU-1", BASE_CNY, true);

        client.get().uri("/api/catalog/products/{id}/variants", product)
                .header("Authorization", bearer(jwt.userToken("USER"))).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$[0].sku").isEqualTo("SKU-1")
                // 72,40 es el coste del proveedor en CNY: si apareciera aquí, el margen sería público.
                .jsonPath("$[0].price").value(v -> amountJson(v, "32.50")).jsonPath("$[0].price")
                .value(v -> differentAmountJson(v, "72.40"));
    }

    /**
     * Cierre del hallazgo: {@code ProductMapper.toDetail} pasaba {@code basePrice}/{@code currency} sin
     * filtrar por rol, a diferencia de {@code costUsd}/{@code retailUsd}. Con el coste en yuanes y el precio
     * de venta al lado, el margen exacto de cada producto se despejaba con una división. El escaparate
     * (ProductDetailPage, ProductCard) los usaba como precio de reserva cuando faltaba {@code displayPrice};
     * ese apaño se retiró en el mismo movimiento: si no hay precio de VENTA, se pinta un guión.
     */
    @Test
    @DisplayName("La ficha de un usuario no debería llevar el precio base del proveedor en yuanes")
    void aUsersProductSheetShouldNotCarryTheCostInYuan() {
        UUID product = seedProduct("fuga-cny", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);

        client.get().uri("/api/catalog/products/by-id/{id}?lang=es", product)
                .header("Authorization", bearer(jwt.userToken("USER"))).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.basePrice").doesNotExist().jsonPath("$.currency").doesNotExist();
    }

    /* ==================================================================================
     * DROP-158: recargo fijo por producto (30-ago-2026)
     * ================================================================================== */

    /**
     * El recargo (surcharge_cny) se suma al total tal cual, SIN margen. Con base 72,40 CNY (10 $), IVA
     * 7,24 (1 $), envío 14,48 (2 $) y margen 150 %, el precio sin recargo es 32,50 $ (el margen también
     * se aplica al IVA y al envío: 10×2,5 + 1×2,5 + 2×2,5 = 32,50). Un recargo de 7,24 CNY (1 $) se
     * añade entero, SIN margen → 33,50 $.
     */
    @Test
    @DisplayName("El recargo fijo se suma al precio final sin margen")
    void theSurchargeIsAddedToTheFinalPriceWithoutMargin() {
        UUID product = seedProductWithSurcharge("con-recargo", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1,
                new BigDecimal("7.24"));

        // 10×2,5 + 1×2,5 + 2×2,5 = 32,50 (sin recargo) + 1 (recargo) = 33,50 $.
        assertThat(priceOf(product).retailUsd()).isEqualByComparingTo("33.50");
        assertThat(priceOf(product).surchargeUsd()).isEqualByComparingTo("1.00");
    }

    /** Recargo a 0 (default) no toca el precio de referencia de la clase (32,50 $). */
    @Test
    @DisplayName("Sin recargo el precio de referencia se mantiene")
    void withoutSurchargeTheReferencePriceIsKept() {
        UUID product = seedProduct("sin-recargo", BASE_CNY, IVA_CNY, SHIPPING_CNY, 1);

        assertThat(priceOf(product).retailUsd()).isEqualByComparingTo("32.50");
        assertThat(priceOf(product).surchargeUsd()).isEqualByComparingTo("0");
    }

    /* ==================================================================================
     * Utilidades de siembra
     * ================================================================================== */

    /** Tarifica el producto por el mismo camino que la ficha, dentro de una transacción (variantes lazy). */
    private PricedAmount priceOf(UUID productId) {
        return transactions.execute(status -> {
            ProductEntity entity = products.findWithDetailsById(productId).orElseThrow();
            return prices.priceFor(entity);
        });
    }

    private UUID seedProduct(String slug, BigDecimal baseCny, BigDecimal ivaCny, BigDecimal shippingCny, int moq) {
        return seedProductWithSurcharge(slug, baseCny, ivaCny, shippingCny, moq, BigDecimal.ZERO);
    }

    /**
     * Siembra un producto con su margen interno y su recargo.
     *
     * <p><b>Los dos se reciben en YUANES y se guardan en PORCENTAJE</b>, que es como los lee hoy
     * {@code ProductEntity}: {@code margen_interno_pct} sustituyó a {@code iva_cny} (migración v174) y
     * {@code surcharge_pct} a {@code surcharge_cny} (v176). La firma sigue en yuanes a propósito,
     * porque es la unidad en la que están escritos los casos y la que hace legibles sus cuentas.
     *
     * <p>Esta traducción es lo que faltaba y tuvo la clase tres semanas en rojo: las columnas viejas
     * NO se borraron de la base, así que el INSERT seguía funcionando y el producto nacía con los dos
     * conceptos a NULL. Todos los importes salían exactamente el margen interno por debajo —32,50
     * esperado contra 30,00— y parecía que el modelo de precios había cambiado de criterio.
     */
    private UUID seedProductWithSurcharge(String slug, BigDecimal baseCny, BigDecimal ivaCny, BigDecimal shippingCny,
            int moq, BigDecimal surchargeCny) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, source, title_zh, moq, base_price, "
                        + "currency, margen_interno_pct, shipping_cny, surcharge_pct, status, hs_code, weight_grams) "
                        + "VALUES (?, ?, ?, '1688', ?, ?, ?, 'CNY', ?, ?, ?, 'ACTIVE', '610910', 500)",
                id, slug, "ext-" + slug, "测试商品 " + slug, moq, baseCny, inPercentage(ivaCny, baseCny), shippingCny,
                inPercentage(surchargeCny, baseCny));
        return id;
    }

    /** Qué porcentaje del coste representa ese importe en yuanes. */
    private static BigDecimal inPercentage(BigDecimal amountCny, BigDecimal baseCny) {
        if (amountCny == null || amountCny.signum() == 0 || baseCny.signum() == 0) {
            return BigDecimal.ZERO;
        }
        return amountCny.multiply(BigDecimal.valueOf(100)).divide(baseCny, 3, RoundingMode.HALF_UP);
    }

    private void seedVariant(UUID productId, String sku, BigDecimal priceCny, boolean active) {
        jdbcTemplate.update("INSERT INTO product_variant (id, product_id, sku, title, price, stock, active) "
                + "VALUES (gen_random_uuid(), ?, ?, ?, ?, 100, ?)", productId, sku, sku, priceCny, active);
    }

    private void seedTier(UUID productId, int minQty, BigDecimal unitPriceCny) {
        jdbcTemplate.update("INSERT INTO product_price_tier (id, product_id, min_qty, unit_price, currency) "
                + "VALUES (gen_random_uuid(), ?, ?, ?, 'CNY')", productId, minQty, unitPriceCny);
    }

    private void seedCurrency(String codeText, String name, String symbol, String locale, String rate) {
        jdbcTemplate.update(
                "INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                        + "VALUES (gen_random_uuid(), ?, ?, ?, ?, ?, TRUE) ON CONFLICT (code) DO UPDATE "
                        + "SET rate_vs_usd = EXCLUDED.rate_vs_usd, active = TRUE",
                codeText, name, symbol, locale, new BigDecimal(rate));
    }

    private void seedGlobalMargin(String channel, String percentage) {
        jdbcTemplate.update("INSERT INTO price_rule (id, scope, scope_id, margin_type, margin_value, active, "
                + "position, channel, description) VALUES (gen_random_uuid(), 'GLOBAL', NULL, 'PERCENTAGE', "
                + "?, TRUE, 100, ?, ?)", new BigDecimal(percentage), channel, "margen " + channel);
    }

    /**
     * Los formatos de divisa del JDK separan importe y símbolo con espacio DURO (U+00A0) según la versión
     * de CLDR. Se normaliza a espacio normal para que el caso compruebe los separadores y no la versión de
     * la máquina virtual donde corre.
     */
    private static String normalized(String formatted) {
        return formatted == null ? null : formatted.replace('\u00A0', ' ').replace('\u202F', ' ');
    }

    /** Comprueba un importe de una respuesta JSON al céntimo, llegue con el tipo que llegue. */
    private static void amountJson(Object value, String expected) {
        assertThat(new BigDecimal(String.valueOf(value))).isEqualByComparingTo(expected);
    }

    /** Y el contrapunto: que un importe NO sea el indicado (p. ej. el coste en yuanes del proveedor). */
    private static void differentAmountJson(Object value, String forbidden) {
        assertThat(new BigDecimal(String.valueOf(value))).isNotEqualByComparingTo(forbidden);
    }
}
