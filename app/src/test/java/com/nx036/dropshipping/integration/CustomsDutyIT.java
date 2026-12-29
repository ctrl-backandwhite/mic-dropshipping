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
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Certificación CALC-ADU: el dinero que se cobra por el despacho de aduana, comprobado AL CÉNTIMO contra
 * un importe calculado a mano y contra los umbrales REALES de la base de datos.
 *
 * <p><b>Por qué existe esta clase.</b> El derecho temporal de 5 EUR de la Unión Europea estuvo semanas
 * cobrándose POR PRODUCTO en vez de POR PARTIDA ARANCELARIA con la suite entera en verde: había pruebas de
 * que «se cobraba algo», ninguna de «se cobraba ESTO». Aquí no se comprueba que el cálculo devuelva un
 * número, sino que devuelve EXACTAMENTE el número que sale de aplicar la norma a mano.
 *
 * <p><b>Desde la v187 (12-nov-2026) el importe por línea son 5 EUR</b>: 3 del derecho fijo de la Unión más
 * 2 de la tasa de gestión de paquetes, que es lo que el transportista precobra. La mecánica es la misma.
 *
 * <p><b>Las tres cifras de referencia</b> (con la tasa sembrada EUR = 0,92 USD, {@code currency_rate}):
 * <ul>
 *   <li>Derecho por línea: 5 EUR / 0,92 = 5,4348 USD → <b>543 céntimos USD</b>.</li>
 *   <li>Franquicia UE: 150 EUR / 0,92 = 163,0435 USD → <b>16.304 céntimos USD</b>.</li>
 *   <li>Límites del canal contratado (BPA de YunExpress): <b>2.000 g</b> y <b>15.500 céntimos</b>, los
 *       mismos que {@code infra/docker/.env} pone en producción.</li>
 * </ul>
 *
 * <p><b>Semillas.</b> {@code BaseIntegration} vacía TODAS las tablas antes de cada test, incluidas
 * {@code country_customs_rule} y {@code currency_rate}, que son datos de migración y no de negocio. Se
 * reponen releyendo las propias migraciones (ver {@link #restoreMigrationSeeds()}), nunca
 * copiándolas a mano: si mañana una migración cambia un umbral, estos casos siguen valiendo.
 */
@TestPropertySource(properties = {
        // Límites REALES del canal contratado. Sin ellos (por defecto 0 = sin límite) todo viajaría en un
        // solo bulto y el reparto —que es lo que decide cuántas veces se cobra el derecho— no se probaría.
        "nexadrop.yunexpress.max-parcel-weight-grams=2000", "nexadrop.yunexpress.max-parcel-value-cents=15500",
        "nexadrop.yunexpress.max-parcel-units=0"})
@Tag("customs")
@Tag("shipping")
@Tag("orders")
class CustomsDutyIT extends BaseIntegration {

    /** Los 27 Estados miembros: lista LEGAL, no un importe. Solo ellos llevan el derecho de 5 EUR. */
    private static final Set<String> UE_27 = Set.of("AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR", "DE",
            "GR", "HU", "IE", "IT", "LV", "LT", "LU", "MT", "NL", "PL", "PT", "RO", "SK", "SI", "ES", "SE");

    /** Subpartidas del Sistema Armonizado usadas en los casos (6 dígitos = lo que declara el H7). */
    private static final String TSHIRTS_HS = "610910";
    private static final String HS_JEANS = "620342";
    private static final String HS_ANORAKS = "610419";

    private static final Pattern MIGRATION_VERSION = Pattern.compile("schema-v(\\d+)");

    @Autowired
    private CustomsDutyLinesService customsLines;
    @Autowired
    private CustomsValuationService valuation;
    @Autowired
    private CheckoutTotalsService checkoutTotals;
    @Autowired
    private CurrencyRateService currencies;

    @BeforeEach
    void reloadCalculationSeeds() {
        restoreMigrationSeeds();
        // La caché de divisas (TTL 5 min) se calentó al arrancar el contexto y no se entera del TRUNCATE.
        // `overrideRate` es el único punto público que la refresca; el valor es el mismo (USD = 1), así que
        // la operación es neutra y deja la caché exactamente igual que la tabla recién repuesta.
        currencies.overrideRate("USD", BigDecimal.ONE);
    }

    /* ==================================================================================
     * 1. El derecho de 5 EUR: por PARTIDA ARANCELARIA y por BULTO
     * ================================================================================== */

    @Test
    @DisplayName("Un pedido con una sola referencia a España paga UN derecho de 5 EUR (543 céntimos USD)")
    void aSingleReferencePaysASingleDuty() {
        List<DutyParcel> parcels = customsLines.parcelsOf(List.of(line(TSHIRTS_HS, 1, 1000, 500)));

        assertThat(parcels).hasSize(1);
        assertThat(parcels.get(0).tariffLines()).isEqualTo(1);

        CustomsValuation v = valuation.valuate("ES", 1000, 0, parcels);

        // 5 EUR ÷ 0,92 = 5,4348 USD → 543 céntimos. Ni 500 (tratar el euro como dólar) ni 5 (confundir
        // unidades): el importe exacto, y comprobado además contra la tasa que hay en la tabla.
        assertThat(v.handlingFeeCents()).isEqualTo(543);
        assertThat(v.handlingFeeCents()).isEqualTo(toUsdCents(new BigDecimal("5.00"), "EUR"));
        assertThat(v.deMinimisExceeded()).isFalse();
        assertThat(v.blocked()).isFalse();
    }

    @Test
    @DisplayName("Cinco unidades de la misma referencia son UNA línea: 543 céntimos, no 2.715")
    void quantityDoesNotMultiplyTheDuty() {
        List<DutyParcel> parcels = customsLines.parcelsOf(List.of(line(TSHIRTS_HS, 5, 200, 300)));

        assertThat(parcels).hasSize(1);
        assertThat(parcels.get(0).tariffLines()).isEqualTo(1);
        assertThat(valuation.valuate("ES", 1000, 0, parcels).handlingFeeCents()).isEqualTo(543);
    }

    @Test
    @DisplayName("Productos DISTINTOS con la misma subpartida HS6 son UNA sola línea: 5 EUR, no 15")
    void differentProductsWithTheSameSubheadingAreOneLine() {
        // El ejemplo de la propia guía de la Comisión: anorak, cortavientos y cazadora comparten la
        // subpartida 6104 19 y pagan 5 EUR EN TOTAL. Contarlos como tres productos cobraba 15 EUR.
        List<DutyParcel> parcels = customsLines.parcelsOf(List.of(line(HS_ANORAKS + "0000", 1, 300, 400),
                line(HS_ANORAKS + "9010", 1, 300, 400), line(HS_ANORAKS, 1, 300, 400)));

        assertThat(parcels).hasSize(1);
        assertThat(parcels.get(0).tariffLines()).isEqualTo(1);
        assertThat(valuation.valuate("ES", 900, 0, parcels).handlingFeeCents()).isEqualTo(543);
    }

    @Test
    @DisplayName("Muchas referencias distintas con el mismo HS6 siguen siendo UNA línea (543)")
    void manyReferencesWithTheSameHs6AreStillOneLine() {
        List<Line> lines = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            lines.add(line(TSHIRTS_HS, 2, 100, 100));
        }
        List<DutyParcel> parcels = customsLines.parcelsOf(lines);

        assertThat(parcels).hasSize(1);
        assertThat(parcels.get(0).tariffLines()).isEqualTo(1);
        assertThat(valuation.valuate("ES", 1600, 0, parcels).handlingFeeCents()).isEqualTo(543);
    }

    @Test
    @DisplayName("Dos subpartidas distintas son dos líneas: 10 EUR exactos")
    void twoDifferentSubheadingsAreTwoLines() {
        List<DutyParcel> parcels = customsLines
                .parcelsOf(List.of(line(TSHIRTS_HS, 3, 200, 200), line(HS_JEANS, 2, 500, 400)));

        assertThat(parcels.get(0).tariffLines()).isEqualTo(2);
        assertThat(valuation.valuate("ES", 1600, 0, parcels).handlingFeeCents()).isEqualTo(dutyOf(2));
    }

    @Test
    @DisplayName("Un producto SIN código HS cuenta como línea propia (se cobra de más, nunca de menos)")
    void aProductWithoutHsCodeIsItsOwnLine() {
        List<DutyParcel> parcels = customsLines
                .parcelsOf(List.of(line(TSHIRTS_HS, 1, 300, 200), line(null, 1, 300, 200)));

        assertThat(parcels.get(0).tariffLines()).isEqualTo(2);
        assertThat(valuation.valuate("ES", 600, 0, parcels).handlingFeeCents()).isEqualTo(dutyOf(2));
    }

    @Test
    @DisplayName("Dos productos con un HS de menos de 6 dígitos NO se agrupan: dos líneas (10 EUR)")
    void anIncompleteHsCodeGroupsWithNobody() {
        // "6109" no llega a subpartida: no se puede afirmar que dos productos compartan clasificación, así
        // que cada uno declara por su cuenta. Cobrar de más es recuperable; infradeclarar, no.
        List<DutyParcel> parcels = customsLines
                .parcelsOf(List.of(line("6109", 1, 300, 200), line("6109", 1, 300, 200)));

        assertThat(parcels.get(0).tariffLines()).isEqualTo(2);
        assertThat(valuation.valuate("ES", 600, 0, parcels).handlingFeeCents()).isEqualTo(dutyOf(2));
    }

    @Test
    @DisplayName("Un HS con puntos o espacios se normaliza y SÍ agrupa: una línea (543)")
    void anHsCodeWithSeparatorsIsNormalized() {
        List<DutyParcel> parcels = customsLines.parcelsOf(List.of(line("6109.10.00", 1, 300, 200),
                line(" 6109 10 ", 1, 300, 200), line(TSHIRTS_HS, 1, 300, 200)));

        assertThat(parcels.get(0).tariffLines()).isEqualTo(1);
        assertThat(valuation.valuate("ES", 900, 0, parcels).handlingFeeCents()).isEqualTo(543);
    }

    @Test
    @DisplayName("Un carrito vacío no declara nada y no cobra derecho: 0 céntimos")
    void anEmptyCartIsNotChargedDuty() {
        List<DutyParcel> parcels = customsLines.parcelsOf(List.of());

        assertThat(parcels).isEmpty();

        CustomsValuation v = valuation.valuate("ES", 0, 0, parcels);
        assertThat(v.handlingFeeCents()).isZero();
        assertThat(v.deMinimisExceeded()).isFalse();

        CheckoutTotals totals = checkoutTotals.compute("ES", null, 0, 0, parcels);
        assertThat(totals.customsHandlingCents()).isZero();
        assertThat(totals.shippingCents()).isZero();
        assertThat(totals.taxCents()).isZero();
        assertThat(0 + totals.shippingCents() + totals.taxCents()).isZero();
    }

    /* ==================================================================================
     * 2. Reparto en bultos: los bordes exactos del canal (2 kg / 155 USD)
     * ================================================================================== */

    @Test
    @DisplayName("Peso EXACTO de 2 kg: un solo bulto y un solo derecho (543)")
    void theExactLimitWeightFitsInOneParcel() {
        List<DutyParcel> parcels = customsLines.parcelsOf(List.of(line(TSHIRTS_HS, 4, 100, 500)));

        assertThat(parcels).hasSize(1);
        assertThat(valuation.valuate("ES", 400, 0, parcels).handlingFeeCents()).isEqualTo(543);
    }

    @Test
    @DisplayName("2 kg más 4 g: se parte en dos bultos y el derecho se cobra DOS veces (10 EUR)")
    void oneExtraGramSplitsTheOrderAndDoublesTheDuty() {
        // 4 × 501 g = 2.004 g. El primer bulto admite tres unidades (1.503 g); la cuarta abre bulto nuevo.
        // Cada bulto lleva su propia declaración, así que cada uno paga su línea: 2 × 5 EUR = 10 EUR.
        List<DutyParcel> parcels = customsLines.parcelsOf(List.of(line(TSHIRTS_HS, 4, 100, 501)));

        assertThat(parcels).hasSize(2);
        assertThat(parcels).allMatch(b -> b.tariffLines() == 1);
        assertThat(valuation.valuate("ES", 400, 0, parcels).handlingFeeCents()).isEqualTo(dutyOf(2));
    }

    @Test
    @DisplayName("Valor EXACTO de 155 USD: un solo bulto (543)")
    void theExactLimitValueFitsInOneParcel() {
        List<DutyParcel> parcels = customsLines.parcelsOf(List.of(line(TSHIRTS_HS, 2, 7750, 400)));

        assertThat(parcels).hasSize(1);
        assertThat(parcels.get(0).valueCents()).isEqualTo(15500);
        assertThat(valuation.valuate("ES", 15500, 0, parcels).handlingFeeCents()).isEqualTo(543);
    }

    @Test
    @DisplayName("155 USD más 2 céntimos: dos bultos y dos derechos (10 EUR)")
    void oneExtraCentOfValueSplitsTheOrder() {
        List<DutyParcel> parcels = customsLines.parcelsOf(List.of(line(TSHIRTS_HS, 2, 7751, 400)));

        assertThat(parcels).hasSize(2);
        assertThat(valuation.valuate("ES", 15502, 0, parcels).handlingFeeCents()).isEqualTo(dutyOf(2));
    }

    @Test
    @DisplayName("Un artículo que por sí solo excede el bulto viaja igual y paga UN derecho (543)")
    void anItemThatDoesNotFitTheChannelTravelsAloneAndPaysOneLine() {
        List<DutyParcel> parcels = customsLines.parcelsOf(List.of(line(HS_JEANS, 1, 900, 2500)));

        assertThat(parcels).hasSize(1);
        assertThat(parcels.get(0).tariffLines()).isEqualTo(1);
        assertThat(valuation.valuate("ES", 900, 0, parcels).handlingFeeCents()).isEqualTo(543);
    }

    @Test
    @DisplayName("Sin peso declarado se asumen 500 g por unidad: cuatro caben, cinco no")
    void theMissingWeightIsAssumedToBeFiveHundredGrams() {
        assertThat(customsLines.parcelsOf(List.of(line(TSHIRTS_HS, 4, 100, 0)))).hasSize(1);

        List<DutyParcel> five = customsLines.parcelsOf(List.of(line(TSHIRTS_HS, 5, 100, 0)));
        assertThat(five).hasSize(2);
        assertThat(valuation.valuate("ES", 500, 0, five).handlingFeeCents()).isEqualTo(dutyOf(2));
    }

    @Test
    @DisplayName("Dos subpartidas repartidas en dos bultos: cada bulto declara SOLO lo que lleva")
    void eachParcelDeclaresItsOwnLines() {
        // Dos unidades de 1.100 g cada una: no caben juntas (2.200 > 2.000), así que va una por bulto y
        // cada bulto tiene UNA sola clasificación. Total 2 líneas = 10 EUR, no 4 líneas = 20 EUR.
        List<DutyParcel> parcels = customsLines
                .parcelsOf(List.of(line(TSHIRTS_HS, 1, 500, 1100), line(HS_JEANS, 1, 500, 1100)));

        assertThat(parcels).hasSize(2);
        assertThat(parcels).allMatch(b -> b.tariffLines() == 1);
        assertThat(valuation.valuate("ES", 1000, 0, parcels).handlingFeeCents()).isEqualTo(dutyOf(2));
    }

    /* ==================================================================================
     * 3. El umbral de minimis: el borde exacto, país por país
     * ================================================================================== */

    @Test
    @DisplayName("Hay 52 países con umbral configurado y ninguno lleva recargos de gestión")
    void theThresholdConfigurationIsAsExpected() {
        List<Map<String, Object>> rules = rulesWithThreshold();

        assertThat(rules).as("países con de_minimis_amount > 0").hasSize(52);

        // Todo el recargo de despacho es HOY el derecho por partida: si alguien siembra un handling fee o
        // un porcentaje, los importes de esta clase dejan de cuadrar y hay que revisar el cobro entero.
        for (Map<String, Object> r : rules) {
            String country = (String) r.get("country_code");
            assertThat(integer(r.get("handling_fee_cents"))).as("handling fijo de %s", country).isZero();
            assertThat(integer(r.get("handling_percent_bps"))).as("handling %% de %s", country).isZero();
            assertThat(integer(r.get("vat_prepay_percent_bps"))).as("prepago IVA de %s", country).isZero();
        }
    }

    @Test
    @DisplayName("Para CADA país con umbral: un céntimo por debajo queda DENTRO del régimen de bajo valor")
    void justBelowTheThresholdEveryCountryChargesAsExpected() {
        List<String> mismatches = new ArrayList<>();
        for (Map<String, Object> rule : rulesWithThreshold()) {
            String country = (String) rule.get("country_code");
            int threshold = thresholdInUsdCents(rule);
            int entitlement = dutyPerLineInUsdCents(rule);

            CustomsValuation v = valuation.valuate(country, threshold - 1, 0,
                    List.of(new DutyParcel(threshold - 1, 1)));

            note(mismatches, country, "umbral-1 debía quedar dentro", false, v.deMinimisExceeded());
            // La franquicia no bloquea aquí; el transportista puede, y son cosas distintas: en la UE no
            // acepta a partir de 155 USD, que con el euro por debajo de 1,033 se alcanza ANTES que los
            // 150 EUR de la norma. Ver `limiteDelTransportistaEnCentimosUsd`.
            note(mismatches, country, "bloqueo en umbral-1", carrierRejects(rule, threshold - 1), v.blocked());
            note(mismatches, country, "recargo con una línea", entitlement, v.handlingFeeCents());
        }
        assertThat(mismatches).as("países cuyo importe no cuadra").isEmpty();
    }

    @Test
    @DisplayName("Para CADA país: el importe EXACTAMENTE igual al umbral queda DENTRO («no excede»)")
    void theAmountExactlyEqualToTheThresholdStaysInside() {
        // Es el borde que más dinero mueve: la norma dice «whose intrinsic value does not exceed EUR 150»,
        // así que 150,00 € clavados son bajo valor. Un `>=` donde va un `>` bloquearía el pedido más
        // frecuente de todos y además le negaría el régimen simplificado sin motivo legal.
        List<String> mismatches = new ArrayList<>();
        for (Map<String, Object> rule : rulesWithThreshold()) {
            String country = (String) rule.get("country_code");
            int threshold = thresholdInUsdCents(rule);
            int entitlement = dutyPerLineInUsdCents(rule);

            CustomsValuation v = valuation.valuate(country, threshold, 0, List.of(new DutyParcel(threshold, 1)));

            note(mismatches, country, "umbral exacto debía quedar dentro", false, v.deMinimisExceeded());
            // Fiscalmente está DENTRO —«does not exceed»— y aun así el pedido puede no venderse: el
            // transportista rechaza «igual o mayor» que SU tope, y el borde exacto es justo el caso que
            // su condición nombra. Una cosa es que no haya que pagar impuestos y otra que alguien lo lleve.
            note(mismatches, country, "bloqueo en el umbral exacto", carrierRejects(rule, threshold), v.blocked());
            note(mismatches, country, "recargo en el umbral exacto", entitlement, v.handlingFeeCents());
        }
        assertThat(mismatches).as("países cuyo borde exacto no cuadra").isEmpty();
    }

    @Test
    @DisplayName("Para CADA país: un céntimo por encima del umbral queda FUERA y se bloquea antes de cobrar")
    void oneCentAboveTheThresholdIsOutsideAndBlocked() {
        List<String> mismatches = new ArrayList<>();
        for (Map<String, Object> rule : rulesWithThreshold()) {
            String country = (String) rule.get("country_code");
            int threshold = thresholdInUsdCents(rule);

            CustomsValuation v = valuation.valuate(country, threshold + 1, 0,
                    List.of(new DutyParcel(threshold + 1, 1)));

            note(mismatches, country, "umbral+1 debía quedar fuera", true, v.deMinimisExceeded());
            // Todas las reglas con umbral quedaron en BLOCK (migración v100/v101): la línea contratada no
            // despacha formalmente, así que aceptar el pedido sería cobrar algo que luego hay que devolver.
            note(mismatches, country, "umbral+1 debía bloquear", true, v.blocked());
            // Por encima de la franquicia NO se aplica el importe fijo, sino el arancel normal del TARIC:
            // el bulto excedido no suma derecho por línea.
            note(mismatches, country, "recargo por encima del umbral", 0, v.handlingFeeCents());
        }
        assertThat(mismatches).as("países cuyo borde superior no cuadra").isEmpty();
    }

    @Test
    @DisplayName("El umbral de la UE son 16.304 céntimos USD (150 EUR a 0,92) y el borde está ahí")
    void theEuThresholdIsSixteenThousandThreeHundredAndFour() {
        assertThat(toUsdCents(new BigDecimal("150.00"), "EUR")).isEqualTo(16304);

        assertThat(valuation.valuate("FR", 16304, 0, List.of(new DutyParcel(16304, 1))).deMinimisExceeded()).isFalse();
        assertThat(valuation.valuate("FR", 16305, 0, List.of(new DutyParcel(16305, 1))).deMinimisExceeded()).isTrue();
    }

    @Test
    @DisplayName("Un umbral en divisa no euro se convierte con la tasa: Canadá son 1.471 céntimos USD")
    void aThresholdInAnotherCurrencyIsEvaluatedInItsLegalCurrency() {
        // 20 CAD ÷ 1,36 = 14,705882… → 14,7059 USD → 1.470,59 céntimos → 1.471 (HALF_UP). El redondeo del
        // borde importa: con truncamiento serían 1.470 y un pedido de 1.471 se bloquearía sin motivo.
        assertThat(toUsdCents(new BigDecimal("20.00"), "CAD")).isEqualTo(1471);
        assertThat(valuation.valuate("CA", 1471, 0, List.of(new DutyParcel(1471, 1))).deMinimisExceeded()).isFalse();
        assertThat(valuation.valuate("CA", 1472, 0, List.of(new DutyParcel(1472, 1))).blocked()).isTrue();

        // Suiza: 62 CHF ÷ 0,91 = 68,1319 USD → 6.813 céntimos.
        assertThat(toUsdCents(new BigDecimal("62.00"), "CHF")).isEqualTo(6813);
        assertThat(valuation.valuate("CH", 6813, 0, List.of(new DutyParcel(6813, 1))).deMinimisExceeded()).isFalse();
        assertThat(valuation.valuate("CH", 6814, 0, List.of(new DutyParcel(6814, 1))).deMinimisExceeded()).isTrue();

        // Reino Unido: 135 GBP ÷ 0,79 = 170,8861 USD → 17.089 céntimos. Y NO lleva el derecho de 5 EUR.
        assertThat(toUsdCents(new BigDecimal("135.00"), "GBP")).isEqualTo(17089);
        CustomsValuation uk = valuation.valuate("GB", 17089, 0, List.of(new DutyParcel(17089, 1)));
        assertThat(uk.deMinimisExceeded()).isFalse();
        assertThat(uk.handlingFeeCents()).isZero();
    }

    @Test
    @DisplayName("El borde se mueve con el tipo de cambio: el mismo pedido cambia de lado si el euro sube")
    void theBoundaryMovesWithTheExchangeRate() {
        // 160,00 USD de valor intrínseco. Con EUR = 0,92 el umbral son 16.304 céntimos → DENTRO de la
        // franquicia. Se mira `deMinimisExceeded` y no `blocked` porque lo que este caso mide es el borde
        // FISCAL: el bloqueo lleva desde el 17-ago otra regla encima —el tope del transportista, 155 USD—
        // que a 160 USD salta siempre y taparía el movimiento que se quiere observar.
        assertThat(valuation.valuate("ES", 16000, 0, List.of(new DutyParcel(16000, 1))).deMinimisExceeded()).isFalse();

        // Con EUR = 0,95 el mismo umbral legal (150 EUR) vale 15.789 céntimos USD → el MISMO pedido queda
        // FUERA. No es un fallo: es que el borde está en euros y el cobro en dólares. Queda documentado
        // para que nadie lo lea como una regresión cuando cambie la cotización del día.
        currencies.overrideRate("EUR", new BigDecimal("0.95"));
        assertThat(toUsdCents(new BigDecimal("150.00"), "EUR")).isEqualTo(15789);
        assertThat(valuation.valuate("ES", 16000, 0, List.of(new DutyParcel(16000, 1))).deMinimisExceeded()).isTrue();
        // Y con cualquiera de las dos cotizaciones el transportista ya lo había rechazado por su cuenta:
        // 160 USD supera sus 155 USD. Que el pedido no se pueda vender no depende de la tasa del día.
        assertThat(valuation.valuate("ES", 16000, 0, List.of(new DutyParcel(16000, 1))).blocked()).isTrue();

        // Y el derecho por línea también se mueve: 5 EUR ÷ 0,95 = 5,2632 USD → 526 céntimos.
        assertThat(valuation.valuate("ES", 1000, 0, List.of(new DutyParcel(1000, 1))).handlingFeeCents())
                .isEqualTo(526);
    }

    @Test
    @DisplayName("Un país con umbral 0 por falta de dato no se evalúa y NO encarece el pedido")
    void aCountryWithoutConfiguredThresholdDoesNotRaisePrices() {
        // Costa Rica está sembrada con de_minimis 0 y de_minimis_applies = TRUE: el 0 significa «no lo
        // hemos configurado», no «no hay franquicia». Ni se marca excedido ni se recarga.
        //
        // Este caso usaba Estados Unidos hasta la v153. Ya no vale: allí el 0 pasó a significar «no hay
        // franquicia» de verdad (de_minimis_applies = FALSE) y el destino se bloquea, que es justo lo
        // contrario de lo que mide esta prueba. Si algún día se configura el umbral de Costa Rica, hay que
        // mover este caso a otro de los 32 destinos que siguen sin dato, no borrarlo: es el que impide que
        // «sin configurar» vuelva a leerse como «sin franquicia» y cierre países por sorpresa.
        CustomsValuation v = valuation.valuate("CR", 100_000, 0, List.of(new DutyParcel(100_000, 1)));

        assertThat(v.deMinimisExceeded()).isFalse();
        assertThat(v.blocked()).isFalse();
        assertThat(v.deMinimisLabel()).isEmpty();
    }

    @Test
    @DisplayName("Estados Unidos, sin franquicia desde la v153, se bloquea con cualquier importe")
    void theUnitedStatesIsBlockedForHavingNoAllowance() {
        // Contrapunto del caso anterior: mismo de_minimis 0, lectura opuesta. US y PR llevan
        // de_minimis_applies = FALSE, así que no hay tramo exento y la política BLOCK cierra la venta
        // tanto en un pedido de 1 USD como en uno de 1.000.
        assertThat(valuation.valuate("US", 100, 0, List.of(new DutyParcel(100, 1))).blocked()).isTrue();
        assertThat(valuation.valuate("US", 100_000, 0, List.of(new DutyParcel(100_000, 1))).blocked()).isTrue();
    }

    @Test
    @DisplayName("Un carrito de muchos artículos baratos que suma por encima del umbral también queda fuera")
    void theThresholdIsMeasuredOnTheTotalNotPerItem() {
        // 60 unidades de 3,00 USD = 180,00 USD. Ninguna se acerca al umbral; el acumulado sí lo pasa.
        // Sin bultos calculados, la valoración cae al valor del pedido completo, que es lo correcto aquí.
        CustomsValuation v = valuation.valuate("ES", 18_000, 0, List.of());

        assertThat(v.deMinimisExceeded()).isTrue();
        assertThat(v.blocked()).isTrue();
        assertThat(v.handlingFeeCents()).isZero();
    }

    /* ==================================================================================
     * 4. Quién lleva el derecho y quién no
     * ================================================================================== */

    @Test
    @DisplayName("Los 27 de la UE cobran el derecho por partida; ninguno se lo salta ni lo duplica")
    void allTwentySevenChargeTheDutyAndOnlyThem() {
        List<String> mismatches = new ArrayList<>();
        for (String country : UE_27) {
            CustomsValuation one = valuation.valuate(country, 5000, 0, List.of(new DutyParcel(5000, 1)));
            CustomsValuation three = valuation.valuate(country, 5000, 0, List.of(new DutyParcel(5000, 3)));
            note(mismatches, country, "una partida", 543, one.handlingFeeCents());
            note(mismatches, country, "tres partidas", dutyOf(3), three.handlingFeeCents());
        }
        assertThat(mismatches).as("países de la UE con importe incorrecto").isEmpty();

        // Y el derecho es EXCLUSIVO de los 27: ninguna otra fila de la tabla lo lleva sembrado.
        List<String> withDuty = jdbcTemplate.queryForList(
                "SELECT country_code FROM country_customs_rule WHERE per_article_fee_amount > 0", String.class);
        assertThat(withDuty).containsExactlyInAnyOrderElementsOf(UE_27);
    }

    @Test
    @DisplayName("Fuera de la UE-27 no hay derecho fijo: mismo pedido a Brasil o a Australia, 0 de recargo")
    void outsideTheEuThereIsNoFixedDuty() {
        List<DutyParcel> parcels = List.of(new DutyParcel(5000, 3));

        assertThat(valuation.valuate("BR", 5000, 0, parcels).handlingFeeCents()).isZero();
        assertThat(valuation.valuate("AU", 5000, 0, parcels).handlingFeeCents()).isZero();
        assertThat(valuation.valuate("GB", 5000, 0, parcels).handlingFeeCents()).isZero();
        assertThat(valuation.valuate("US", 5000, 0, parcels).handlingFeeCents()).isZero();
    }

    @Test
    @DisplayName("HALLAZGO Mónaco: mismo umbral de 150 EUR que la UE-27, pero sin el derecho de 5 EUR")
    void monacoHasTheUnionThresholdButNotItsDuty() {
        List<DutyParcel> parcels = List.of(new DutyParcel(5000, 2));

        CustomsValuation france = valuation.valuate("FR", 5000, 0, parcels);
        CustomsValuation monaco = valuation.valuate("MC", 5000, 0, parcels);

        // Mismo umbral legal…
        assertThat(monaco.deMinimisLabel()).isEqualTo(france.deMinimisLabel()).isEqualTo("150 EUR");
        // …y sin embargo un pedido idéntico cuesta 6,52 USD más en Francia que en Mónaco.
        assertThat(france.handlingFeeCents()).isEqualTo(dutyOf(2));
        assertThat(monaco.handlingFeeCents()).isZero();

        // Mónaco está en el territorio aduanero de la UE (unión aduanera con Francia) y sus envíos se
        // despachan como franceses: o le falta el derecho, o le sobra el umbral. Este test NO decide cuál
        // de las dos: fija la asimetría por escrito para que se resuelva como decisión de negocio y no
        // siga viva por descuido. El día que se corrija, este caso falla y obliga a mirarlo.
    }

    /* ==================================================================================
     * 5. Valor declarado y totales del checkout
     * ================================================================================== */

    @Test
    @DisplayName("El valor declarado es el intrínseco que paga el cliente, nunca el coste de compra")
    void theDeclaredValueIsWhatTheCustomerPays() {
        CustomsValuation v = valuation.valuate("ES", 12_345, 0, List.of(new DutyParcel(12_345, 1)));

        assertThat(v.declaredValueCents()).isEqualTo(12_345);
        assertThat(v.intrinsicValueCents()).isEqualTo(12_345);

        // Un intrínseco negativo (descuento mayor que el subtotal) se normaliza a 0, no se declara en
        // negativo ni se convierte en un recargo al revés.
        assertThat(valuation.valuate("ES", -500, 0, List.of()).declaredValueCents()).isZero();
    }

    @Test
    @DisplayName("El arancel y la tasa de la UE se suman al ENVÍO y también a la base imponible del IVA")
    void theDutyChargedToTheBuyerIsPartOfTheTaxBase() {
        getTaxRate("ES", 2100);

        // Subtotal descontado 100,00 $ + envío base 5,00 $. Aduana: un bulto con DOS partidas →
        // 2 × 5 EUR = 10 EUR (3 de arancel + 2 de tasa de gestión por partida), convertidos una vez y sumados
        // al envío.
        List<DutyParcel> parcels = List.of(new DutyParcel(10_000, 2));
        CheckoutTotals t = checkoutTotals.compute("ES", null, 10_000, 500, parcels);

        assertThat(t.taxRateBps()).isEqualTo(2100);
        assertThat(t.customsHandlingCents()).isEqualTo(dutyOf(2));
        assertThat(t.shippingBaseCents()).isEqualTo(500);
        assertThat(t.shippingCents()).isEqualTo(500 + dutyOf(2));
        // Anexo de la Comisión a las notas explicativas del IVA (6-oct-2026): el arancel y la tasa que se
        // le cobran al consumidor en la venta son contraprestación y forman parte de la base. IVA =
        // (10.000 + 500 + arancel) × 21 %. Hasta el 9-dic-2026 el arancel quedaba fuera y se cobraban
        // 2,28 $ de IVA de menos en este pedido. Ver docs/aduana/BASE-IVA-UE-2026-12-09.md.
        assertThat(t.taxCents()).isEqualTo(vatAt21(10_000 + 500 + dutyOf(2)));
        assertThat(10_000 + t.shippingCents() + t.taxCents())
                .isEqualTo(10_000 + 500 + dutyOf(2) + vatAt21(10_000 + 500 + dutyOf(2)));
    }

    @Test
    @DisplayName("El impuesto se redondea UNA sola vez y al alza en el medio céntimo exacto")
    void theTaxIsRoundedOnceAndHalfCentsRoundUp() {
        getTaxRate("ES", 2100);

        // 50 céntimos × 21% = 10,5 céntimos exactos → HALF_UP → 11. Es el único punto de redondeo: no se
        // redondea antes por línea ni se acumulan medios céntimos por el camino.
        CheckoutTotals t = checkoutTotals.compute("ES", null, 50, 0, List.of());
        assertThat(t.taxCents()).isEqualTo(11);
        assertThat(50 + t.shippingCents() + t.taxCents()).isEqualTo(61);

        // Un céntimo menos de base cae por debajo del medio céntimo y baja: 49 × 21% = 10,29 → 10.
        assertThat(checkoutTotals.compute("ES", null, 49, 0, List.of()).taxCents()).isEqualTo(10);
    }

    @Test
    @DisplayName("La vista previa y el cobro real dan el mismo importe: mismo servicio, mismas entradas")
    void thePreviewAndTheActualChargeMatch() {
        getTaxRate("ES", 2100);
        List<DutyParcel> parcels = List.of(new DutyParcel(7_777, 3));

        // CheckoutPreviewService (previsualización) y OrderUseCaseImpl (cobro) delegan los dos en este
        // mismo CheckoutTotalsService; lo que se comprueba aquí es que el cálculo es DETERMINISTA, que es
        // lo que hace que ambos coincidan al céntimo llamada tras llamada.
        CheckoutTotals previousOne = checkoutTotals.compute("ES", null, 7_777, 349, parcels);
        CheckoutTotals charge = checkoutTotals.compute("ES", null, 7_777, 349, parcels);

        assertThat(charge).isEqualTo(previousOne);
        int entitlement = dutyOf(3); // 3 partidas = 15,00 EUR, convertidos una sola vez
        assertThat(previousOne.customsHandlingCents()).isEqualTo(entitlement);
        assertThat(previousOne.shippingCents()).isEqualTo(349 + entitlement);
        assertThat(previousOne.taxCents()).isEqualTo(vatAt21(7_777 + 349 + entitlement));
        assertThat(7_777 + previousOne.shippingCents() + previousOne.taxCents())
                .isEqualTo(7_777 + 349 + entitlement + vatAt21(7_777 + 349 + entitlement));
    }

    @Test
    @DisplayName("Un país sin regla aduanera no altera nada: envío tal cual y sin recargo")
    void aCountryWithoutConfiguredRuleIsNeutral() {
        CustomsValuation v = valuation.valuate("ZW", 20_000, 0, List.of(new DutyParcel(20_000, 4)));

        assertThat(v.handlingFeeCents()).isZero();
        assertThat(v.deMinimisExceeded()).isFalse();
        assertThat(v.blocked()).isFalse();
        assertThat(v.declaredValueCents()).isEqualTo(20_000);
    }

    /* ==================================================================================
     * 6. Hallazgos abiertos (deshabilitados a propósito: documentan un cobro que hoy NO cuadra)
     * ================================================================================== */

    @Test
    @Disabled("HALLAZGO ABIERTO: con el tope de valor del canal (15.500 c) por debajo de la franquicia de "
            + "la UE (16.304 c), el pedido se parte en bultos ANTES de medir el umbral y el bloqueo por "
            + "superar los 150 EUR nunca llega a dispararse. Requiere decisión: medir el umbral sobre el "
            + "pedido completo (como dice el javadoc de ParcelSplitter) o sobre cada bulto. Se deja "
            + "escrito, no se 'arregla' desde el test.")
    @DisplayName("Un pedido de 200 EUR a España debería bloquearse aunque viaje en varios bultos")
    void anOrderAboveTheAllowanceShouldBeBlockedEvenIfSplit() {
        // 3 unidades de 70,00 USD = 210,00 USD de valor intrínseco, muy por encima de los 163,04 USD de
        // franquicia. El reparto por valor del canal (155 USD por bulto) deja dos bultos de 140 y 70, y
        // como el umbral se evalúa BULTO A BULTO, ninguno lo supera → no se bloquea y se cobra un pedido
        // que la línea contratada rechazará en destino.
        List<DutyParcel> parcels = customsLines.parcelsOf(List.of(line(HS_JEANS, 3, 7000, 400)));

        assertThat(parcels).hasSize(2);
        CustomsValuation v = valuation.valuate("ES", 21_000, 0, parcels);

        assertThat(v.deMinimisExceeded()).as("210 $ superan la franquicia de 163,04 $").isTrue();
        assertThat(v.blocked()).as("debería impedirse antes de cobrar").isTrue();
    }

    @Test
    @DisplayName("Constatación del reparto que provoca el hallazgo anterior (sin juzgarlo)")
    void splittingByValueKeepsEveryParcelBelowTheAllowance() {
        // Este caso SÍ corre: fija los hechos medibles del hallazgo para que no se pierdan. El pedido de
        // 210,00 $ se reparte en dos bultos y cada uno queda por debajo de los 16.304 céntimos, que es
        // exactamente lo que impide que el umbral se dispare.
        List<DutyParcel> parcels = customsLines.parcelsOf(List.of(line(HS_JEANS, 3, 7000, 400)));

        assertThat(parcels).hasSize(2);
        assertThat(parcels.stream().mapToInt(DutyParcel::valueCents).sum()).isEqualTo(21_000);
        assertThat(parcels).allMatch(b -> b.valueCents() <= 15_500);
        assertThat(parcels).allMatch(b -> b.valueCents() < toUsdCents(new BigDecimal("150.00"), "EUR"));
    }

    /* ==================================================================================
     * Utilidades
     * ================================================================================== */

    /**
     * Una línea de pedido lista para clasificar y pesar. Sin dimensiones ni batería: no influyen aquí.
     *
     * <p>Tampoco lleva descripción: lo que estos casos miden es el reparto en bultos y la agrupación por
     * subpartida, y dejarla fuera mantiene la partida como único criterio, que es justo lo que afirman.
     */
    private static Line line(String hs, int quantity, int unitPriceCents, int weightGrams) {
        return new Line(UUID.randomUUID(), hs, null, "CN", quantity, unitPriceCents, weightGrams, 0, 0, 0, false);
    }

    /** Las reglas con franquicia configurada, que son las que tienen borde que comprobar. */
    private List<Map<String, Object>> rulesWithThreshold() {
        return jdbcTemplate.queryForList("SELECT country_code, de_minimis_amount, de_minimis_currency, "
                + "per_article_fee_amount, per_article_fee_currency, over_threshold_policy, "
                + "handling_fee_cents, handling_percent_bps, vat_prepay_percent_bps, "
                + "carrier_max_amount, carrier_max_currency, carrier_max_alt_amount, carrier_max_alt_currency "
                + "FROM country_customs_rule WHERE active = TRUE AND de_minimis_amount > 0 " + "ORDER BY country_code");
    }

    /**
     * Valor a partir del cual el TRANSPORTISTA no acepta el paquete, en céntimos USD, o 0 si no tiene
     * límite. Manda el MENOR de los dos que publica, porque se alcanza antes.
     *
     * <p>No es la franquicia aduanera y no hay que confundirlos: la franquicia dice cuándo hay que pagar
     * impuestos, y esto dice cuándo el paquete <b>no se transporta en absoluto</b>. En la UE su condición
     * es «不接受等于和大于150欧元或155美金的包裹» —ni iguales ni mayores a 150 EUR o 155 USD—, así que es
     * más estricta que la norma por partida doble: rechaza el borde exacto y, con el euro por debajo de
     * 1,033 USD, el que manda de hecho es el de 155 USD.
     */
    private int carrierLimitInUsdCents(Map<String, Object> rule) {
        int principal = toUsdCents((BigDecimal) rule.get("carrier_max_amount"),
                (String) rule.get("carrier_max_currency"));
        int alternative = toUsdCents((BigDecimal) rule.get("carrier_max_alt_amount"),
                (String) rule.get("carrier_max_alt_currency"));
        if (principal <= 0) {
            return Math.max(0, alternative);
        }
        if (alternative <= 0) {
            return principal;
        }
        return Math.min(principal, alternative);
    }

    /** ¿Rechaza el transportista ese valor declarado? Su condición es «igual o mayor», no «mayor». */
    private boolean carrierRejects(Map<String, Object> rule, int valueUsdCents) {
        int limit = carrierLimitInUsdCents(rule);
        return limit > 0 && valueUsdCents >= limit;
    }

    private int thresholdInUsdCents(Map<String, Object> rule) {
        return toUsdCents((BigDecimal) rule.get("de_minimis_amount"), (String) rule.get("de_minimis_currency"));
    }

    /**
     * El derecho de N partidas en céntimos USD: 5 EUR × N, convertidos UNA vez (13-dic-2026). Convertir una
     * partida y multiplicar arrastraba el redondeo: tres partidas salían 1629 céntimos, que son 14,99 EUR.
     */
    private static int vatAt21(int baseCents) {
        return BigDecimal.valueOf(baseCents).multiply(new BigDecimal("0.21")).setScale(0, RoundingMode.HALF_UP)
                .intValue();
    }

    private int dutyOf(int tariffLines) {
        return toUsdCents(new BigDecimal("5.00").multiply(BigDecimal.valueOf(tariffLines)), "EUR");
    }

    private int dutyPerLineInUsdCents(Map<String, Object> rule) {
        return toUsdCents((BigDecimal) rule.get("per_article_fee_amount"),
                (String) rule.get("per_article_fee_currency"));
    }

    /**
     * Importe legal → céntimos USD, calculado AQUÍ y no pidiéndoselo al servicio que se está probando:
     * dividir por la tasa con 4 decimales (HALF_UP) y pasar a céntimos con otro HALF_UP. Una divisa que no
     * esté en {@code currency_rate} se interpreta como si ya viniera en dólares.
     */
    private int toUsdCents(BigDecimal amount, String currency) {
        if (amount == null || amount.signum() <= 0) {
            return 0;
        }
        BigDecimal enUsd = amount.setScale(4, RoundingMode.HALF_UP);
        if (currency != null && !currency.isBlank() && !"USD".equalsIgnoreCase(currency)) {
            BigDecimal rate = rateVsUsd(currency);
            if (rate != null) {
                enUsd = amount.divide(rate, 4, RoundingMode.HALF_UP);
            }
        }
        return enUsd.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).intValue();
    }

    /** Tasa de la divisa contra el dólar tal y como está en la tabla; null si esa divisa no está. */
    private BigDecimal rateVsUsd(String currency) {
        List<BigDecimal> rates = jdbcTemplate.queryForList(
                "SELECT rate_vs_usd FROM currency_rate WHERE UPPER(code) = UPPER(?)", BigDecimal.class, currency);
        return rates.isEmpty() ? null : rates.get(0);
    }

    private void getTaxRate(String country, int bps) {
        jdbcTemplate.update("INSERT INTO country_tax_rate (id, country_code, label, rate_bps, active) "
                + "VALUES (gen_random_uuid(), ?, ?, ?, TRUE) ON CONFLICT (country_code) DO UPDATE "
                + "SET rate_bps = EXCLUDED.rate_bps, active = TRUE", country, "IVA " + country, bps);
    }

    /** Acumula descuadres en vez de cortar en el primero: interesa la lista COMPLETA de países que fallan. */
    private static void note(List<String> mismatches, String country, String concept, Object expected,
            Object obtained) {
        if (!expected.equals(obtained)) {
            mismatches.add("%s · %s: esperado %s, obtenido %s".formatted(country, concept, expected, obtained));
        }
    }

    private static int integer(Object value) {
        return value == null ? 0 : ((Number) value).intValue();
    }

    /**
     * Repone {@code country_customs_rule} y {@code currency_rate} releyendo las migraciones de Liquibase y
     * reejecutando SOLO sus INSERT/UPDATE sobre esas dos tablas, en orden de versión.
     *
     * <p>No se copian los 52 umbrales a mano a propósito: un test que lleve su propia copia de los datos
     * deja de comprobar la configuración real en cuanto alguien cambie un umbral en una migración. Todas
     * esas sentencias son idempotentes por diseño ({@code ON CONFLICT DO NOTHING} en las inserciones), así
     * que reejecutarlas reconstruye exactamente el estado que dejó el arranque.
     */
    private void restoreMigrationSeeds() {
        try {
            PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
            Resource[] migrations = resolver.getResources("classpath*:db/changelog/*.sql");
            List<Resource> inOrder = Arrays.stream(migrations).sorted(Comparator.comparingInt(CustomsDutyIT::versionOf)
                    .thenComparing(r -> r.getFilename() == null ? "" : r.getFilename())).toList();
            for (Resource migration : inOrder) {
                for (String statement : statementsOf(migration.getContentAsString(StandardCharsets.UTF_8))) {
                    if (affectsCalculationSeeds(statement)) {
                        jdbcTemplate.execute(statement);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("No se pudieron releer las migraciones de semillas", e);
        }
    }

    /** Número de versión del nombre del fichero ({@code schema-v88-...} → 88) para respetar el orden real. */
    private static int versionOf(Resource migration) {
        Matcher m = MIGRATION_VERSION.matcher(migration.getFilename() == null ? "" : migration.getFilename());
        return m.find() ? Integer.parseInt(m.group(1)) : Integer.MAX_VALUE;
    }

    /** Sentencias sueltas del fichero, sin comentarios (que además llevan «;» dentro y romperían el corte). */
    private static List<String> statementsOf(String sql) {
        String withoutComments = sql.replaceAll("--[^\n]*", "");
        List<String> statements = new ArrayList<>();
        for (String chunk : withoutComments.split(";")) {
            String cleanedOne = chunk.trim();
            if (!cleanedOne.isEmpty()) {
                statements.add(cleanedOne);
            }
        }
        return statements;
    }

    /** Solo se reejecutan las que siembran datos de cálculo; el DDL ya lo aplicó Liquibase al arrancar. */
    private static boolean affectsCalculationSeeds(String statement) {
        String normalized = statement.replaceAll("\\s+", " ").trim().toUpperCase(Locale.ROOT);
        return normalized.startsWith("INSERT INTO COUNTRY_CUSTOMS_RULE")
                || normalized.startsWith("UPDATE COUNTRY_CUSTOMS_RULE")
                || normalized.startsWith("INSERT INTO CURRENCY_RATE") || normalized.startsWith("UPDATE CURRENCY_RATE");
    }
}
