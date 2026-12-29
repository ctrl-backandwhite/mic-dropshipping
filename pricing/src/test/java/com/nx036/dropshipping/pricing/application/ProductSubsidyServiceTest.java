package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.pricing.application.service.ProductSubsidyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Cómo se compone la bolsa de subvención a partir de los importes que el admin asigna al producto.
 *
 * <p>Lo que fijan estas pruebas: la bolsa cuenta el subsidio de CADA UNIDAD (13-dic-2026). Es lo que el
 * comprador ha pagado, porque el subsidio va dentro del precio de cada unidad. Hasta esa fecha se contaba
 * una vez por producto, y con cinco unidades iguales el comprador pagaba cinco subsidios dentro del precio
 * y, encima, el envío del bulto menos uno solo: 36,64 EUR por un envío de 14,43 EUR, medido en PRE.
 */
class ProductSubsidyServiceTest {

    private CurrencyRateService currencyService;
    private CustomsValuationService customs;
    private ProductSubsidyService service;

    @BeforeEach
    void setUp() {
        currencyService = mock(CurrencyRateService.class);
        // 1 CNY = 0,50 USD y 1 EUR = 1,10 USD, para que las cuentas se lean de un vistazo. Tipos distintos
        // a propósito: si una bolsa se convirtiera con la moneda de la otra, la cuenta no saldría.
        when(currencyService.toUsd(any(BigDecimal.class), eq("CNY")))
                .thenAnswer(inv -> ((BigDecimal) inv.getArgument(0)).multiply(new BigDecimal("0.5")));
        when(currencyService.toUsd(any(BigDecimal.class), eq("EUR")))
                .thenAnswer(inv -> ((BigDecimal) inv.getArgument(0)).multiply(new BigDecimal("1.10")));
        // Por defecto el país del precio cobra el cargo por partida (la UE): el subsidio de arancel va en el
        // precio. Las pruebas del país lo cambian.
        customs = mock(CustomsValuationService.class);
        when(customs.perArticleFeeUsdCents(any())).thenReturn(500);
        service = new ProductSubsidyService(currencyService, customs);
    }

    // ── La bolsa del arancel es lo que de verdad va dentro de los precios (19-dic-2026) ─────────────

    @Test
    void if_the_price_country_charges_no_duty_the_duty_pot_is_zero() {
        // PricingService solo mete el subsidio de arancel en el precio si el país del COMPRADOR cobra el
        // cargo por partida. Un comprador de México que envía a España no lo ha pagado: si la bolsa lo
        // contara, le regalaríamos los 5 € de su arancel.
        when(customs.perArticleFeeUsdCents("MX")).thenReturn(0);
        ProductEntity p = product(new BigDecimal("4.00"), new BigDecimal("5.00"));

        ProductSubsidyService.Bags bags = service.bagsFor(List.of(units(p, 2)), "MX");

        assertThat(bags.dutyCents()).isZero();
        assertThat(bags.shippingCents()).as("la del porte no depende de eso").isEqualTo(400);
    }

    @Test
    void without_explicit_country_the_request_price_country_applies() {
        when(customs.perArticleFeeUsdCents("MX")).thenReturn(0);
        ProductEntity p = product(BigDecimal.ZERO, new BigDecimal("5.00"));
        PricingCountryHolder.set("MX");
        try {
            assertThat(service.bagsFor(List.of(units(p, 1))).dutyCents()).isZero();
        } finally {
            PricingCountryHolder.clear();
        }
    }

    @Test
    void duty_subsidy_is_added_in_euros_and_converted_once() {
        // El arancel son 5 EUR fijos por partida y se convierte una vez. Convertir el subsidio unidad a unidad dejaba el
        // arancel en 5,01, 3,99 o 0,01 EUR.
        ProductEntity p = product(BigDecimal.ZERO, new BigDecimal("1.005"));

        ProductSubsidyService.Bags bags = service.bagsFor(List.of(units(p, 10)));

        assertThat(bags.dutyEur()).isEqualByComparingTo("10.05");
        assertThat(bags.dutyCents()).isEqualTo(1106);
    }

    @Test
    void empty_list_gives_two_pots_at_zero() {
        ProductSubsidyService.Bags bags = service.bagsFor(List.of());

        assertThat(bags.shippingCents()).isZero();
        assertThat(bags.dutyCents()).isZero();
    }

    @Test
    void null_list_gives_two_pots_at_zero() {
        ProductSubsidyService.Bags bags = service.bagsFor(null);

        assertThat(bags.shippingCents()).isZero();
        assertThat(bags.dutyCents()).isZero();
    }

    @Test
    void each_unit_contributes_its_subsidy() {
        // Lo que se rompía en producción: tres unidades pagan tres subsidios dentro del precio, y la bolsa
        // contaba uno. El comprador pagaba el envío dos veces.
        ProductEntity p = product(new BigDecimal("4.00"), new BigDecimal("2.00"));

        ProductSubsidyService.Bags bags = service.bagsFor(List.of(units(p, 3)));

        assertThat(bags.shippingCents()).isEqualTo(600);
        assertThat(bags.dutyCents()).isEqualTo(660);
    }

