package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.CustomsValuation;
import com.nx036.dropshipping.customs.application.service.DutyParcel;
import com.nx036.dropshipping.orders.application.service.CheckoutTotalsService;
import com.nx036.dropshipping.orders.application.service.CheckoutTotalsService.CheckoutTotals;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService.Line;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El derecho temporal de 3 EUR de la Unión Europea, comprobado <b>regla a regla contra la norma</b>.
 *
 * <p><b>Por qué existe este fichero.</b> El cálculo del arancel es dinero real en las dos direcciones: si se
 * cobran líneas de más, el cliente paga un sobreprecio que no debe; si se cobran de menos, la diferencia la
 * pone el comercio al despachar. Y la norma no es intuitiva — «item» no significa «artículo» — así que la
 * única forma de que dentro de seis meses se pueda releer el cálculo y saber de dónde sale cada número es
 * que cada prueba cite el artículo que la sostiene. Eso es lo que hace el javadoc de cada test.
 *
 * <h2>Fuentes oficiales (verificadas el 14-ago-2026)</h2>
 * <ul>
 *   <li><b>[REG]</b> Reglamento (UE) 2026/382 del Consejo, de 11 de febrero de 2026 —
 *       <a href="https://eur-lex.europa.eu/eli/reg/2026/382/oj">eur-lex.europa.eu/eli/reg/2026/382/oj</a>.
 *       Su artículo 1 suprime el capítulo V del título II del Reglamento (CE) n.º 1186/2009 (la franquicia
 *       de los envíos de valor insignificante) y su artículo 2 establece, en su lugar, «<i>a customs duty of
 *       EUR 3 per item in a consignment the intrinsic value of which does not exceed a total of EUR 150</i>».
 *       Se aplica del <b>1 de julio de 2026 al 1 de julio de 2028</b>.</li>
 *   <li><b>[DA]</b> Reglamento Delegado (UE) 2015/2446 (UCC-DA) —
 *       <a href="https://eur-lex.europa.eu/eli/reg_del/2015/2446/oj">eur-lex.europa.eu/eli/reg_del/2015/2446/oj</a>.
 *       Artículo 1(61): definición de «item». Artículo 1(48): definición de «valor intrínseco».</li>
 *   <li><b>[GUÍA]</b> Comisión Europea, DG TAXUD, «<i>Importation and exportation of low value consignments —
 *       The EUR 3 temporary customs duty. Guidance for Member States and Trade</i>», versión de 2 de junio
 *       de 2026, ref. Ares(2026)5636357 —
 *       <a href="https://taxation-customs.ec.europa.eu/document/download/053e5b4e-f0be-4f20-9a23-3e3b659a6676_en?filename=Customs+Guidance+on+EUR+3+customs+duty.pdf">PDF en taxation-customs.ec.europa.eu</a>
 *       (publicada en
 *       <a href="https://taxation-customs.ec.europa.eu/news/guidance-and-legal-text-temporary-flat-fee-low-value-imports-which-will-apply-until-1-july-2028-2026-06-08_en">esta nota</a>).</li>
 * </ul>
 *
 * <h2>Cómo se aíslan los importes</h2>
 * <p>La regla del país se siembra con TODOS los demás recargos a cero (handling fijo, handling porcentual,
 * prepago de IVA, recargo por despacho formal y arancel ad valorem). Así {@code handlingFeeCents} contiene
 * <b>solo</b> el derecho temporal y se puede comparar al céntimo. El euro se siembra a 1,00 USD para que las
 * cifras de la norma (3 EUR y 150 EUR) se lean literalmente en céntimos: 300 y 15.000.
 */
@Tag("customs")
@Tag("shipping")
@Tag("orders")
class CustomsRegulationIT extends BaseIntegration {

    /** España: Estado miembro de la UE, sujeto al derecho temporal. */
    private static final String EU_DESTINATION = "ES";
    /** Estados Unidos: fuera del territorio aduanero de la Unión, ajeno a esta norma. */
    private static final String NON_EU_DESTINATION = "US";

    /** [REG] art. 2: 3 EUR por «item». Con el euro a 1,00 USD son 300 céntimos. */
    private static final int DUTY_PER_LINE = 300;
    /** [REG] art. 2: franquicia de 150 EUR de valor intrínseco. */
    private static final int ALLOWANCE = 15_000;

    /* Subpartidas del SA reales, para que los ejemplos se puedan contrastar con el TARIC. */
    private static final String HS_VAQUEROS = "620342";
    private static final String TSHIRTS_HS = "610910";
    private static final String SHOES_HS = "640399";
    private static final String WOMENS_SUITS_HS = "610419";
    private static final String HS_PERFUME = "330300";
    private static final String LIQUOR_HS = "220870";
    private static final String TOBACCO_HS = "240220";

