package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.dto.in.AdminMedidasDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.AdminMedidasDtoIn.Paquete;
import com.nexaplatform.dropshipping.api.dto.in.AdminMedidasDtoIn.Variante;
import com.nexaplatform.dropshipping.api.exception.ArgumentException;
import com.nexaplatform.dropshipping.application.service.MedidasDeVariantes;
import com.nexaplatform.dropshipping.application.service.ParcelAggregator;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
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
class MedidasDeVariantesTest {

    private ProductVariantEntity s;
    private ProductVariantEntity l;
    private ProductEntity producto;

    @BeforeEach
    void prepara() {
        s = variante(330, true);
        l = variante(375, true);
        producto = ProductEntity.builder().variants(new ArrayList<>(List.of(s, l))).build();
        producto.setWeightGrams(330);
        producto.setLengthMm(320);
        producto.setWidthMm(240);
        producto.setHeightMm(50);
    }

    private static ProductVariantEntity variante(int peso, boolean activa) {
        ProductVariantEntity v = ProductVariantEntity.builder().weightGrams(peso).active(activa).build();
        v.setId(UUID.randomUUID());
        return v;
    }

    private static Variante peso(ProductVariantEntity v, Integer gramos) {
        return new Variante(v.getId(), gramos, null, null, null);
    }

    private void aplica(Paquete paquete, Variante... filas) {
        MedidasDeVariantes.aplica(producto, new AdminMedidasDtoIn(paquete, List.of(filas)));
    }

    @Test
    void cambiaSoloLasVariantesIndicadas() {
        aplica(null, new Variante(l.getId(), 395, 300, 200, 40));

        assertThat(l.getWeightGrams()).isEqualTo(395);
        assertThat(List.of(l.getLengthMm(), l.getWidthMm(), l.getHeightMm())).containsExactly(300, 200, 40);
        assertThat(s.getWeightGrams()).isEqualTo(330);
        assertThat(producto.getLengthMm()).isEqualTo(320);
    }

    /** Con peso de paquete, escribir el neto dejaría la ficha y el envío como estaban, sin ningún error. */
    @Test
    void conPesoDePaqueteCambiaElQueCotizaElEnvio() {
        l.setPackageWeightGrams(500);

        aplica(null, peso(l, 420));

        assertThat(ParcelAggregator.unitWeightGrams(producto, l)).isEqualTo(420);
        assertThat(l.getWeightGrams()).isEqualTo(375);
    }

    @Test
    void elPesoDelProductoEsElDeSuVarianteActivaMasLigera() {
        producto.getVariants().add(variante(100, false));

        aplica(null, peso(s, 400), peso(l, 390));

        assertThat(producto.getWeightGrams()).isEqualTo(390);
    }

    @Test
    void lasMedidasDelPaqueteSeCambianSinTocarNingunPeso() {
        MedidasDeVariantes.aplica(producto, new AdminMedidasDtoIn(new Paquete(300, 200, 30), null));

        assertThat(List.of(producto.getLengthMm(), producto.getWidthMm(), producto.getHeightMm())).containsExactly(300,
                200, 30);
        assertThat(producto.getWeightGrams()).isEqualTo(330);
    }

    @Test
    void unaMedidaDeVarianteSePuedeVaciar() {
        l.setLengthMm(300);

        aplica(null, peso(l, 375));

        assertThat(l.getLengthMm()).isNull();
    }

    /** Todo o nada: la primera fila es correcta y tampoco puede quedar escrita. */
    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, -5, 100_001})
    void unPesoImposibleNoGuardaNada(Integer malo) {
        assertThatThrownBy(() -> aplica(new Paquete(1, 1, 1), peso(s, 350), peso(l, malo)))
                .isInstanceOf(ArgumentException.class);

        assertThat(s.getWeightGrams()).isEqualTo(330);
        assertThat(producto.getLengthMm()).isEqualTo(320);
    }

    @ParameterizedTest
    @CsvSource({"0,10,10", "10,-1,10", "10,10,10001"})
    void unaMedidaFueraDeRangoSeRechaza(int largo, int ancho, int alto) {
        assertThatThrownBy(() -> aplica(null, new Variante(l.getId(), 375, largo, ancho, alto)))
                .isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> aplica(new Paquete(largo, ancho, alto))).isInstanceOf(ArgumentException.class);
    }

    @Test
    void elPaqueteNoPuedeQuedarseSinUnaMedida() {
        assertThatThrownBy(() -> aplica(new Paquete(10, null, 10))).isInstanceOf(ArgumentException.class);
    }

    @Test
    void unaVarianteAjenaORepetidaSeRechaza() {
        ProductVariantEntity ajena = variante(200, true);

        assertThatThrownBy(() -> aplica(null, peso(ajena, 210))).isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> aplica(null, peso(l, 380), peso(l, 390))).isInstanceOf(ArgumentException.class);
        assertThat(l.getWeightGrams()).isEqualTo(375);
    }
}
