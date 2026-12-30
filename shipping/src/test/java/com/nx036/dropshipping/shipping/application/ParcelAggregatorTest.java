package com.nx036.dropshipping.shipping.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.ParcelSpec;
import com.nx036.dropshipping.shipping.application.service.ParcelAggregator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Armado del bulto que se manda a cotizar: peso, medidas del paquete y batería.
 *
 * <p>Lo usan la vista previa del checkout y el cobro del pedido, así que un fallo aquí es una diferencia
 * entre el envío que ve el cliente y el que se le cobra.
 */
class ParcelAggregatorTest {

    private static ProductEntity product(Integer weight, Integer l, Integer w, Integer h, String battery) {
        return ProductEntity.builder().weightGrams(weight).lengthMm(l).widthMm(w).heightMm(h).batteryType(battery)
                .build();
    }

    @Test
    void takesTheProductPackageMeasures() {
        ParcelAggregator agg = new ParcelAggregator();
        agg.add(product(200, 320, 240, 50, "NONE"), null, 1);

        ParcelSpec parcel = agg.build();

        assertThat(parcel.weightGrams()).isEqualTo(200);
        assertThat(parcel.lengthMm()).isEqualTo(320);
        assertThat(parcel.widthMm()).isEqualTo(240);
        assertThat(parcel.heightMm()).isEqualTo(50);
        assertThat(parcel.volumeCm3()).isEqualTo(32.0 * 24.0 * 5.0);
    }

    @Test
    void addsVolumesOverTheLargestLengthAndWidth() {
        ParcelAggregator agg = new ParcelAggregator();
        agg.add(product(200, 320, 240, 50, "NONE"), null, 2); // dos camisetas apiladas
        agg.add(product(450, 280, 200, 110, "NONE"), null, 1); // un bolso

        ParcelSpec parcel = agg.build();

        assertThat(parcel.weightGrams()).isEqualTo(200 * 2 + 450);
        assertThat(parcel.lengthMm()).isEqualTo(320);
        assertThat(parcel.widthMm()).isEqualTo(240);
        // Dos camisetas (3.840.000 mm3 cada una) y el bolso (6.160.000) sobre 320 x 240 mm.
        assertThat(parcel.heightMm()).isEqualTo(181);
    }

    @Test
    void oneItemWithBatteryFlagsTheWholeParcel() {
        ParcelAggregator agg = new ParcelAggregator();
        agg.add(product(200, 320, 240, 50, "NONE"), null, 1);
        agg.add(product(120, 120, 100, 80, "BUILT_IN"), null, 1); // reloj de cuarzo

        assertThat(agg.build().withBattery()).isTrue();
    }

    @Test
    void withoutBatteryTheParcelShipsAsGeneralCargo() {
        ParcelAggregator agg = new ParcelAggregator();
        agg.add(product(200, 320, 240, 50, "NONE"), null, 1);
        agg.add(product(450, 280, 200, 110, "none"), null, 1);

        assertThat(agg.build().withBattery()).isFalse();
    }

    @Test
    void anUndeclaredBatteryIsTreatedAsUnknownNotAbsent() {
        // Lo que se rompía: nulo o vacío se leía como «sin batería» y el producto se ofrecía por las
        // líneas 普货, que no aceptan ninguna. Solo `NONE` explícito es una afirmación de que no hay.
        ParcelAggregator withNull = new ParcelAggregator();
        withNull.add(product(450, 280, 200, 110, null), null, 1);
        ParcelAggregator withEmpty = new ParcelAggregator();
        withEmpty.add(product(450, 280, 200, 110, "  "), null, 1);

        assertThat(withNull.build().withBattery()).isTrue();
        assertThat(withEmpty.build().withBattery()).isTrue();
        assertThat(ParcelAggregator.hasBattery(product(1, 1, 1, 1, null))).isTrue();
        assertThat(ParcelAggregator.hasBattery(product(1, 1, 1, 1, " NONE "))).isFalse();
    }

    @Test
    void variantWeightTakesPriorityOverProductWeight() {
        ProductVariantEntity variant = ProductVariantEntity.builder().weightGrams(98).build();

        ParcelAggregator agg = new ParcelAggregator();
        agg.add(product(300, 280, 200, 30, "NONE"), variant, 1);

        assertThat(agg.build().weightGrams()).isEqualTo(98);
    }

    @Test
    void withoutChosenVariantUsesTheHeaviestProductVariant() {
        // El peso del catálogo está en las variantes: al cotizar antes de elegir color no debe caer al
        // valor por defecto de 500 g, que infravaloraría o inflaría el flete según el producto.
        ProductEntity withVariants = product(null, 280, 200, 30, "NONE");
        withVariants.setVariants(java.util.List.of(ProductVariantEntity.builder().weightGrams(98).build(),
                ProductVariantEntity.builder().weightGrams(130).build()));

        ParcelAggregator agg = new ParcelAggregator();
        agg.add(withVariants, null, 1);

        assertThat(agg.build().weightGrams()).isEqualTo(130);
    }

    @Test
    void aLineWithoutProductUsesTheDefaultWeight() {
        ParcelAggregator agg = new ParcelAggregator();
        agg.addUnknown(2);

        assertThat(agg.build().weightGrams()).isEqualTo(1000);
    }

    @Test
    void emptyParcelHasNoDimensionsNorZeroWeight() {
        ParcelSpec parcel = new ParcelAggregator().build();

        assertThat(parcel.weightGrams()).isEqualTo(1);
        assertThat(parcel.hasDimensions()).isFalse();
        assertThat(parcel.volumeCm3()).isZero();
    }
}
