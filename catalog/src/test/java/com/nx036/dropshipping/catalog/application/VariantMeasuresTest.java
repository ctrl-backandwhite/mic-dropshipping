package com.nx036.dropshipping.catalog.application;

import com.nx036.dropshipping.catalog.api.dto.in.AdminMeasuresDtoIn;
import com.nx036.dropshipping.catalog.api.dto.in.AdminMeasuresDtoIn.PackageBox;
import com.nx036.dropshipping.catalog.api.dto.in.AdminMeasuresDtoIn.VariantData;
import com.nx036.dropshipping.catalog.application.service.ProductWeight;
import com.nx036.dropshipping.catalog.application.service.VariantMeasures;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.common.api.exception.ArgumentException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** El peso que se corrige aquí decide el envío que se cobra: una fila mal escrita cuesta dinero. */
class VariantMeasuresTest {

    private ProductVariantEntity s;
    private ProductVariantEntity l;
    private ProductEntity product;

    @BeforeEach
    void setUp() {
        s = variant(330, true);
        l = variant(375, true);
        product = ProductEntity.builder().variants(new ArrayList<>(List.of(s, l))).build();
        product.setWeightGrams(330);
        product.setLengthMm(320);
        product.setWidthMm(240);
        product.setHeightMm(50);
    }

    private static ProductVariantEntity variant(int measuredWeight, boolean active) {
        ProductVariantEntity v = ProductVariantEntity.builder().weightGrams(measuredWeight).active(active).build();
        v.setId(UUID.randomUUID());
        return v;
    }

    private static VariantData weight(ProductVariantEntity v, Integer grams) {
        return new VariantData(v.getId(), grams, null, null, null);
    }

    private void aplica(PackageBox packageBox, VariantData... rows) {
        VariantMeasures.apply(product, new AdminMeasuresDtoIn(packageBox, List.of(rows)));
    }

    @Test
    void changesOnlyTheGivenVariants() {
        aplica(null, new VariantData(l.getId(), 395, 300, 200, 40));

        assertThat(l.getWeightGrams()).isEqualTo(395);
        assertThat(List.of(l.getLengthMm(), l.getWidthMm(), l.getHeightMm())).containsExactly(300, 200, 40);
        assertThat(s.getWeightGrams()).isEqualTo(330);
        assertThat(product.getLengthMm()).isEqualTo(320);
    }

    /** Con peso de paquete, escribir el neto dejaría la ficha y el envío como estaban, sin ningún error. */
    @Test
    void packageWeightChangesTheOneUsedToQuoteShipping() {
        l.setPackageWeightGrams(500);

        aplica(null, weight(l, 420));

        assertThat(ProductWeight.unitGrams(product, l)).isEqualTo(420);
        assertThat(l.getWeightGrams()).isEqualTo(375);
    }

    @Test
    void productWeightIsThatOfItsLightestActiveVariant() {
        product.getVariants().add(variant(100, false));

        aplica(null, weight(s, 400), weight(l, 390));

        assertThat(product.getWeightGrams()).isEqualTo(390);
    }

    @Test
    void packageMeasuresChangeWithoutTouchingAnyWeight() {
        VariantMeasures.apply(product, new AdminMeasuresDtoIn(new PackageBox(300, 200, 30), null));

        assertThat(List.of(product.getLengthMm(), product.getWidthMm(), product.getHeightMm())).containsExactly(300,
                200, 30);
        assertThat(product.getWeightGrams()).isEqualTo(330);
    }

    @Test
    void aVariantMeasureCanBeCleared() {
        l.setLengthMm(300);

        aplica(null, weight(l, 375));

        assertThat(l.getLengthMm()).isNull();
    }

    /** Todo o nada: la primera fila es correcta y tampoco puede quedar escrita. */
    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, -5, 100_001})
    void anImpossibleWeightSavesNothing(Integer bad) {
        assertThatThrownBy(() -> aplica(new PackageBox(1, 1, 1), weight(s, 350), weight(l, bad)))
                .isInstanceOf(ArgumentException.class);

        assertThat(s.getWeightGrams()).isEqualTo(330);
        assertThat(product.getLengthMm()).isEqualTo(320);
    }

    @ParameterizedTest
    @CsvSource({"0,10,10", "10,-1,10", "10,10,10001"})
    void anOutOfRangeMeasureIsRejected(int largo, int width, int alto) {
        assertThatThrownBy(() -> aplica(null, new VariantData(l.getId(), 375, largo, width, alto)))
                .isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> aplica(new PackageBox(largo, width, alto))).isInstanceOf(ArgumentException.class);
    }

    @Test
    void thePackageCannotBeLeftMissingAMeasure() {
        assertThatThrownBy(() -> aplica(new PackageBox(10, null, 10))).isInstanceOf(ArgumentException.class);
    }

    @Test
    void aForeignOrRepeatedVariantIsRejected() {
        ProductVariantEntity foreign = variant(200, true);

        assertThatThrownBy(() -> aplica(null, weight(foreign, 210))).isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> aplica(null, weight(l, 380), weight(l, 390))).isInstanceOf(ArgumentException.class);
        assertThat(l.getWeightGrams()).isEqualTo(375);
    }
}
