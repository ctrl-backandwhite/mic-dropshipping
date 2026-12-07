package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.dto.CatalogDtos.IngestVariant;
import com.nexaplatform.dropshipping.api.dto.in.BulkProductDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.BulkProductDtoIn.BulkVariant;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CategoryCustomsProfileEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryCustomsProfileRepository;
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
class FichaDelBusRecibidaTest {

    private static Map<String, String> opciones(String color, String talla) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("颜色", color);
        m.put("尺码", talla);
        return m;
    }

    private static BulkVariant variante(String sku, Map<String, String> opts, Integer peso, Boolean activa) {
        BulkVariant v = new BulkVariant();
        v.setSku(sku);
        v.setOptionValues(opts);
        v.setWeightGrams(peso);
        v.setActive(activa);
        return v;
    }

    private static ProductVariantEntity existente(String sku, Map<String, String> opts, Integer peso) {
        ProductVariantEntity pv = new ProductVariantEntity();
        pv.setSku(sku);
        pv.setOptions(opts);
        pv.setWeightGrams(peso);
        pv.setActive(true);
        return pv;
    }

    // ────────────────────────────────────────────── la firma de la variante

    @Test
    @DisplayName("La firma no depende del orden de las opciones ni del idioma de su eje")
    void laFirmaNoDependeDelOrdenNiDelIdiomaDelEje() {
        Map<String, String> alReves = new LinkedHashMap<>();
        alReves.put("Talla", "M");
        alReves.put("Color", "Rojo");
        Map<String, String> enChino = new LinkedHashMap<>();
        enChino.put("颜色", "Rojo");
        enChino.put("尺码", "M");

        assertThat(FirmaDeVariante.de(alReves)).isEqualTo(FirmaDeVariante.de(enChino));
        assertThat(FirmaDeVariante.de(null)).isEmpty();
        assertThat(FirmaDeVariante.de(Map.of())).isEmpty();
        assertThat(FirmaDeVariante.de(opciones("Rojo", "M"))).isNotEqualTo(FirmaDeVariante.de(opciones("Rojo", "L")));
    }

    @Test
    @DisplayName("Una variante sin SKU recibe el mismo identificador aunque cambie su posición en la lista")
    void elIdentificadorGeneradoNoDependeDeLaPosicion() {
        // Qué se rompía: el identificador salía de la posición (X-1, X-2), y al cambiar el orden entre un
        // export y el siguiente los datos de una variante se escribían en otra.
        BulkProductDtoIn a = new BulkProductDtoIn();
        a.setVariants(List.of(variante(null, opciones("Rojo", "M"), 100, null),
                variante(null, opciones("Azul", "M"), 200, null)));
        BulkProductDtoIn b = new BulkProductDtoIn();
        b.setVariants(List.of(variante(null, opciones("Azul", "M"), 200, null),
                variante(null, opciones("Rojo", "M"), 100, null)));

        List<IngestVariant> ida = BulkProductStructure.variantsOf(a, "X", "t", BigDecimal.ONE);
        List<IngestVariant> idb = BulkProductStructure.variantsOf(b, "X", "t", BigDecimal.ONE);

        assertThat(ida.get(0).externalId()).isEqualTo(idb.get(1).externalId());
        assertThat(ida.get(1).externalId()).isEqualTo(idb.get(0).externalId());
        assertThat(ida.get(0).externalId()).isNotEqualTo(ida.get(1).externalId());
    }

    @Test
    @DisplayName("Dos variantes sin SKU con las mismas opciones no comparten identificador")
    void firmasRepetidasCaenAlOrdinal() {
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variante(null, opciones("Rojo", "M"), null, null),
                variante(null, opciones("Rojo", "M"), null, null)));

        List<IngestVariant> v = BulkProductStructure.variantsOf(r, "X", "t", BigDecimal.ONE);

        assertThat(v.get(0).externalId()).isNotEqualTo(v.get(1).externalId());
    }

    @Test
    @DisplayName("Con SKU del proveedor se respeta tal cual")
    void conSkuSeRespeta() {
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variante("SKU-9", opciones("Rojo", "M"), null, null)));

        assertThat(BulkProductStructure.variantsOf(r, "X", "t", BigDecimal.ONE).get(0).externalId()).isEqualTo("SKU-9");
    }

    // ────────────────────────────────────────────── pesos y estado por variante

    @Test
    @DisplayName("El peso de una variante SIN SKU llega a destino, casada por la firma de sus opciones")
    void elPesoDeLaVarianteSinSkuLlega() {
        // Qué se perdía: 4 de 38.357 variantes sin peso en producción. Poco, pero cada una es una guía que
        // se cotiza con el peso genérico del producto y se reclama después.
        ProductEntity p = new ProductEntity();
        ProductVariantEntity rojo = existente(null, opciones("Rojo", "M"), null);
        ProductVariantEntity azul = existente(null, opciones("Azul", "M"), null);
        p.setVariants(new ArrayList<>(List.of(rojo, azul)));
        BulkProductDtoIn r = new BulkProductDtoIn();
        // Orden contrario al de la base: no puede importar.
        r.setVariants(List.of(variante(null, opciones("Azul", "M"), 222, null),
                variante(null, opciones("Rojo", "M"), 111, null)));

        BulkProductFields.applyVariantLogistics(p, r, OrigenDeFicha.BUS);

        assertThat(rojo.getWeightGrams()).isEqualTo(111);
        assertThat(azul.getWeightGrams()).isEqualTo(222);
    }

    @Test
    @DisplayName("La variante inactiva en origen queda inactiva en destino")
    void laVarianteInactivaSeRespeta() {
        ProductEntity p = new ProductEntity();
        ProductVariantEntity v = existente("S1", opciones("Rojo", "M"), 100);
        p.setVariants(new ArrayList<>(List.of(v)));
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variante("S1", opciones("Rojo", "M"), 100, false)));

        BulkProductFields.applyVariantLogistics(p, r, OrigenDeFicha.BUS);

        assertThat(v.isActive()).isFalse();
    }

    @Test
    @DisplayName("Sin 'active' en la ficha la variante no se toca (los JSON de carga de siempre)")
    void sinActiveNoSeToca() {
        ProductEntity p = new ProductEntity();
        ProductVariantEntity v = existente("S1", opciones("Rojo", "M"), 100);
        p.setVariants(new ArrayList<>(List.of(v)));
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variante("S1", opciones("Rojo", "M"), 100, null)));

        BulkProductFields.applyVariantLogistics(p, r, OrigenDeFicha.CARGA_MANUAL);

        assertThat(v.isActive()).isTrue();
    }

    @Test
    @DisplayName("Por el bus, un peso que origen ya no tiene VACÍA el de destino; en la carga manual se conserva")
    void elPesoVacioVaciaPorElBusPeroNoEnLaCargaManual() {
        ProductVariantEntity porBus = existente("S1", opciones("Rojo", "M"), 500);
        ProductVariantEntity manual = existente("S1", opciones("Rojo", "M"), 500);
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variante("S1", opciones("Rojo", "M"), null, null)));
        ProductEntity pb = new ProductEntity();
        pb.setVariants(new ArrayList<>(List.of(porBus)));
        ProductEntity pm = new ProductEntity();
        pm.setVariants(new ArrayList<>(List.of(manual)));

        BulkProductFields.applyVariantLogistics(pb, r, OrigenDeFicha.BUS);
        BulkProductFields.applyVariantLogistics(pm, r, OrigenDeFicha.CARGA_MANUAL);

        assertThat(porBus.getWeightGrams()).isNull();
        assertThat(manual.getWeightGrams()).isEqualTo(500);
    }

    // ────────────────────────────────────────────── lo recibido manda

    @Test
    @DisplayName("Por el bus un campo aduanero vacío vacía el de destino")
    void campoVacioVaciaPorElBus() {
        ProductEntity p = new ProductEntity();
        p.setHsCode("620463");
        p.setCustomsMaterial("cotton");
        p.setCustomsUsage("wear");
        p.setBatteryType("LITHIUM");
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setCountryOfOrigin("CN");

        BulkProductFields.applyCustomsFields(p, r, OrigenDeFicha.BUS);

        assertThat(p.getHsCode()).isNull();
        assertThat(p.getCustomsMaterial()).isNull();
        assertThat(p.getCustomsUsage()).isNull();
        // La columna de batería no admite nulo: vacío significa «sin batería».
        assertThat(p.getBatteryType()).isEqualTo("NONE");
        assertThat(p.getCountryOfOrigin()).isEqualTo("CN");
    }

    @Test
    @DisplayName("En la carga manual un campo ausente NO borra lo que había: sigue como hoy")
    void campoAusenteNoBorraEnLaCargaManual() {
        ProductEntity p = new ProductEntity();
        p.setHsCode("620463");
        p.setBatteryType("LITHIUM");

        BulkProductFields.applyCustomsFields(p, new BulkProductDtoIn(), OrigenDeFicha.CARGA_MANUAL);

        assertThat(p.getHsCode()).isEqualTo("620463");
        assertThat(p.getBatteryType()).isEqualTo("LITHIUM");
    }

    @Test
    @DisplayName("Por el bus el peso y las medidas del paquete llegan exactos")
    void elPesoDelPaqueteLlegaExactoPorElBus() {
        ProductEntity p = new ProductEntity();
        p.setPackageWeightGrams(900);
        p.setLengthMm(300);

        BulkProductFields.applyPackageDimensions(p, new BulkProductDtoIn(), OrigenDeFicha.BUS);
        assertThat(p.getPackageWeightGrams()).isNull();
        assertThat(p.getLengthMm()).isNull();

        p.setPackageWeightGrams(900);
        BulkProductFields.applyPackageDimensions(p, new BulkProductDtoIn(), OrigenDeFicha.CARGA_MANUAL);
        assertThat(p.getPackageWeightGrams()).isEqualTo(900);
    }

    @Test
    @DisplayName("Una batería NONE explícita no se sustituye por la del perfil de la categoría")
    void ningunaBateriaExplicitaNoSeRellenaConElPerfil() {
        // Qué se rompía: un producto verificado SIN batería en origen llegaba a producción con batería
        // (la del perfil de su categoría allí), y con ella a otro canal y a otra tarifa.
        CategoryCustomsProfileRepository repo = mock(CategoryCustomsProfileRepository.class);
        CategoryCustomsProfileEntity perfil = CategoryCustomsProfileEntity.builder().categorySlug("elec-01")
                .hsCode("8517").batteryType("LITHIUM_ION").build();
        when(repo.findByCategorySlug(anyString())).thenReturn(Optional.of(perfil));
        CustomsProfileService service = new CustomsProfileService(repo);
        ProductEntity explicito = new ProductEntity();
        explicito.setBatteryType("NONE");
        ProductEntity hueco = new ProductEntity();
        hueco.setBatteryType("NONE");

        service.applyDefaults(explicito, "elec-01", true);
        service.applyDefaults(hueco, "elec-01");

        assertThat(explicito.getBatteryType()).isEqualTo("NONE");
        // El camino de siempre (carga manual) sigue rellenando el hueco.
        assertThat(hueco.getBatteryType()).isEqualTo("LITHIUM_ION");
    }

    // ────────────────────────────────────────────── puerta de destino

    @Test
    @DisplayName("La ficha sin partida, sin origen y sin peso se señala entera, no el primer dato")
    void laFichaIncompletaSeSenalaEntera() {
        BulkProductDtoIn r = new BulkProductDtoIn();

        assertThat(CustomsDataCheck.faltantesDeFicha(r)).containsExactly(CustomsDataCheck.CustomsField.HS_CODE,
                CustomsDataCheck.CustomsField.ORIGIN_COUNTRY, CustomsDataCheck.CustomsField.UNIT_WEIGHT);
    }

    @Test
    @DisplayName("El peso de las variantes sirve si TODAS lo traen; basta una sin él para rechazar")
    void elPesoDeLasVariantesDebeVenirEnTodas() {
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setHsCode("620463");
        r.setCountryOfOrigin("CN");
        r.setVariants(List.of(variante("A", Map.of(), 100, null), variante("B", Map.of(), null, null)));

        assertThat(CustomsDataCheck.faltantesDeFicha(r)).containsExactly(CustomsDataCheck.CustomsField.UNIT_WEIGHT);

        r.setVariants(List.of(variante("A", Map.of(), 100, null), variante("B", Map.of(), 80, null)));
        assertThat(CustomsDataCheck.faltantesDeFicha(r)).isEmpty();
    }

    @Test
    @DisplayName("Una ficha completa pasa la puerta de destino")
    void laFichaCompletaPasa() {
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setHsCode("620463");
        r.setCountryOfOrigin("CN");
        r.setPackageWeightGrams(300);

        assertThat(CustomsDataCheck.faltantesDeFicha(r)).isEmpty();
    }

    @Test
    @DisplayName("Desde la versión 4 la ficha es completa y manda; antes no")
    void laVersionDecideSiLoRecibidoManda() {
        assertThat(OrigenDeFicha.delBus(3)).isEqualTo(OrigenDeFicha.BUS_ANTERIOR);
        assertThat(OrigenDeFicha.delBus(3).loRecibidoManda()).isFalse();
        assertThat(OrigenDeFicha.delBus(4)).isEqualTo(OrigenDeFicha.BUS);
        assertThat(OrigenDeFicha.delBus(4).loRecibidoManda()).isTrue();
        assertThat(OrigenDeFicha.CARGA_MANUAL.esBus()).isFalse();
    }
}
