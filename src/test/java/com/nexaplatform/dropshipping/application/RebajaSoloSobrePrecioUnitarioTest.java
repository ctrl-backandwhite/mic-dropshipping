package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.CustomsValuationService;
import com.nexaplatform.dropshipping.application.service.MarginService;
import com.nexaplatform.dropshipping.application.service.PricingService;
import com.nexaplatform.dropshipping.application.service.PromotionService;
import com.nexaplatform.dropshipping.application.service.WarehouseServiceSettingService;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductPriceTierEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * La rebaja del escaparate alcanza a TODOS los tramos, también a los de mayoreo.
 *
 * <p><b>Esto estuvo al revés dos días, y así se descubrió.</b> El 25-sep-2026 se decidió que la
 * rebaja fuera solo del precio unitario: el escalón por cantidad ya es el descuento del proveedor y
 * encadenarle una campaña parecía descontar dos veces. Con una campaña del 30 % activa, una ficha de
 * botas mostró <b>7,40 € para 1-99 unidades y 10,32 € para 100-299</b>. Comprar más salía más caro,
 * que es lo contrario de lo que promete una tabla de cantidades.
 *
 * <p>La cuenta explica por qué la regla no se sostenía: el proveedor baja de 35 a 32 CNY —un 9 %— y
 * eso no compensa el 30 % que el tramo pierde al quedarse fuera de la campaña. Sin campaña la regla
 * era invisible; con campaña rompía la escalera entera. El titular la retiró el 27-sep-2026.
 *
 * <p><b>Lo que NO cambió:</b> {@link PricingService#esPrecioDeMayoreo} sigue viva y la usan el
 * checkout y el pedido para dejar los CUPONES y el descuento de referido fuera de una línea de
 * mayoreo. Eso es otra cosa —se aplica al pedido entero, no al precio de la ficha— y sigue en pie.
 */
class RebajaSoloSobrePrecioUnitarioTest {

    /**
     * Una campaña viva de DIEZ PUNTOS de margen, para que se note si se aplica donde no debe.
     *
     * <p>Diez y no cincuenta: desde el 27-sep-2026 el porcentaje son puntos de margen y el suelo es el
     * precio base, así que una campaña con más puntos que el margen del producto queda recortada al
     * suelo y todos los tramos darían la misma cifra —y la prueba saldría verde sin haber medido
     * nada—. Con diez puntos sobre un margen del 40 % queda recorrido de sobra.
     */
    private static final BigDecimal PUNTOS = new BigDecimal("10");

    private PricingService pricingService;

    @BeforeEach
    void setup() {
        CurrencyRateService currencyService = mock(CurrencyRateService.class);
        when(currencyService.toUsd(Mockito.any(), Mockito.anyString())).thenAnswer(i -> i.getArgument(0));
        when(currencyService.usdToDisplay(Mockito.any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(currencyService.symbolOf(Mockito.anyString())).thenReturn("$");
        lenient().when(currencyService.localeOf(Mockito.anyString())).thenReturn("en-US");

        // Un 40 % de margen comercial: la campaña resta PUNTOS DE MARGEN, así que sin margen no habría
        // nada que recortar y estas pruebas no medirían la rebaja que dicen medir.
        MarginService marginService = mock(MarginService.class);
        when(marginService.apply(Mockito.any(), Mockito.any(), Mockito.any())).thenAnswer(i -> {
            BigDecimal coste = i.getArgument(0);
            return new MarginService.PriceWithMargin(coste, coste.multiply(new BigDecimal("1.40")), null,
                    new BigDecimal("40"));
        });

        CustomsValuationService aduanas = mock(CustomsValuationService.class);
        lenient().when(aduanas.perArticleFeeUsdCents(any())).thenReturn(0);

        // Una promoción que SIEMPRE parte el precio por la mitad, respetando el suelo. Así, si alguna
        // vía deja pasar la rebaja a un precio de mayoreo, el importe se cae a la mitad y la prueba lo
        // ve; con un mock que no descuenta nada, el fallo pasaría inadvertido.
        PromotionService promociones = mock(PromotionService.class);
        lenient().when(promociones.applyAutomatic(any(), any(), any())).thenAnswer(i -> {
            BigDecimal precio = i.getArgument(1);
            BigDecimal suelo = i.getArgument(2);
            if (precio == null) {
                return PromotionService.Discounted.none(null);
            }
            // Puntos de margen: se resta el porcentaje del SUELO, igual que PromotionService.
            BigDecimal puntos = (suelo != null && suelo.signum() > 0 ? suelo : precio).multiply(PUNTOS)
                    .divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP);
            BigDecimal rebajado = precio.subtract(puntos).setScale(2, RoundingMode.HALF_UP);
            if (suelo != null && rebajado.compareTo(suelo) < 0) {
                rebajado = suelo;
            }
            if (rebajado.compareTo(precio) >= 0) {
                return PromotionService.Discounted.none(precio);
            }
            BigDecimal pct = precio.subtract(rebajado).multiply(BigDecimal.valueOf(100)).divide(precio, 0,
                    RoundingMode.DOWN);
            return new PromotionService.Discounted(precio, rebajado, pct, "Campaña de prueba", UUID.randomUUID());
        });

        pricingService = new PricingService(currencyService, promociones, marginService, aduanas,
                org.mockito.Mockito.mock(WarehouseServiceSettingService.class));
    }

    @Test
    @DisplayName("el precio de un tramo de mayoreo TAMBIÉN se rebaja")
    void elPrecioDeMayoreoNoSeRebaja() {
        ProductEntity p = producto();
        List<ProductPriceTierEntity> escalera = List.of(tramo(p, 1, new BigDecimal("10.00")),
                tramo(p, 100, new BigDecimal("8.00")));

        PricingService.PricedAmount precio = pricingService.priceFor(p, p.getVariants().get(0), 100, escalera);

        // Proporción 8/10 sobre la variante de 10,00 = 8,00 de coste, 3,20 de margen interno: precio
        // base 11,20. Con el 40 % de margen comercial el precio sale 15,68, y los diez puntos de
        // campaña sobre el precio base (1,12) lo dejan en 14,56.
        //
        // Antes del 25-sep-2026 el margen interno viajaba como importe FIJO y no bajaba con el tramo,
        // así que al comprar por volumen se cobraba el mismo margen absoluto sobre un coste menor.
        assertThat(precio.displayAmount()).isEqualByComparingTo("14.56");
        assertThat(precio.discounted()).isTrue();
        // SIETE y no diez: lo que se anuncia es el AHORRO REAL, y diez PUNTOS de margen sobre este
        // producto bajan el precio un 7 %. Anunciar los puntos dejaría una etiqueta que no cuadra con
        // la resta entre el precio tachado y el de al lado.
        assertThat(precio.discountPercent()).isEqualTo(7);
        assertThat(precio.promotionName()).isEqualTo("Campaña de prueba");
    }

    @Test
    @DisplayName("el primer tramo es precio unitario y sí se rebaja")
    void elPrimerTramoSiSeRebaja() {
        // EL control. Sin él, la forma fácil de cumplir la regla es apagar la rebaja en cuanto el
        // producto tenga tabla de cantidades, y como el primer escalón lo tienen TODOS los productos
        // eso apagaría las campañas del catálogo entero sin un solo error.
        ProductEntity p = producto();
        List<ProductPriceTierEntity> escalera = List.of(tramo(p, 1, new BigDecimal("10.00")),
                tramo(p, 100, new BigDecimal("8.00")));

        PricingService.PricedAmount precio = pricingService.priceFor(p, p.getVariants().get(0), 1, escalera);

        // Precio base 14,00 (10,00 de coste + 4,00 de margen interno), precio 19,60 con el margen
        // comercial, y diez puntos sobre el precio base (1,40) lo dejan en 18,20.
        assertThat(precio.displayAmount()).isEqualByComparingTo("18.20");
        assertThat(precio.discounted()).isTrue();
        // SIETE y no diez: lo que se anuncia es el AHORRO REAL, y diez PUNTOS de margen sobre este
        // producto bajan el precio un 7 %. Anunciar los puntos dejaría una etiqueta que no cuadra con
        // la resta entre el precio tachado y el de al lado.
        assertThat(precio.discountPercent()).isEqualTo(7);
    }

    @Test
    @DisplayName("sin tabla de cantidades, el precio se rebaja como siempre")
    void sinTablaDeCantidadesSeRebaja() {
        // La inmensa mayoría de las compras son de pocas unidades y muchas fichas no tienen escalera:
        // ese camino no puede cambiar por esto.
        ProductEntity p = producto();

        PricingService.PricedAmount precio = pricingService.priceFor(p, p.getVariants().get(0), 500, List.of());

        assertThat(precio.displayAmount()).isEqualByComparingTo("18.20");
        assertThat(precio.discounted()).isTrue();
    }

    @Test
    @DisplayName("un tramo que solo cambia el recargo se rebaja igual que los demás")
    void unTramoDeMayoreoSoloConRecargoTampocoSeRebaja() {
        // El borde que se escapa si la regla se escribe sobre la proporción en vez de sobre el escalón:
        // un tramo sin precio propio pero con su recargo sigue siendo una venta al por mayor.
        ProductEntity p = producto();
        ProductPriceTierEntity mayorista = tramo(p, 100, null);
        // El 10 % de un coste de 10,00 son el mismo 1,00 de antes.
        mayorista.setSurchargePct(new BigDecimal("10.00"));
        List<ProductPriceTierEntity> escalera = List.of(tramo(p, 1, new BigDecimal("10.00")), mayorista);

        PricingService.PricedAmount precio = pricingService.priceFor(p, p.getVariants().get(0), 100, escalera);

        // El 10 % del tramo SUSTITUYE al 40 % de margen interno del producto (28-sep-2026, manda el
        // más inmediato), así que el precio base es 11,00 —10,00 de coste más 1,00 de ese 10 %— y no
        // 15,00. Con el margen comercial del 40 % y los diez puntos de campaña sobre el precio base
        // queda en 14,30.
        assertThat(precio.displayAmount()).isEqualByComparingTo("14.30");
        assertThat(precio.discounted()).isTrue();
    }

    @Test
    @DisplayName("esPrecioDeMayoreo distingue el primer escalón de los demás")
    void esPrecioDeMayoreoDistingueElPrimerEscalon() {
        // Lo consultan el checkout y el pedido para dejar las líneas de mayoreo fuera del cupón y del
        // descuento de referido. Si esto se equivocara, los descuentos volverían por esa puerta.
        ProductEntity p = producto();
        List<ProductPriceTierEntity> escalera = List.of(tramo(p, 1, new BigDecimal("10.00")),
                tramo(p, 100, new BigDecimal("8.00")));

        assertThat(pricingService.esPrecioDeMayoreo(escalera, 1)).isFalse();
        assertThat(pricingService.esPrecioDeMayoreo(escalera, 99)).isFalse();
        assertThat(pricingService.esPrecioDeMayoreo(escalera, 100)).isTrue();
        assertThat(pricingService.esPrecioDeMayoreo(List.of(), 1000)).isFalse();
        assertThat(pricingService.esPrecioDeMayoreo(null, 1000)).isFalse();
    }

    private static ProductEntity producto() {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("X").basePrice(new BigDecimal("10.00"))
                .currency("CNY").surchargePct(BigDecimal.ZERO).margenInternoPct(new BigDecimal("40")).build();
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).sku("SKU-1").price(new BigDecimal("10.00"))
                .stock(5).options(Map.of()).active(true).build();
        p.setVariants(List.of(v));
        return p;
    }

    private static ProductPriceTierEntity tramo(ProductEntity p, int minQty, BigDecimal unitPrice) {
        return ProductPriceTierEntity.builder().product(p).minQty(minQty).unitPrice(unitPrice).build();
    }
}
