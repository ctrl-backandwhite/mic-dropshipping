package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.IngestVariant;
import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn;
import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn.BulkVariant;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategoryCustomsProfileEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryCustomsProfileRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Lo que una ficha que llega por el bus tiene que dejar en destino: lo recibido manda, las variantes
 * casan por la firma de sus opciones y la aduana incompleta no pasa.
 *
 * <p>Cada caso describe qué dejaba mal producción antes de esto (medido el 19-nov-2026 sobre 1.980
 * productos: 60 con distinto número de variantes, 22 con variantes inactivas en origen y activas en
 * destino, 38 con otro peso de producto, 272 con otra categoría).
 */
class BusSheetReceivedTest {

    private static Map<String, String> options(String color, String sizeValue) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("颜色", color);
        m.put("尺码", sizeValue);
        return m;
    }

    private static BulkVariant variant(String sku, Map<String, String> opts, Integer measuredWeight, Boolean active) {
        BulkVariant v = new BulkVariant();
        v.setSku(sku);
        v.setOptionValues(opts);
        v.setWeightGrams(measuredWeight);
        v.setActive(active);
        return v;
    }

    private static ProductVariantEntity existing(String sku, Map<String, String> opts, Integer measuredWeight) {
        ProductVariantEntity pv = new ProductVariantEntity();
        pv.setSku(sku);
        pv.setOptions(opts);
        pv.setWeightGrams(measuredWeight);
        pv.setActive(true);
        return pv;
    }

    // ────────────────────────────────────────────── la firma de la variante

    @Test
    @DisplayName("La firma no depende del orden de las opciones ni del idioma de su eje")
    void theSignatureDoesNotDependOnAxisOrderOrLanguage() {
        Map<String, String> reversed = new LinkedHashMap<>();
        reversed.put("Talla", "M");
        reversed.put("Color", "Rojo");
        Map<String, String> inChinese = new LinkedHashMap<>();
        inChinese.put("颜色", "Rojo");
        inChinese.put("尺码", "M");

        assertThat(VariantSignature.de(reversed)).isEqualTo(VariantSignature.de(inChinese));
        assertThat(VariantSignature.de(null)).isEmpty();
        assertThat(VariantSignature.de(Map.of())).isEmpty();
        assertThat(VariantSignature.de(options("Rojo", "M"))).isNotEqualTo(VariantSignature.de(options("Rojo", "L")));
    }

    @Test
    @DisplayName("Una variante sin SKU recibe el mismo identificador aunque cambie su posición en la lista")
    void theGeneratedIdentifierDoesNotDependOnPosition() {
        // Qué se rompía: el identificador salía de la posición (X-1, X-2), y al cambiar el orden entre un
        // export y el siguiente los datos de una variante se escribían en otra.
        BulkProductDtoIn a = new BulkProductDtoIn();
        a.setVariants(List.of(variant(null, options("Rojo", "M"), 100, null),
                variant(null, options("Azul", "M"), 200, null)));
        BulkProductDtoIn b = new BulkProductDtoIn();
        b.setVariants(List.of(variant(null, options("Azul", "M"), 200, null),
                variant(null, options("Rojo", "M"), 100, null)));

        List<IngestVariant> outbound = BulkProductStructure.variantsOf(a, "X", "t", BigDecimal.ONE);
        List<IngestVariant> idb = BulkProductStructure.variantsOf(b, "X", "t", BigDecimal.ONE);

        assertThat(outbound.get(0).externalId()).isEqualTo(idb.get(1).externalId());
        assertThat(outbound.get(1).externalId()).isEqualTo(idb.get(0).externalId());
        assertThat(outbound.get(0).externalId()).isNotEqualTo(outbound.get(1).externalId());
    }

    @Test
    @DisplayName("Dos variantes sin SKU con las mismas opciones no comparten identificador")
    void repeatedSignaturesFallBackToTheOrdinal() {
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variant(null, options("Rojo", "M"), null, null),
                variant(null, options("Rojo", "M"), null, null)));

        List<IngestVariant> v = BulkProductStructure.variantsOf(r, "X", "t", BigDecimal.ONE);

        assertThat(v.get(0).externalId()).isNotEqualTo(v.get(1).externalId());
    }

    @Test
    @DisplayName("Con SKU del proveedor se respeta tal cual")
    void withSkuItIsRespected() {
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variant("SKU-9", options("Rojo", "M"), null, null)));

        assertThat(BulkProductStructure.variantsOf(r, "X", "t", BigDecimal.ONE).get(0).externalId()).isEqualTo("SKU-9");
    }

    // ────────────────────────────────────────────── pesos y estado por variante

    @Test
    @DisplayName("El peso de una variante SIN SKU llega a destino, casada por la firma de sus opciones")
    void theWeightOfTheVariantWithoutSkuArrives() {
        // Qué se perdía: 4 de 38.357 variantes sin peso en producción. Poco, pero cada una es una guía que
        // se cotiza con el peso genérico del producto y se reclama después.
        ProductEntity p = new ProductEntity();
        ProductVariantEntity red = existing(null, options("Rojo", "M"), null);
        ProductVariantEntity blue = existing(null, options("Azul", "M"), null);
        p.setVariants(new ArrayList<>(List.of(red, blue)));
        BulkProductDtoIn r = new BulkProductDtoIn();
        // Orden contrario al de la base: no puede importar.
        r.setVariants(List.of(variant(null, options("Azul", "M"), 222, null),
                variant(null, options("Rojo", "M"), 111, null)));

        BulkProductFields.applyVariantLogistics(p, r, SheetOrigin.BUS);

        assertThat(red.getWeightGrams()).isEqualTo(111);
        assertThat(blue.getWeightGrams()).isEqualTo(222);
    }

    @Test
    @DisplayName("La variante inactiva en origen queda inactiva en destino")
    void theInactiveVariantIsRespected() {
        ProductEntity p = new ProductEntity();
        ProductVariantEntity v = existing("S1", options("Rojo", "M"), 100);
        p.setVariants(new ArrayList<>(List.of(v)));
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variant("S1", options("Rojo", "M"), 100, false)));

        BulkProductFields.applyVariantLogistics(p, r, SheetOrigin.BUS);

        assertThat(v.isActive()).isFalse();
    }

    @Test
    @DisplayName("Sin 'active' en la ficha la variante no se toca (los JSON de carga de siempre)")
    void withoutActiveItIsNotTouched() {
        ProductEntity p = new ProductEntity();
        ProductVariantEntity v = existing("S1", options("Rojo", "M"), 100);
        p.setVariants(new ArrayList<>(List.of(v)));
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variant("S1", options("Rojo", "M"), 100, null)));

        BulkProductFields.applyVariantLogistics(p, r, SheetOrigin.CARGA_MANUAL);

        assertThat(v.isActive()).isTrue();
    }

    @Test
    @DisplayName("Por el bus, un peso que origen ya no tiene VACÍA el de destino; en la carga manual se conserva")
    void emptyWeightErasesViaTheBusButNotOnManualLoad() {
        ProductVariantEntity viaBus = existing("S1", options("Rojo", "M"), 500);
        ProductVariantEntity manual = existing("S1", options("Rojo", "M"), 500);
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variant("S1", options("Rojo", "M"), null, null)));
        ProductEntity pb = new ProductEntity();
        pb.setVariants(new ArrayList<>(List.of(viaBus)));
        ProductEntity pm = new ProductEntity();
        pm.setVariants(new ArrayList<>(List.of(manual)));

        BulkProductFields.applyVariantLogistics(pb, r, SheetOrigin.BUS);
        BulkProductFields.applyVariantLogistics(pm, r, SheetOrigin.CARGA_MANUAL);

        assertThat(viaBus.getWeightGrams()).isNull();
        assertThat(manual.getWeightGrams()).isEqualTo(500);
    }

    // ────────────────────────────────────────────── lo recibido manda

    @Test
    @DisplayName("Por el bus un campo aduanero vacío vacía el de destino")
    void emptyFieldErasesViaTheBus() {
        ProductEntity p = new ProductEntity();
        p.setHsCode("620463");
        p.setCustomsMaterial("cotton");
        p.setCustomsUsage("wear");
        p.setBatteryType("LITHIUM");
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setCountryOfOrigin("CN");

        BulkProductFields.applyCustomsFields(p, r, SheetOrigin.BUS);

        assertThat(p.getHsCode()).isNull();
        assertThat(p.getCustomsMaterial()).isNull();
        assertThat(p.getCustomsUsage()).isNull();
        // La columna de batería no admite nulo: vacío significa «sin batería».
        assertThat(p.getBatteryType()).isEqualTo("NONE");
        assertThat(p.getCountryOfOrigin()).isEqualTo("CN");
    }

    @Test
    @DisplayName("En la carga manual un campo ausente NO borra lo que había: sigue como hoy")
    void missingFieldDoesNotEraseOnManualLoad() {
        ProductEntity p = new ProductEntity();
        p.setHsCode("620463");
        p.setBatteryType("LITHIUM");

        BulkProductFields.applyCustomsFields(p, new BulkProductDtoIn(), SheetOrigin.CARGA_MANUAL);

        assertThat(p.getHsCode()).isEqualTo("620463");
        assertThat(p.getBatteryType()).isEqualTo("LITHIUM");
    }

    @Test
    @DisplayName("Por el bus el peso y las medidas del paquete llegan exactos")
    void thePackageWeightArrivesExactViaTheBus() {
        ProductEntity p = new ProductEntity();
        p.setPackageWeightGrams(900);
        p.setLengthMm(300);

        BulkProductFields.applyPackageDimensions(p, new BulkProductDtoIn(), SheetOrigin.BUS);
        assertThat(p.getPackageWeightGrams()).isNull();
        assertThat(p.getLengthMm()).isNull();

        p.setPackageWeightGrams(900);
        BulkProductFields.applyPackageDimensions(p, new BulkProductDtoIn(), SheetOrigin.CARGA_MANUAL);
        assertThat(p.getPackageWeightGrams()).isEqualTo(900);
    }

    @Test
    @DisplayName("Una batería NONE explícita no se sustituye por la del perfil de la categoría")
    void noExplicitBatteryIsFilledFromTheProfile() {
        // Qué se rompía: un producto verificado SIN batería en origen llegaba a producción con batería
        // (la del perfil de su categoría allí), y con ella a otro canal y a otra tarifa.
        CategoryCustomsProfileRepository repo = mock(CategoryCustomsProfileRepository.class);
        CategoryCustomsProfileEntity profile = CategoryCustomsProfileEntity.builder().categorySlug("elec-01")
                .hsCode("8517").batteryType("LITHIUM_ION").build();
        when(repo.findByCategorySlug(anyString())).thenReturn(Optional.of(profile));
        CustomsProfileService service = new CustomsProfileService(repo);
        ProductEntity explicit = new ProductEntity();
        explicit.setBatteryType("NONE");
        ProductEntity gap = new ProductEntity();
        gap.setBatteryType("NONE");

        service.applyDefaults(explicit, "elec-01", true);
        service.applyDefaults(gap, "elec-01");

        assertThat(explicit.getBatteryType()).isEqualTo("NONE");
        // El camino de siempre (carga manual) sigue rellenando el hueco.
        assertThat(gap.getBatteryType()).isEqualTo("LITHIUM_ION");
    }

    // ────────────────────────────────────────────── puerta de destino

    @Test
    @DisplayName("La ficha sin partida, sin origen y sin peso se señala entera, no el primer dato")
    void theIncompleteSheetIsReportedWhole() {
        BulkProductDtoIn r = new BulkProductDtoIn();

        assertThat(CustomsDataCheck.missingInProductSheet(r)).containsExactly(CustomsDataCheck.CustomsField.HS_CODE,
                CustomsDataCheck.CustomsField.ORIGIN_COUNTRY, CustomsDataCheck.CustomsField.UNIT_WEIGHT);
    }

    @Test
    @DisplayName("El peso de las variantes sirve si TODAS lo traen; basta una sin él para rechazar")
    void theVariantWeightsMustComeInAll() {
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setHsCode("620463");
        r.setCountryOfOrigin("CN");
        r.setVariants(List.of(variant("A", Map.of(), 100, null), variant("B", Map.of(), null, null)));

        assertThat(CustomsDataCheck.missingInProductSheet(r))
                .containsExactly(CustomsDataCheck.CustomsField.UNIT_WEIGHT);

        r.setVariants(List.of(variant("A", Map.of(), 100, null), variant("B", Map.of(), 80, null)));
        assertThat(CustomsDataCheck.missingInProductSheet(r)).isEmpty();
    }

    @Test
    @DisplayName("Una ficha completa pasa la puerta de destino")
    void theCompleteSheetPasses() {
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setHsCode("620463");
        r.setCountryOfOrigin("CN");
        r.setPackageWeightGrams(300);

        assertThat(CustomsDataCheck.missingInProductSheet(r)).isEmpty();
    }

    @Test
    @DisplayName("Desde la versión 4 la ficha es completa y manda; antes no")
    void theVersionDecidesWhetherWhatWasReceivedWins() {
        assertThat(SheetOrigin.fromBus(3)).isEqualTo(SheetOrigin.BUS_ANTERIOR);
        assertThat(SheetOrigin.fromBus(3).receivedPrevails()).isFalse();
        assertThat(SheetOrigin.fromBus(4)).isEqualTo(SheetOrigin.BUS);
        assertThat(SheetOrigin.fromBus(4).receivedPrevails()).isTrue();
        assertThat(SheetOrigin.CARGA_MANUAL.esBus()).isFalse();
    }
}