    @Autowired
    private CustomsDutyLinesService dutyLines;

    @Autowired
    private CustomsValuationService valuation;

    @Autowired
    private CheckoutTotalsService checkoutTotals;

    @Autowired
    private CurrencyRateService currencyRates;

    /**
     * {@link BaseIntegration} vacía todas las tablas antes de cada test, así que la norma se siembra aquí:
     * es el estado exacto sobre el que se afirma, sin depender de lo que traigan las migraciones.
     */
    @BeforeEach
    void seedTheCustomsRegulation() {
        // El euro a 1,00 USD: no se está probando la conversión de divisa, sino la aritmética del arancel.
        // Sembrarlo 1:1 hace que 3 EUR sean 300 céntimos y 150 EUR sean 15.000, tal y como los escribe la
        // norma, y evita que un cambio en la tasa del día haga fallar una prueba de derecho aduanero.
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'USD', 'US Dollar', '$', 'en-US', 1.00000000, true)");
        jdbcTemplate.update("INSERT INTO currency_rate (id, code, name, symbol, locale, rate_vs_usd, active) "
                + "VALUES (gen_random_uuid(), 'EUR', 'Euro', '€', 'es-ES', 1.00000000, true)");
        // El servicio de divisas cachea 5 minutos; sin refrescar seguiría viendo la tasa del arranque.
        currencyRates.warm();

        seedRule(EU_DESTINATION, "150.00", "EUR", "3.00", "EUR");
        // Fuera de la UE no hay derecho temporal: arancel por línea a 0 y sin franquicia configurada.
        seedRule(NON_EU_DESTINATION, "0.00", "USD", "0.00", "USD");

