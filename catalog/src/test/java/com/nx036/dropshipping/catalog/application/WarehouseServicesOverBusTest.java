package com.nx036.dropshipping.catalog.application;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn;
import com.nx036.dropshipping.catalog.api.mapper.ProductBulkExportMapper;
import com.nx036.dropshipping.catalog.application.service.BulkProductFields;
import com.nx036.dropshipping.catalog.application.service.SheetOrigin;
import com.nx036.dropshipping.catalog.infrastructure.integration.bus.CertifiedProduct;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Etiquetado y reempaquetado por producto VIAJAN por el bus de PRE a PRO (requisito del titular,
 * 27-nov-2026): sin eso, el mismo producto costaría distinto en cada entorno y nadie vería ningún error.
 * El importe GLOBAL no viaja —cada entorno tiene el suyo—, por eso aquí solo hay valores de producto.
 *
 * <p>Ida y vuelta completa: producto → exportador → evento del bus → JSON → lectura del consumidor →
 * aplicación al producto de destino. El lector es el MISMO que usa {@code CatalogBusConsumer}.
 */
class WarehouseServicesOverBusTest {

    /** Igual que el del consumidor: tolera lo que no conoce, que es lo que deja leer mensajes futuros. */
    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static ProductEntity producto(BigDecimal labelling, BigDecimal repacking) {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("OFFER-9").titleZh("鞋")
                .basePrice(new BigDecimal("10")).currency("CNY").build();
        p.setLabelingCny(labelling);
        p.setRepackagingCny(repacking);
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).sku("SKU-1").price(new BigDecimal("10"))
                .stock(1).options(Map.of()).active(true).build();
        p.setVariants(List.of(v));
        return p;
    }

    private static BulkProductDtoIn travelsThroughTheBus(ProductEntity origen) throws Exception {
        BulkProductDtoIn sheet = new ProductBulkExportMapper().toBulk(origen, List.of(), List.of(), List.of(),
                List.of());
        String json = MAPPER.writeValueAsString(CertifiedProduct.de(sheet));
        return MAPPER.readValue(json, CertifiedProduct.class).ficha();
    }

    @Test
    @DisplayName("un producto con valores propios llega a PRO con los mismos valores, cero incluido")
    void roundTrip() throws Exception {
        ProductEntity destination = new ProductEntity();

        BulkProductFields.applyWarehouseServices(destination,
                travelsThroughTheBus(producto(new BigDecimal("1.5000"), BigDecimal.ZERO)), SheetOrigin.BUS);

        assertThat(destination.getLabelingCny()).isEqualByComparingTo("1.5");
        // Un cero propio NO es «hereda»: tiene que llegar como cero.
        assertThat(destination.getRepackagingCny()).isNotNull().isZero();
    }

    @Test
    @DisplayName("nulo viaja como nulo: el destino hereda SU global, y si ya tenía valor propio vuelve a heredar")
    void nullTravelsAsNull() throws Exception {
        ProductEntity destination = new ProductEntity();
        destination.setLabelingCny(new BigDecimal("3"));
        destination.setRepackagingCny(new BigDecimal("4"));

        BulkProductFields.applyWarehouseServices(destination, travelsThroughTheBus(producto(null, null)),
                SheetOrigin.BUS);

        // El evento es un «así queda ahora»: si en PRE el producto volvió a heredar, en PRO también.
        assertThat(destination.getLabelingCny()).isNull();
        assertThat(destination.getRepackagingCny()).isNull();
    }

    @Test
    @DisplayName("un mensaje viejo sin los campos deja nulos (hereda) y se lee sin error")
    void anOldMessageWithoutTheFields() throws Exception {
        // Un mensaje de la v4 anterior a este cambio: ni rastro de los campos.
        String json = """
                {"version":4,"evento":"producto.certificado","ocurrido":"2026-11-20T10:00:00Z",
                 "ficha":{"externalId":"OFFER-9","price":10,"shippingCny":1}}""";
        BulkProductDtoIn sheet = MAPPER.readValue(json, CertifiedProduct.class).ficha();
        ProductEntity destination = new ProductEntity();

        BulkProductFields.applyWarehouseServices(destination, sheet, SheetOrigin.fromBus(4));

        assertThat(sheet.getEtiquetadoCny()).isNull();
        assertThat(destination.getLabelingCny()).isNull();
        assertThat(destination.getRepackagingCny()).isNull();
    }

    @Test
    @DisplayName("un PRO con el contrato anterior ignora los campos nuevos en vez de rechazar el mensaje")
    void anOlderConsumerDoesNotRejectTheMessage() throws Exception {
        String json = MAPPER.writeValueAsString(CertifiedProduct.de(new ProductBulkExportMapper()
                .toBulk(producto(new BigDecimal("2"), null), List.of(), List.of(), List.of(), List.of())));
        ObjectMapper deLaVersionAnterior = new ObjectMapper().findAndRegisterModules()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

        assertThat(deLaVersionAnterior.readTree(json).at("/ficha/etiquetadoCny").decimalValue())
                .isEqualByComparingTo("2");
        assertThat(MAPPER.readValue(json, CertifiedProduct.class).version()).isEqualTo(4);
    }

    @Test
    @DisplayName("una carga manual sin los campos CONSERVA el valor del administrador; con valor, manda")
    void manualLoadDoesNotEraseTheAdminValue() {
        // El scraper reimporta el catálogo entero sin hablar de estos campos. Si cada pasada los
        // devolviera a nulo, el trabajo del panel duraría hasta la siguiente extracción.
        ProductEntity existing = new ProductEntity();
        existing.setLabelingCny(new BigDecimal("1.5"));
        existing.setRepackagingCny(new BigDecimal("2"));
        BulkProductDtoIn fila = new BulkProductDtoIn();
        fila.setReempaquetadoCny(new BigDecimal("0.7"));

        BulkProductFields.applyWarehouseServices(existing, fila, SheetOrigin.CARGA_MANUAL);

        assertThat(existing.getLabelingCny()).isEqualByComparingTo("1.5");
        assertThat(existing.getRepackagingCny()).isEqualByComparingTo("0.7");
    }

    @Test
    @DisplayName("un producto nuevo por carga manual sin los campos nace heredando el global")
    void aNewProductStartsOutInheriting() {
        ProductEntity newOne = new ProductEntity();

        BulkProductFields.applyWarehouseServices(newOne, new BulkProductDtoIn(), SheetOrigin.CARGA_MANUAL);

        assertThat(newOne.getLabelingCny()).isNull();
        assertThat(newOne.getRepackagingCny()).isNull();
    }

    @Test
    @DisplayName("un mensaje anterior a la v4 no borra el valor del destino: no es un «así queda ahora»")
    void aMessageOlderThanV4DoesNotErase() {
        ProductEntity destination = new ProductEntity();
        destination.setLabelingCny(new BigDecimal("1"));

        BulkProductFields.applyWarehouseServices(destination, new BulkProductDtoIn(), SheetOrigin.fromBus(3));

        assertThat(destination.getLabelingCny()).isEqualByComparingTo("1");
    }
}
