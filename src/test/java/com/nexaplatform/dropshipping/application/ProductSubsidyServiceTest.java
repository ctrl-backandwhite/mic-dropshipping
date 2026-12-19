package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.application.service.PricingCountryHolder;
import com.nexaplatform.dropshipping.application.service.ProductSubsidyService;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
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
        when(customs.cobraArancelPorPartida(any())).thenReturn(true);
        service = new ProductSubsidyService(currencyService, customs);
    }

    // ── La bolsa del arancel es lo que de verdad va dentro de los precios (19-dic-2026) ─────────────

    @Test
    void si_el_pais_del_precio_no_cobra_arancel_la_bolsa_de_arancel_es_cero() {
        // PricingService solo mete el subsidio de arancel en el precio si el país del COMPRADOR cobra el
        // cargo por partida. Un comprador de México que envía a España no lo ha pagado: si la bolsa lo
        // contara, le regalaríamos los 5 € de su arancel.
        when(customs.cobraArancelPorPartida("MX")).thenReturn(false);
        ProductEntity p = producto(new BigDecimal("4.00"), new BigDecimal("5.00"));

        ProductSubsidyService.Bags bags = service.bagsFor(List.of(unidades(p, 2)), "MX");

        assertThat(bags.dutyCents()).isZero();
        assertThat(bags.shippingCents()).as("la del porte no depende de eso").isEqualTo(400);
    }

    @Test
    void sin_pais_explicito_manda_el_pais_del_precio_de_la_peticion() {
        when(customs.cobraArancelPorPartida("MX")).thenReturn(false);
        ProductEntity p = producto(BigDecimal.ZERO, new BigDecimal("5.00"));
        PricingCountryHolder.set("MX");
        try {
            assertThat(service.bagsFor(List.of(unidades(p, 1))).dutyCents()).isZero();
        } finally {
            PricingCountryHolder.clear();
        }
    }

    @Test
    void el_subsidio_de_arancel_se_redondea_por_unidad_como_en_el_precio() {
        // El precio suma el subsidio de cada unidad redondeado al céntimo. 1,005 EUR × 1,10 = 1,1055 $ →
        // 1,11 $ por unidad, 11,10 $ las diez. Redondeando solo al final salían 11,06 $: el comprador
        // pagaba 4 céntimos que la bolsa no contaba.
        ProductEntity p = producto(BigDecimal.ZERO, new BigDecimal("1.005"));

        assertThat(service.bagsFor(List.of(unidades(p, 10))).dutyCents()).isEqualTo(1110);
    }

    @Test
    void lista_vacia_da_dos_bolsas_a_cero() {
        ProductSubsidyService.Bags bags = service.bagsFor(List.of());

        assertThat(bags.shippingCents()).isZero();
        assertThat(bags.dutyCents()).isZero();
    }

    @Test
    void lista_nula_da_dos_bolsas_a_cero() {
        ProductSubsidyService.Bags bags = service.bagsFor(null);

        assertThat(bags.shippingCents()).isZero();
        assertThat(bags.dutyCents()).isZero();
    }

    @Test
    void cada_unidad_aporta_su_subsidio() {
        // Lo que se rompía en producción: tres unidades pagan tres subsidios dentro del precio, y la bolsa
        // contaba uno. El comprador pagaba el envío dos veces.
        ProductEntity p = producto(new BigDecimal("4.00"), new BigDecimal("2.00"));

        ProductSubsidyService.Bags bags = service.bagsFor(List.of(unidades(p, 3)));

        assertThat(bags.shippingCents()).isEqualTo(600);
        assertThat(bags.dutyCents()).isEqualTo(660);
    }

    @Test
    void dos_lineas_del_mismo_producto_suman_sus_unidades() {
        // Dos tallas del mismo producto son dos líneas: cada unidad ha pagado su subsidio igual.
        ProductEntity p = producto(new BigDecimal("4.00"), BigDecimal.ZERO);

        ProductSubsidyService.Bags bags = service.bagsFor(List.of(unidades(p, 1), unidades(p, 2)));

        assertThat(bags.shippingCents()).isEqualTo(600);
    }

    @Test
    void una_cantidad_de_cero_o_negativa_no_aporta() {
        ProductEntity p = producto(new BigDecimal("4.00"), new BigDecimal("2.00"));

        ProductSubsidyService.Bags bags = service.bagsFor(List.of(unidades(p, 0), unidades(p, -2)));

        assertThat(bags.shippingCents()).isZero();
        assertThat(bags.dutyCents()).isZero();
    }

    @Test
    void productos_distintos_suman_sus_dos_bolsas() {
        ProductEntity a = producto(new BigDecimal("4.00"), new BigDecimal("2.00"));
        ProductEntity b = producto(new BigDecimal("6.00"), new BigDecimal("0.00"));

        ProductSubsidyService.Bags bags = service.bagsFor(List.of(unidades(a, 1), unidades(b, 1)));

        assertThat(bags.shippingCents()).isEqualTo(500);
        assertThat(bags.dutyCents()).isEqualTo(220);
    }

    @Test
    void producto_sin_valores_aporta_cero() {
        ProductSubsidyService.Bags bags = service.bagsFor(List.of(unidades(producto(null, null), 1)));

        assertThat(bags.shippingCents()).isZero();
        assertThat(bags.dutyCents()).isZero();
    }

    @Test
    void un_importe_negativo_cuenta_como_cero() {
        // Un negativo no es una subvención al revés —que cobraría MÁS envío del cotizado—, es un dato
        // mal metido; se ignora en vez de encarecerle el pedido al cliente.
        ProductSubsidyService.Bags bags = service
                .bagsFor(List.of(unidades(producto(new BigDecimal("-5.00"), new BigDecimal("2.00")), 1)));

        assertThat(bags.shippingCents()).isZero();
        assertThat(bags.dutyCents()).isEqualTo(220);
    }

    @Test
    void un_nulo_en_la_lista_no_rompe() {
        ProductEntity p = producto(new BigDecimal("4.00"), new BigDecimal("2.00"));

        ProductSubsidyService.Bags bags = service.bagsFor(Arrays.asList(unidades(p, 1), null));

        assertThat(bags.shippingCents()).isEqualTo(200);
    }

    @Test
    void una_linea_sin_producto_no_rompe() {
        ProductSubsidyService.Bags bags = service.bagsFor(List.of(unidades(null, 2)));

        assertThat(bags.shippingCents()).isZero();
    }

    @Test
    void el_subsidio_de_arancel_cubre_los_mismos_euros_aunque_cambie_el_yuan() {
        // Lo que se rompía en producción: el subsidio se guardaba en yuanes y cubría el cargo de 5 EUR por
        // partida de la UE según el tipo del día. Ahora es un importe en euros: el yuan del producto no
        // interviene, y 5,00 EUR son 5,00 EUR (550 céntimos de dólar al tipo de esta prueba) se mueva
        // lo que se mueva el yuan.
        ProductEntity p = producto(BigDecimal.ZERO, new BigDecimal("5.00"));
        int conElYuanAUnTipo = service.bagsFor(List.of(unidades(p, 1))).dutyCents();
        when(currencyService.toUsd(any(BigDecimal.class), eq("CNY")))
                .thenAnswer(inv -> ((BigDecimal) inv.getArgument(0)).multiply(new BigDecimal("0.13")));

        ProductSubsidyService.Bags conElYuanAOtro = service.bagsFor(List.of(unidades(p, 1)));

        assertThat(conElYuanAUnTipo).isEqualTo(550);
        assertThat(conElYuanAOtro.dutyCents()).isEqualTo(550);
    }

    private static ProductSubsidyService.Unidades unidades(ProductEntity p, int cantidad) {
        return new ProductSubsidyService.Unidades(p, cantidad);
    }

    private ProductEntity producto(BigDecimal envio, BigDecimal arancel) {
        ProductEntity p = new ProductEntity();
        p.setId(UUID.randomUUID());
        p.setCurrency("CNY");
        p.setShippingUserCny(envio);
        p.setDutyUserEur(arancel);
        return p;
    }
}
