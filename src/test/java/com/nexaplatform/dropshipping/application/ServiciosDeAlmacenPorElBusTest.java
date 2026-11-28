package com.nexaplatform.dropshipping.application;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.api.dto.in.BulkProductDtoIn;
import com.nexaplatform.dropshipping.api.mapper.ProductBulkExportMapper;
import com.nexaplatform.dropshipping.application.service.BulkProductFields;
import com.nexaplatform.dropshipping.application.service.OrigenDeFicha;
import com.nexaplatform.dropshipping.infrastructure.integration.bus.ProductoCertificado;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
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
 * aplicación al producto de destino. El lector es el MISMO que usa {@code CatalogoBusConsumer}.
 */
class ServiciosDeAlmacenPorElBusTest {

    /** Igual que el del consumidor: tolera lo que no conoce, que es lo que deja leer mensajes futuros. */
    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static ProductEntity producto(BigDecimal etiquetado, BigDecimal reempaquetado) {
        ProductEntity p = ProductEntity.builder().source("1688").externalId("OFFER-9").titleZh("鞋")
                .basePrice(new BigDecimal("10")).currency("CNY").build();
        p.setEtiquetadoCny(etiquetado);
        p.setReempaquetadoCny(reempaquetado);
        ProductVariantEntity v = ProductVariantEntity.builder().product(p).sku("SKU-1").price(new BigDecimal("10"))
                .stock(1).options(Map.of()).active(true).build();
        p.setVariants(List.of(v));
        return p;
    }

    private static BulkProductDtoIn viajaPorElBus(ProductEntity origen) throws Exception {
        BulkProductDtoIn ficha = new ProductBulkExportMapper().toBulk(origen, List.of(), List.of(), List.of(),
                List.of());
        String json = MAPPER.writeValueAsString(ProductoCertificado.de(ficha));
        return MAPPER.readValue(json, ProductoCertificado.class).ficha();
    }

    @Test
    @DisplayName("un producto con valores propios llega a PRO con los mismos valores, cero incluido")
    void idaYVuelta() throws Exception {
        ProductEntity destino = new ProductEntity();

        BulkProductFields.applyWarehouseServices(destino,
                viajaPorElBus(producto(new BigDecimal("1.5000"), BigDecimal.ZERO)), OrigenDeFicha.BUS);

        assertThat(destino.getEtiquetadoCny()).isEqualByComparingTo("1.5");
        // Un cero propio NO es «hereda»: tiene que llegar como cero.
        assertThat(destino.getReempaquetadoCny()).isNotNull().isZero();
    }

    @Test
    @DisplayName("nulo viaja como nulo: el destino hereda SU global, y si ya tenía valor propio vuelve a heredar")
    void nuloViajaComoNulo() throws Exception {
        ProductEntity destino = new ProductEntity();
        destino.setEtiquetadoCny(new BigDecimal("3"));
        destino.setReempaquetadoCny(new BigDecimal("4"));

        BulkProductFields.applyWarehouseServices(destino, viajaPorElBus(producto(null, null)), OrigenDeFicha.BUS);

        // El evento es un «así queda ahora»: si en PRE el producto volvió a heredar, en PRO también.
        assertThat(destino.getEtiquetadoCny()).isNull();
        assertThat(destino.getReempaquetadoCny()).isNull();
    }

    @Test
    @DisplayName("un mensaje viejo sin los campos deja nulos (hereda) y se lee sin error")
    void unMensajeViejoSinLosCampos() throws Exception {
        // Un mensaje de la v4 anterior a este cambio: ni rastro de los campos.
        String json = """
                {"version":4,"evento":"producto.certificado","ocurrido":"2026-11-20T10:00:00Z",
                 "ficha":{"externalId":"OFFER-9","price":10,"shippingCny":1}}""";
        BulkProductDtoIn ficha = MAPPER.readValue(json, ProductoCertificado.class).ficha();
        ProductEntity destino = new ProductEntity();

        BulkProductFields.applyWarehouseServices(destino, ficha, OrigenDeFicha.delBus(4));

        assertThat(ficha.getEtiquetadoCny()).isNull();
        assertThat(destino.getEtiquetadoCny()).isNull();
        assertThat(destino.getReempaquetadoCny()).isNull();
    }

    @Test
    @DisplayName("un PRO con el contrato anterior ignora los campos nuevos en vez de rechazar el mensaje")
    void unConsumidorAnteriorNoRechazaElMensaje() throws Exception {
        String json = MAPPER.writeValueAsString(ProductoCertificado.de(new ProductBulkExportMapper()
                .toBulk(producto(new BigDecimal("2"), null), List.of(), List.of(), List.of(), List.of())));
        ObjectMapper deLaVersionAnterior = new ObjectMapper().findAndRegisterModules()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

        assertThat(deLaVersionAnterior.readTree(json).at("/ficha/etiquetadoCny").decimalValue())
                .isEqualByComparingTo("2");
        assertThat(MAPPER.readValue(json, ProductoCertificado.class).version()).isEqualTo(4);
    }

    @Test
    @DisplayName("una carga manual sin los campos CONSERVA el valor del administrador; con valor, manda")
    void laCargaManualNoBorraElValorDelAdministrador() {
        // El scraper reimporta el catálogo entero sin hablar de estos campos. Si cada pasada los
        // devolviera a nulo, el trabajo del panel duraría hasta la siguiente extracción.
        ProductEntity existente = new ProductEntity();
        existente.setEtiquetadoCny(new BigDecimal("1.5"));
        existente.setReempaquetadoCny(new BigDecimal("2"));
        BulkProductDtoIn fila = new BulkProductDtoIn();
        fila.setReempaquetadoCny(new BigDecimal("0.7"));

        BulkProductFields.applyWarehouseServices(existente, fila, OrigenDeFicha.CARGA_MANUAL);

        assertThat(existente.getEtiquetadoCny()).isEqualByComparingTo("1.5");
        assertThat(existente.getReempaquetadoCny()).isEqualByComparingTo("0.7");
    }

    @Test
    @DisplayName("un producto nuevo por carga manual sin los campos nace heredando el global")
    void unProductoNuevoNaceHeredando() {
        ProductEntity nuevo = new ProductEntity();

        BulkProductFields.applyWarehouseServices(nuevo, new BulkProductDtoIn(), OrigenDeFicha.CARGA_MANUAL);

        assertThat(nuevo.getEtiquetadoCny()).isNull();
        assertThat(nuevo.getReempaquetadoCny()).isNull();
    }

    @Test
    @DisplayName("un mensaje anterior a la v4 no borra el valor del destino: no es un «así queda ahora»")
    void unMensajeAnteriorALaV4NoBorra() {
        ProductEntity destino = new ProductEntity();
        destino.setEtiquetadoCny(new BigDecimal("1"));

        BulkProductFields.applyWarehouseServices(destino, new BulkProductDtoIn(), OrigenDeFicha.delBus(3));

        assertThat(destino.getEtiquetadoCny()).isEqualByComparingTo("1");
    }
}