        // Sin límites de canal, todo viaja en un bulto. Los tests que necesiten reparto los fijan aparte.
        limitParcels(0, 0);
    }

    /**
     * Regla aduanera del país con todos los recargos comerciales a cero, para que el importe resultante sea
     * exclusivamente el derecho temporal y se pueda comparar al céntimo.
     */
    private void seedRule(String country, String allowance, String allowanceCurrency, String entitlement,
            String dutyCurrency) {
        jdbcTemplate.update(
                "INSERT INTO country_customs_rule (id, country_code, tax_mode, de_minimis_amount, "
                        + "de_minimis_currency, over_threshold_policy, handling_fee_cents, handling_percent_bps, "
                        + "over_threshold_surcharge_cents, duty_rate_bps, vat_prepay_percent_bps, "
                        + "per_article_fee_amount, per_article_fee_currency, active) "
                        + "VALUES (gen_random_uuid(), ?, 'DDP', CAST(? AS numeric), ?, 'SURCHARGE', 0, 0, 0, 0, 0, "
                        + "CAST(? AS numeric), ?, true)",
                country, allowance, allowanceCurrency, entitlement, dutyCurrency);
    }

    /** Fija los topes del canal de transporte (0 = sin tope) sobre el bean real del contexto. */
    private void limitParcels(int maxUnitsPerParcel, int maxValorCentimos) {
        CustomsDutyLinesService target = AopTestUtils.getTargetObject(dutyLines);
        ReflectionTestUtils.setField(target, "maxParcelUnits", maxUnitsPerParcel);
        ReflectionTestUtils.setField(target, "maxParcelValueCents", maxValorCentimos);
        ReflectionTestUtils.setField(target, "maxParcelWeightGrams", 0);
    }

    /**
     * Da de alta un producto con el {@code hs_code} que se quiere probar y devuelve una línea de pedido que
     * lo referencia. La partida viaja tal y como se lee de la columna, que es lo que hace el checkout real.
     */
    private Line productWithTariffLine(String hsCode, int quantity, int unitPriceCentimos) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO product (id, slug, external_id, title_zh, hs_code, weight_grams, "
                        + "status) VALUES (?, ?, ?, ?, ?, 100, 'ACTIVE')",
                id, "producto-" + suffix, "ext-" + suffix, "测试商品", hsCode);
        String readNotice = jdbcTemplate.queryForObject("SELECT hs_code FROM product WHERE id = ?", String.class, id);
        // Sin descripción declarada: el producto se siembra sin traducciones, que es lo que
        // DeclarationLine.descriptionOf leería de él. Así estos casos siguen midiendo lo
        // que afirman —la clasificación arancelaria— y no el texto del título.
        // 100 g por unidad: estos casos miden cómo se cuentan las partidas DENTRO de un bulto, así que el
        // pedido tiene que caber en uno (2 kg desde el 13-dic-2026) salvo donde se dice lo contrario.
        return new Line(id, readNotice, null, "CN", quantity, unitPriceCentimos, 100, 0, 0, 0, false);
    }

    /** Valor intrínseco del pedido: lo que el cliente paga por los bienes, sin envío ni impuestos. */
    private static int intrinsicValue(List<Line> lines) {
        int total = 0;
        for (Line line : lines) {
            total += line.quantity() * line.unitPriceCents();
        }
        return total;
    }

    /** Valoración aduanera completa del pedido: reparte en bultos y aplica la regla del país. */
    private CustomsValuation evaluate(String country, List<Line> lines) {
        List<DutyParcel> parcels = dutyLines.parcelsOf(lines);
        return valuation.valuate(country, intrinsicValue(lines), 0, parcels);
    }

    /** Solo el derecho arancelario, en céntimos (el resto de recargos está sembrado a cero). */
    private int dutyOf(String country, List<Line> lines) {
        return evaluate(country, lines).handlingFeeCents();
    }

    /* ==================== La unidad de cobro: la línea de declaración ==================== */

    /**
     * <b>Regla:</b> el derecho se cobra por línea de declaración, y la cantidad no lo multiplica.
     *
     * <p>[GUÍA] §3.3.1, pág. 12: «<i>the EUR 3 customs duty will automatically apply <b>per declaration line
     * irrespective of the quantity</b> (number of the articles) in that declaration line, provided that the
     * intrinsic value of all goods included in the declaration does not exceed EUR 150</i>».
     *
     * <p>Es la confusión que más dinero mueve: cinco vaqueros iguales son UNA línea (3 EUR), no cinco
     * (15 EUR). Cobrar por unidad serían 12 EUR de más en este solo pedido.
     */
    @Test
    @DisplayName("el derecho se cobra por línea de declaración, y la cantidad no lo multiplica")
    void theDutyIsChargedPerLineNotPerUnit() {
        assertThat(dutyOf(EU_DESTINATION, List.of(productWithTariffLine(HS_VAQUEROS, 5, 1_000))))
                .isEqualTo(DUTY_PER_LINE);
        assertThat(dutyOf(EU_DESTINATION, List.of(productWithTariffLine(HS_VAQUEROS, 1, 1_000))))
                .isEqualTo(DUTY_PER_LINE);
    }

    /**
     * <b>Regla:</b> productos DISTINTOS que comparten clasificación arancelaria son UNA sola línea.
     *
     * <p>[DA] art. 1(61) define «item» como «<i>one or more goods in a consignment sharing the same tariff
     * classification, description and, if provided…, origin</i>» — no como «producto» ni como «referencia».
     *
     * <p>El ejemplo es literal de la [GUÍA] §3.3.1, pág. 12: un envío con tres prendas distintas (un traje de
     * fibra artificial, uno de lana y otro «otros») que comparten la subpartida <b>6104 19</b> se declara en
     * UNA línea H7 y paga «<i>1x EUR 3</i>». Tres artículos, un solo derecho.
     */
    @Test
    @DisplayName("productos distintos bajo la misma subpartida son una sola línea de declaración")
    void differentProductsUnderTheSameSubheadingAreOneLine() {
        List<Line> order = List.of(productWithTariffLine(WOMENS_SUITS_HS, 1, 3_000),
                productWithTariffLine(WOMENS_SUITS_HS, 1, 3_000), productWithTariffLine(WOMENS_SUITS_HS, 1, 3_000));

        assertThat(dutyOf(EU_DESTINATION, order)).isEqualTo(DUTY_PER_LINE);
    }

    /**
     * <b>Regla:</b> cada clasificación arancelaria distinta es una línea distinta, y paga su derecho.
     *
     * <p>[DA] art. 1(61): la agrupación exige compartir clasificación; sin eso son «items» separados.
     * [GUÍA] §3.3.1, pág. 13, ejemplo H1: tres líneas de declaración → «<i>The EUR 3 customs duty will apply
     * for each of these declaration lines</i>».
     *
     * <p>Se agrupa por los <b>6 primeros dígitos</b> (subpartida del SA) porque es lo que exige el conjunto
     * de datos H7, la declaración reducida de bajo valor que se usa con IOSS: [GUÍA] §3.3.1, pág. 12,
     * «<i>H6 and H7: 6-digit HS code needs to be declared</i>». Por eso da igual el detalle que traiga el
     * código: 6104199010 y 6104.19.90.90 caen en la misma línea.
     */
    @Test
    @DisplayName("cada subpartida distinta es una línea que paga su propio derecho")
    void eachDistinctSubheadingIsOneLine() {
        List<Line> threeFamilies = List.of(productWithTariffLine(HS_VAQUEROS, 1, 1_000),
                productWithTariffLine(TSHIRTS_HS, 1, 1_000), productWithTariffLine(SHOES_HS, 1, 1_000));

        assertThat(dutyOf(EU_DESTINATION, threeFamilies)).isEqualTo(3 * DUTY_PER_LINE);

        // El mismo código con más detalle del que cabe en el H7 sigue siendo una única subpartida.
        List<Line> sameSubheadingWithDetail = List.of(productWithTariffLine("6104199010", 1, 1_000),
                productWithTariffLine("610419 90 20", 1, 1_000), productWithTariffLine("6104.19.90.90", 1, 1_000));

        assertThat(dutyOf(EU_DESTINATION, sameSubheadingWithDetail)).isEqualTo(DUTY_PER_LINE);
    }

    /**
     * <b>Regla:</b> un envío de muchas familias paga una línea por familia.
     *
     * <p>Es el pedido típico de la tienda y la comprobación de que el conteo escala: cinco familias
     * (vaqueros, camisetas, zapatos, trajes y perfume) son cinco líneas → 15 EUR. Contando artículos serían
     * trece → 39 EUR. Sostiene [DA] art. 1(61) y la [GUÍA] §3.3.1.
     */
    @Test
    @DisplayName("un envío con muchas familias paga una línea por familia, no por artículo")
    void aShipmentOfManyFamiliesPaysOneLinePerFamily() {
        List<Line> order = List.of(productWithTariffLine(HS_VAQUEROS, 5, 1_000),
                productWithTariffLine(TSHIRTS_HS, 3, 1_000), productWithTariffLine(SHOES_HS, 1, 1_000),
                productWithTariffLine(WOMENS_SUITS_HS, 3, 1_000), productWithTariffLine(HS_PERFUME, 1, 1_000));

        assertThat(dutyOf(EU_DESTINATION, order)).isEqualTo(5 * DUTY_PER_LINE);
    }

    /**
     * <b>Regla:</b> sin clasificación arancelaria no se puede agrupar, así que cada producto es su propia
     * línea.
     *
     * <p>[DA] art. 1(61) condiciona la agrupación a «<i>sharing the same tariff classification</i>»: sin
     * código no hay nada que compartir. Agrupar dos productos sin clasificar sería atribuirles una partida
     * que nadie ha verificado, y de esa declaración responde el declarante ([GUÍA] §3.4.5, pág. 20: «<i>The
     * declarant is therefore responsible for the customs debt</i>»).
     *
     * <p>El criterio conservador cobra de más en el peor caso, nunca de menos: una línea sin cubrir la
     * pagaría el comercio al despachar. Un código de menos de 6 dígitos no llega a subpartida y se trata
     * igual que la ausencia de código.
     */
    @Test
    @DisplayName("un producto sin código HS cuenta como línea propia y no se agrupa con nadie")
    void aProductWithoutHsCodeCountsAsItsOwnLine() {
        List<Line> order = List.of(productWithTariffLine(null, 1, 1_000), productWithTariffLine("", 1, 1_000),
                productWithTariffLine("123", 1, 1_000), productWithTariffLine(HS_VAQUEROS, 1, 1_000));

        assertThat(dutyOf(EU_DESTINATION, order)).isEqualTo(4 * DUTY_PER_LINE);
    }

    /**
     * <b>Regla:</b> una cantidad grande de la misma referencia sigue siendo una sola línea.
     *
     * <p>Es la consecuencia extrema de «<i>irrespective of the quantity</i>» ([GUÍA] §3.3.1, pág. 12):
     * doscientas unidades de un mismo artículo pagan 3 EUR, igual que una.
     *
     * <p>La segunda parte cubre el guardarraíl del código: {@code CustomsDutyLinesService.MAX_UNITS} acota a
     * 10.000 las unidades que se expanden en memoria para repartir en bultos. El conteo de líneas no se
     * altera. <b>Ojo:</b> por encima de ese tope el valor del bulto sí queda truncado (ver el informe), pero
     * el carrito limita la cantidad por línea muy por debajo, así que es defensa en profundidad frente a una
     * petición manipulada, no una ruta real.
     */
    @Test
    @DisplayName("una cantidad grande de la misma referencia sigue siendo una única línea")
    void aLargeQuantityIsStillASingleLine() {
        // 20 camisetas de 100 g caben en un bulto: UNA línea, no veinte.
        assertThat(dutyOf(EU_DESTINATION, List.of(productWithTariffLine(TSHIRTS_HS, 20, 50)))).isEqualTo(DUTY_PER_LINE);
        // 200 son 20 kg: 10 bultos de 2 kg, y cada bulto declara su línea (13-dic-2026). Diez derechos, no 200.
        assertThat(dutyOf(EU_DESTINATION, List.of(productWithTariffLine(TSHIRTS_HS, 200, 50))))
                .isEqualTo(10 * DUTY_PER_LINE);

        // Cantidad absurda (50.000 × 100 g = 5.000 kg): no revienta el proceso y cuenta bultos hasta pasar el
        // tope de 200 por pedido. Un pedido así no se cotiza (FulfillmentRouter.cotizarBultos), así que no se
        // puede comprar: lo que importa es que no se cobre de menos ni se agote la memoria.
        assertThat(dutyOf(EU_DESTINATION, List.of(productWithTariffLine(TSHIRTS_HS, 50_000, 1))))
                .isGreaterThan(200 * DUTY_PER_LINE);
    }

    /* ==================== La franquicia de 150 EUR ==================== */

    /**
     * <b>Regla:</b> el umbral es «no excede», así que 150,00 EUR EXACTOS siguen DENTRO del régimen de bajo
     * valor.
     *
     * <p>[REG] art. 2: «<i>a consignment the intrinsic value of which <b>does not exceed</b> a total of
     * EUR 150</i>». La [GUÍA] lo repite en §2.1, pág. 5 («<i>an intrinsic value <b>not exceeding</b>
     * EUR 150 per consignment</i>») y en §3.3.1, pág. 12 («<i>does not exceed EUR 150</i>»).
     *
     * <p>Es decir: la comparación es <b>estricta sobre el exceso</b> ({@code valor > 150}), no
     * {@code valor >= 150}. En el borde exacto se cobra el derecho de 3 EUR; un céntimo por encima ya no
     * aplica el importe fijo, sino el arancel normal del TARIC según la clasificación.
     */
    @Test
    @DisplayName("la franquicia es «no excede»: 150,00 EUR exactos siguen dentro del régimen de bajo valor")
    void theAllowanceUsesStrictComparison() {
        CustomsValuation justBelow = evaluate(EU_DESTINATION,
                List.of(productWithTariffLine(HS_VAQUEROS, 1, ALLOWANCE - 1)));
        assertThat(justBelow.deMinimisExceeded()).isFalse();
        assertThat(justBelow.handlingFeeCents()).isEqualTo(DUTY_PER_LINE);

        // El borde exacto: 150,00 EUR NO exceden 150,00 EUR.
        CustomsValuation atTheEdge = evaluate(EU_DESTINATION,
                List.of(productWithTariffLine(HS_VAQUEROS, 1, ALLOWANCE)));
        assertThat(atTheEdge.deMinimisExceeded()).isFalse();
        assertThat(atTheEdge.handlingFeeCents()).isEqualTo(DUTY_PER_LINE);

        // Un céntimo por encima: fuera del régimen, no se aplica el importe fijo de 3 EUR.
        CustomsValuation justAbove = evaluate(EU_DESTINATION,
                List.of(productWithTariffLine(HS_VAQUEROS, 1, ALLOWANCE + 1)));
        assertThat(justAbove.deMinimisExceeded()).isTrue();
        assertThat(justAbove.handlingFeeCents()).isZero();
    }

    /**
     * <b>Regla:</b> el valor intrínseco son los bienes, y NO incluye el transporte.
     *
     * <p>[DA] art. 1(48), citado literalmente en la [GUÍA] §3.3.1, pág. 11: para mercancías comerciales es
     * «<i>the price of the goods themselves when sold for export to the customs territory of the Union,
     * <b>excluding transport and insurance costs</b>, unless they are included in the price and not
     * separately indicated on the invoice, and any other taxes and charges</i>».
     *
     * <p>Aquí se comprueba en el desglose real del checkout: un pedido de 150,00 EUR de mercancía con 50,00
     * de envío declara 150,00 —no 200,00— y por tanto sigue dentro de la franquicia y paga sus 3 EUR. Si el
     * envío entrase en el valor declarado, este pedido se saldría del régimen y se cobraría de más.
     */
    @Test
    @DisplayName("el valor intrínseco excluye el transporte: el envío no empuja el pedido fuera de la franquicia")
    void theIntrinsicValueExcludesTransport() {
        List<Line> order = List.of(productWithTariffLine(HS_VAQUEROS, 1, ALLOWANCE));
        List<DutyParcel> parcels = dutyLines.parcelsOf(order);

        CheckoutTotals totales = checkoutTotals.compute(EU_DESTINATION, null, ALLOWANCE, 5_000, parcels);

        assertThat(totales.customs().declaredValueCents()).isEqualTo(ALLOWANCE);
        assertThat(totales.customs().deMinimisExceeded()).isFalse();
        assertThat(totales.customsHandlingCents()).isEqualTo(DUTY_PER_LINE);
    }

    /* ==================== Alcance de la norma ==================== */

    /**
     * <b>Regla:</b> la norma NO excluye alcohol, perfumes ni tabaco — al contrario, los incorpora.
     *
     * <p>Es el matiz que más fácilmente se implementaría al revés, porque el antiguo artículo 24 del
     * Reglamento (CE) n.º 1186/2009 <i>excluía</i> esas categorías de la franquicia. La [GUÍA] §3.1, pág. 6,
     * lo invierte de forma expresa: «<i>The EUR 3 customs duty <b>applies to</b> the goods indicated in the
     * former Article 24 DRR: alcoholic products, perfumes and toilet waters and tobacco or tobacco
     * products</i>».
     *
     * <p>Por eso el código no tiene —ni debe tener— lista de categorías excluidas: perfume, licor y tabaco
     * cuentan como tres líneas normales y corrientes.
     */
    @Test
    @DisplayName("alcohol, perfume y tabaco no están excluidos: cuentan como cualquier otra línea")
    void alcoholPerfumeAndTobaccoAreNotExcluded() {
        List<Line> order = List.of(productWithTariffLine(HS_PERFUME, 1, 2_000),
                productWithTariffLine(LIQUOR_HS, 1, 2_000), productWithTariffLine(TOBACCO_HS, 1, 2_000));

        assertThat(dutyOf(EU_DESTINATION, order)).isEqualTo(3 * DUTY_PER_LINE);
    }

    /**
     * <b>Regla:</b> fuera del territorio aduanero de la Unión no hay derecho temporal.
     *
     * <p>[REG] art. 2 lo circunscribe a las mercancías importadas en la Unión, y la [GUÍA] §3.2.1, pág. 7,
     * exige que la venta a distancia tenga por destino «<i>a customer in the Union customs territory</i>».
     * Un envío a Estados Unidos se rige por su propio régimen de importación.
     *
     * <p>En el modelo esto no se codifica con una lista de países de la UE, sino con el dato de la regla del
     * destino: {@code per_article_fee_amount = 0} significa «este país no tiene derecho por línea». Cambiar
     * el alcance de la norma es un UPDATE, no un despliegue.
     */
    @Test
    @DisplayName("un destino fuera de la UE no paga el derecho temporal aunque lleve varias líneas")
    void aDestinationOutsideTheEuDoesNotPayTheTemporaryDuty() {
        List<Line> order = List.of(productWithTariffLine(HS_VAQUEROS, 1, 1_000),
                productWithTariffLine(TSHIRTS_HS, 1, 1_000), productWithTariffLine(SHOES_HS, 1, 1_000));

        assertThat(dutyOf(NON_EU_DESTINATION, order)).isZero();
        assertThat(dutyOf(EU_DESTINATION, order)).isEqualTo(3 * DUTY_PER_LINE);
    }

    /* ==================== Envío repartido en varios bultos ==================== */

    /**
     * <b>Regla:</b> cada envío lleva su propia declaración, así que cada bulto cuenta y paga SUS líneas.
     *
     * <p>[GUÍA] §3.3.1, pág. 11, sobre la definición de «consignment»: «<i>goods dispatched by the same
     * consignor to the same consignee that were ordered and shipped separately, even if arriving on the same
     * day but as separate parcels, should be considered as <b>separate consignments</b></i>». Y el TJUE, en
     * el asunto <b>C-7/08 <i>Har Vaessen Douane Service</i></b> (citado en la [GUÍA] §3.2.3, pág. 9),
     * sostiene que en envíos agrupados «<i>each consignment is to be considered separately</i>».
     *
     * <p>Consecuencia práctica: cuando el tope del canal de transporte obliga a partir la mercancía, la misma
     * subpartida que viaja en dos paquetes se declara dos veces y paga 3 EUR en cada uno. No es un cargo
     * duplicado por error: son dos declaraciones distintas.
     */
    @Test
    @DisplayName("cuando el envío se parte en varios bultos, cada bulto declara y paga sus propias líneas")
    void eachParcelDeclaresAndPaysItsOwnLines() {
        List<Line> order = List.of(productWithTariffLine(HS_VAQUEROS, 2, 1_000));

        // En un solo bulto: una línea, un derecho.
        assertThat(dutyOf(EU_DESTINATION, order)).isEqualTo(DUTY_PER_LINE);

        // El canal solo admite una unidad por bulto: dos declaraciones, cada una con su línea.
        limitParcels(1, 0);
        List<DutyParcel> parcels = dutyLines.parcelsOf(order);
        assertThat(parcels).hasSize(2);
        assertThat(parcels).allSatisfy(parcel -> assertThat(parcel.tariffLines()).isEqualTo(1));
        assertThat(dutyOf(EU_DESTINATION, order)).isEqualTo(2 * DUTY_PER_LINE);
    }

    /**
     * <b>Regla:</b> el tope de valor del canal de transporte y la franquicia aduanera son cosas distintas y
     * no deben confundirse.
     *
     * <p>El canal BPA contratado admite hasta 155 USD por bulto; la franquicia aduanera son 150 EUR de valor
     * intrínseco. Son magnitudes independientes: la primera es un límite comercial del transportista, la
     * segunda un umbral legal. Este test fija el comportamiento en el caso en que el tope del canal NO llega
     * a partir el pedido, que es donde ambos criterios coinciden y el resultado es indiscutible: un pedido de
     * 140,00 EUR cabe en un bulto y está por debajo de la franquicia → paga sus líneas.
     *
     * <p>El caso en que el tope del canal SÍ parte un pedido que supera la franquicia está documentado —y
     * cuestionado— en {@link #allowanceMeasuredPerParcelInsteadOfPerShipment()}.
     */
    @Test
    @DisplayName("el tope del canal y la franquicia aduanera son umbrales distintos que no se confunden")
    void theChannelCapAndTheAllowanceAreDifferentThresholds() {
        limitParcels(0, 15_500);
        List<Line> order = List.of(productWithTariffLine(HS_VAQUEROS, 1, 7_000),
                productWithTariffLine(TSHIRTS_HS, 1, 7_000));

        List<DutyParcel> parcels = dutyLines.parcelsOf(order);
        assertThat(parcels).hasSize(1);

        CustomsValuation result = evaluate(EU_DESTINATION, order);
        assertThat(result.deMinimisExceeded()).isFalse();
        assertThat(result.handlingFeeCents()).isEqualTo(2 * DUTY_PER_LINE);
    }

    /* ==================== Discrepancia documentada ==================== */

    /**
     * <b>DISCREPANCIA ENTRE LA NORMA Y EL CÓDIGO — no arreglar sin decidir antes.</b>
     *
     * <p><b>Qué dice la norma.</b> La franquicia de 150 EUR se mide <b>por envío</b> («<i>per
     * consignment</i>», [GUÍA] §2.1, pág. 5), y un «consignment» es, según el art. 5(35) del código aduanero
     * reformado recogido en la [GUÍA] §3.3.1, pág. 11, las mercancías «<i>conveyed by one consignor to one
     * consignee, by the same means of transport …, <b>under the same transport contract</b></i>». Varios
     * bultos que viajan bajo un mismo contrato de transporte son, por tanto, UN envío, y su valor se suma.
     * La [GUÍA] solo los considera envíos separados cuando fueron «<i>ordered and shipped separately</i>» o
     * «<i>dispatched separately</i>» — no cuando es el transportista quien parte una única expedición.
     * Además, la cláusula antiabuso del art. 243(5) UCC-IA ([GUÍA] §3.2.3, pág. 9) existe justamente para que
     * la aduana recomponga las expediciones fraccionadas.
     *
     * <p><b>Qué hace el código.</b> {@code CustomsValuationService.valuate} evalúa la franquicia
     * <b>bulto a bulto</b> ({@code bultos.stream().anyMatch(b -> exceedsDeMinimis(r, b.valueCents()))}).
     * Un pedido de 300,00 EUR que el tope de valor del canal parte en dos bultos de 150,00 se considera
     * DENTRO de la franquicia en ambas declaraciones: se cobran 2 × 3 EUR de derecho fijo y
     * {@code deMinimisExceeded} devuelve false. Bajo la lectura por envío, ese pedido supera los 150 EUR y no
     * le corresponde el importe fijo, sino el arancel normal del TARIC más el despacho formal.
     *
     * <p><b>Señal interna de que algo no cuadra.</b> El javadoc de {@code ParcelSplitter} afirma lo
     * contrario de lo que hace hoy la valoración: «<i>Nunca se parte para que cada envío quede por debajo del
     * umbral de minimis del destino: eso es fraccionamiento artificial, está prohibido en la UE … El umbral
     * se sigue evaluando sobre el valor del pedido completo</i>». Los dos ficheros ya no dicen lo mismo.
     *
     * <p><b>Qué hay que decidir.</b> Si los bultos de un pedido viajan bajo un único contrato de transporte
     * —que es lo habitual al crear varias guías de una misma expedición—, la franquicia debería medirse sobre
     * el valor del pedido y este test debería pasar. Si el transportista los tramita como expediciones
     * independientes, la lectura actual es defendible y lo que hay que corregir es el javadoc de
     * {@code ParcelSplitter}. Es una pregunta para YunExpress, no para el código: el riesgo de equivocarse es
     * una liquidación por debajo de lo debido, con la deuda aduanera a cargo del declarante ([GUÍA] §3.4.5).
     */
    @Test
    @Disabled("DISCREPANCIA: la franquicia se mide por bulto y la norma la mide por envío (mismo contrato de "
            + "transporte). Verificado el 14-ago-2026 al retirar este @Disabled: deMinimisExceeded devuelve "
            + "false para un pedido de 300 EUR partido en dos bultos de 150. Pendiente de confirmar con el "
            + "transportista si cada bulto es una expedición independiente; ver el javadoc del test.")
    @DisplayName("la franquicia debería medirse sobre el envío completo, no bulto a bulto")
    void allowanceMeasuredPerParcelInsteadOfPerShipment() {
        // El tope de valor del canal (155 USD) parte el pedido en dos bultos de 150,00 EUR.
        limitParcels(0, 15_500);
        List<Line> order = List.of(productWithTariffLine(HS_VAQUEROS, 1, ALLOWANCE),
                productWithTariffLine(TSHIRTS_HS, 1, ALLOWANCE));

        List<DutyParcel> parcels = dutyLines.parcelsOf(order);
        assertThat(parcels).hasSize(2);

        CustomsValuation result = evaluate(EU_DESTINATION, order);

        // El pedido vale 300,00 EUR: como envío único supera la franquicia de 150,00.
        assertThat(intrinsicValue(order)).isEqualTo(2 * ALLOWANCE);
        assertThat(result.deMinimisExceeded()).isTrue();
        // Y por encima de la franquicia no corresponde el importe fijo de 3 EUR por línea.
        assertThat(result.handlingFeeCents()).isZero();
    }

    /**
     * <b>Regla:</b> sin mercancía no hay envío, no hay declaración y no hay derecho que cobrar.
     *
     * <p>Complemento defensivo de [REG] art. 2: el derecho se devenga «<i>per item in a consignment</i>», y
     * sin envío no hay ni una cosa ni la otra.
     */
    @Test
    @DisplayName("sin líneas no hay bultos que declarar ni derecho que cobrar")
    void withoutLinesThereIsNoDutyToCharge() {
        assertThat(dutyLines.parcelsOf(List.of())).isEmpty();
        assertThat(dutyLines.parcelsOf(null)).isEmpty();
        assertThat(valuation.valuate(EU_DESTINATION, 0, 0, new ArrayList<>()).handlingFeeCents()).isZero();
    }

    /* ==================== Destinos SIN franquicia (v153) ==================== */

    /** Marca el país como destino sin franquicia y con la política de rechazo, igual que hace la v153. */
    private void markWithoutAllowance(String country) {
        jdbcTemplate.update("UPDATE country_customs_rule SET de_minimis_applies = false, "
                + "over_threshold_policy = 'BLOCK' WHERE country_code = ?", country);
    }

    /**
     * <b>Regla:</b> un destino sin franquicia no tiene ningún importe por debajo del cual se pueda vender.
     *
     * <p>Estados Unidos suspendió la suya de 800 USD —de forma indefinida y para todos los orígenes desde el
     * 24-jun-2026, y de ley desde el 1-jul-2027—, así que cualquier envío exige entrada formal con
     * aranceles. Antes de la v153 esto no se cumplía: «sin franquicia» y «franquicia sin averiguar» se
     * escribían las dos como {@code de_minimis_amount = 0} y el cálculo solo entendía la segunda, de modo
     * que ni se cobraba arancel ni se bloqueaba el pedido. En DDP esa diferencia la pagaba el comercio.
     *
     * <p>El caso de un dólar es el que importa: con la lectura antigua pasaba, y con esta no.
     */
    @Test
    @DisplayName("un destino sin franquicia rechaza cualquier pedido, por pequeño que sea")
    void destinationWithoutAllowanceRejectsAnyOrder() {
        markWithoutAllowance(NON_EU_DESTINATION);

        assertThat(evaluate(NON_EU_DESTINATION, List.of(productWithTariffLine(HS_VAQUEROS, 1, 1_00))).blocked())
                .isTrue();
        assertThat(evaluate(NON_EU_DESTINATION, List.of(productWithTariffLine(HS_VAQUEROS, 1, 500_00))).blocked())
                .isTrue();
    }

    /**
     * <b>Regla:</b> la marca de «sin franquicia» no toca a los países que sí la tienen.
     *
     * <p>Es la prueba de que el cambio es acotado: la Unión Europea sigue cobrando su derecho por línea por
     * debajo de 150 EUR y sigue vendiendo. Si esto se rompiera, la corrección de un destino habría cerrado
     * los otros veintisiete.
     */
    @Test
    @DisplayName("marcar un destino sin franquicia no altera a los que sí la tienen")
    void markingADestinationWithoutAllowanceDoesNotAlterTheOthers() {
        markWithoutAllowance(NON_EU_DESTINATION);

        CustomsValuation ue = evaluate(EU_DESTINATION, List.of(productWithTariffLine(HS_VAQUEROS, 2, 1_000)));
        assertThat(ue.blocked()).isFalse();
        assertThat(ue.handlingFeeCents()).isEqualTo(DUTY_PER_LINE);
    }
}