    @Test
    void two_lines_of_the_same_product_add_their_units() {
        // Dos tallas del mismo producto son dos líneas: cada unidad ha pagado su subsidio igual.
        ProductEntity p = product(new BigDecimal("4.00"), BigDecimal.ZERO);

        ProductSubsidyService.Bags bags = service.bagsFor(List.of(units(p, 1), units(p, 2)));

        assertThat(bags.shippingCents()).isEqualTo(600);
    }

    @Test
    void a_zero_or_negative_quantity_contributes_nothing() {
        ProductEntity p = product(new BigDecimal("4.00"), new BigDecimal("2.00"));

        ProductSubsidyService.Bags bags = service.bagsFor(List.of(units(p, 0), units(p, -2)));

        assertThat(bags.shippingCents()).isZero();
        assertThat(bags.dutyCents()).isZero();
    }

    @Test
    void different_products_add_their_two_pots() {
        ProductEntity a = product(new BigDecimal("4.00"), new BigDecimal("2.00"));
        ProductEntity b = product(new BigDecimal("6.00"), new BigDecimal("0.00"));

        ProductSubsidyService.Bags bags = service.bagsFor(List.of(units(a, 1), units(b, 1)));

        assertThat(bags.shippingCents()).isEqualTo(500);
        assertThat(bags.dutyCents()).isEqualTo(220);
    }

    @Test
    void product_without_values_contributes_zero() {
        ProductSubsidyService.Bags bags = service.bagsFor(List.of(units(product(null, null), 1)));

        assertThat(bags.shippingCents()).isZero();
        assertThat(bags.dutyCents()).isZero();
    }

    @Test
    void a_negative_amount_counts_as_zero() {
        // Un negativo no es una subvención al revés —que cobraría MÁS envío del cotizado—, es un dato
        // mal metido; se ignora en vez de encarecerle el pedido al cliente.
        ProductSubsidyService.Bags bags = service
                .bagsFor(List.of(units(product(new BigDecimal("-5.00"), new BigDecimal("2.00")), 1)));

        assertThat(bags.shippingCents()).isZero();
        assertThat(bags.dutyCents()).isEqualTo(220);
    }

    @Test
    void a_null_in_the_list_does_not_break() {
        ProductEntity p = product(new BigDecimal("4.00"), new BigDecimal("2.00"));

        ProductSubsidyService.Bags bags = service.bagsFor(Arrays.asList(units(p, 1), null));

        assertThat(bags.shippingCents()).isEqualTo(200);
    }

    @Test
    void a_line_without_product_does_not_break() {
        ProductSubsidyService.Bags bags = service.bagsFor(List.of(units(null, 2)));

        assertThat(bags.shippingCents()).isZero();
    }

    @Test
    void duty_subsidy_covers_the_same_euros_even_if_the_yuan_changes() {
        // Lo que se rompía en producción: el subsidio se guardaba en yuanes y cubría el cargo de 5 EUR por
        // partida de la UE según el tipo del día. Ahora es un importe en euros: el yuan del producto no
        // interviene, y 5,00 EUR son 5,00 EUR (550 céntimos de dólar al tipo de esta prueba) se mueva
        // lo que se mueva el yuan.
        ProductEntity p = product(BigDecimal.ZERO, new BigDecimal("5.00"));
        int withTheYuanAtOneRate = service.bagsFor(List.of(units(p, 1))).dutyCents();
        when(currencyService.toUsd(any(BigDecimal.class), eq("CNY")))
                .thenAnswer(inv -> ((BigDecimal) inv.getArgument(0)).multiply(new BigDecimal("0.13")));

        ProductSubsidyService.Bags withTheYuanAtAnother = service.bagsFor(List.of(units(p, 1)));

        assertThat(withTheYuanAtOneRate).isEqualTo(550);
        assertThat(withTheYuanAtAnother.dutyCents()).isEqualTo(550);
    }

    @Test
    void uncovered_duty_is_what_the_subsidy_in_the_price_does_not_reach() {
        when(customs.perArticleFeeUsdCents("ES")).thenReturn(550);
        when(customs.perArticleFeeUsdCents("CO")).thenReturn(0);
        ProductEntity half = product(BigDecimal.ZERO, new BigDecimal("2.00"));

        assertThat(service.uncoveredDutyCents(half, "ES", "ES")).isEqualTo(330);
        assertThat(service.uncoveredDutyCents(product(BigDecimal.ZERO, new BigDecimal("5.00")), "ES", "ES")).isZero();
        assertThat(service.uncoveredDutyCents(product(BigDecimal.ZERO, null), "ES", "ES")).isEqualTo(550);
        // Quien compra desde fuera de la UE no llevaba el subsidio en su precio: le falta el arancel entero.
        assertThat(service.uncoveredDutyCents(half, "ES", "CO")).isEqualTo(550);
        assertThat(service.uncoveredDutyCents(half, "CO", "ES")).isZero();
        assertThat(service.uncoveredDutyCents(null, "ES", "ES")).isZero();
    }

    private static ProductSubsidyService.Units units(ProductEntity p, int quantity) {
        return new ProductSubsidyService.Units(p, quantity);
    }

    private ProductEntity product(BigDecimal shipment, BigDecimal duty) {
        ProductEntity p = new ProductEntity();
        p.setId(UUID.randomUUID());
        p.setCurrency("CNY");
        p.setShippingUserCny(shipment);
        p.setDutyUserEur(duty);
        return p;
    }
}
