package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.service.IdentificadoresDeProducto.Ids;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Los PID que exige la aduana de la UE desde el 1-nov-2026.
 *
 * <p>Qué se rompería en producción: un identificador de relleno (un carácter, N/A, ceros) o con caracteres
 * no ASCII hace que YunExpress rechace la guía o que la aduana trate el paquete como sin identificar y lo
 * retenga; un GTIN inventado es peor que ninguno.
 */
class IdentificadoresDeProductoTest {

    private static ProductEntity producto(String source, String externalId) {
        ProductEntity p = new ProductEntity();
        p.setSource(source);
        p.setExternalId(externalId);
        return p;
    }

    private static ProductVariantEntity variante(String externalId, String supplierSkuId, String barcode) {
        ProductVariantEntity v = new ProductVariantEntity();
        v.setExternalId(externalId);
        v.setSupplierSkuId(supplierSkuId);
        v.setBarcode(barcode);
        return v;
    }

    @Test
    @DisplayName("M-PID y NS-PID de un producto de 1688 con variante y SKU de proveedor")
    void productoConVarianteYSku() {
        Ids ids = IdentificadoresDeProducto.de(producto("1688", "1000019252366"),
                variante("6115376535433", "5551234567", null));

        assertThat(ids.mpid()).isEqualTo("NX036-1000019252366-6115376535433");
        assertThat(ids.nspid()).isEqualTo("1688-1000019252366-5551234567");
        assertThat(ids.spid()).isNull();
    }

    @Test
    @DisplayName("una variante sin supplierSkuId deja el NS-PID en 1688-<offer id>")
    void varianteSinSupplierSku() {
        Ids ids = IdentificadoresDeProducto.de(producto("1688", "1000019252366"),
                variante("6115376535433", null, null));

        assertThat(ids.nspid()).isEqualTo("1688-1000019252366");
        assertThat(ids.mpid()).isEqualTo("NX036-1000019252366-6115376535433");
    }

    @Test
    @DisplayName("sin variante solo va el identificador del producto")
    void sinVariante() {
        Ids ids = IdentificadoresDeProducto.de(producto(null, "1000019252366"), null);

        assertThat(ids.mpid()).isEqualTo("NX036-1000019252366");
        assertThat(ids.nspid()).isEqualTo("1688-1000019252366");
        assertThat(ids.spid()).isNull();
    }

    @Test
    @DisplayName("si el origen no es 1688 el NS-PID lleva el origen en mayúsculas ASCII")
    void otroOrigen() {
        Ids ids = IdentificadoresDeProducto.de(producto("aliexpréss", "998877"), null);

        assertThat(ids.nspid()).isEqualTo("ALIEXPRESS-998877");
    }

    @Test
    @DisplayName("sin producto no hay ningún PID")
    void sinProducto() {
        assertThat(IdentificadoresDeProducto.de(null, null)).isEqualTo(new Ids(null, null, null));
    }

    @Test
    @DisplayName("se saneó a ASCII: acentos fuera y todo lo que no sea [A-Za-z0-9._-] descartado")
    void saneadoAscii() {
        Ids ids = IdentificadoresDeProducto.de(producto("1688", "ab/ç 12:é.x_y-z"), null);

        assertThat(ids.mpid()).isEqualTo("NX036-abc12e.x_y-z");
        assertThat(ids.mpid()).matches("[A-Za-z0-9._-]+");
    }

    @Test
    @DisplayName("un identificador chino se descarta entero y el PID queda vacío")
    void identificadorSoloChino() {
        Ids ids = IdentificadoresDeProducto.de(producto("1688", "商品编号"), null);

        assertThat(ids.mpid()).isNull();
        assertThat(ids.nspid()).isNull();
    }

    @Test
    @DisplayName("cada valor se recorta a 70 caracteres")
    void recorteA70() {
        Ids ids = IdentificadoresDeProducto.de(producto("1688", "1".repeat(3) + "2".repeat(100)),
                variante("9".repeat(50), "8".repeat(50), null));

        assertThat(ids.mpid()).hasSize(70).startsWith("NX036-");
        assertThat(ids.nspid()).hasSize(70).startsWith("1688-");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "x", "N/A", "n/a", "NA", "null", "none", "000000", "0.0", "1111", "aaaa", "-", "  "})
    @DisplayName("un identificador de relleno del producto deja el PID vacío (lo bloquea el envío a la UE)")
    void rellenoEnElProducto(String relleno) {
        Ids ids = IdentificadoresDeProducto.de(producto("1688", relleno), null);

        assertThat(ids.mpid()).isNull();
        assertThat(ids.nspid()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "N/A", "0000", "7777"})
    @DisplayName("una pieza de variante de relleno se omite pero el PID del producto se conserva")
    void rellenoEnLaVariante(String relleno) {
        Ids ids = IdentificadoresDeProducto.de(producto("1688", "123456"), variante(relleno, relleno, null));

        assertThat(ids.mpid()).isEqualTo("NX036-123456");
        assertThat(ids.nspid()).isEqualTo("1688-123456");
    }

    @ParameterizedTest
    @ValueSource(strings = {"4006381333931", "96385074", "036000291452", "00012345600012", "10614141000415"})
    @DisplayName("GTIN-8, UPC-A, EAN-13 y GTIN-14 con dígito de control correcto se aceptan")
    void gtinValido(String gtin) {
        assertThat(IdentificadoresDeProducto.gtinValido(gtin)).isEqualTo(gtin);
        assertThat(
                IdentificadoresDeProducto.de(producto("1688", "123456"), variante(null, null, " " + gtin + " ")).spid())
                .isEqualTo(gtin);
    }

    @ParameterizedTest
    @ValueSource(strings = {"4006381333932", "96385075", "123456789013", "400638133393", "40063813339311",
            "40063813339A1", "0000000000000", "", "6115376535433"})
    @DisplayName("dígito de control erróneo, longitud no válida, letras o ceros: no es GTIN")
    void gtinInvalido(String codigo) {
        assertThat(IdentificadoresDeProducto.gtinValido(codigo)).isNull();
        assertThat(IdentificadoresDeProducto.de(producto("1688", "123456"), variante(null, null, codigo)).spid())
                .isNull();
    }

    @Test
    @DisplayName("un barcode nulo no es GTIN")
    void gtinNulo() {
        assertThat(IdentificadoresDeProducto.gtinValido(null)).isNull();
    }

    @Test
    @DisplayName("une valores distintos con coma, en orden y sin repetir")
    void uneDistintos() {
        assertThat(IdentificadoresDeProducto.une(Arrays.asList("A-1", null, "B-2", "A-1", " ", "C-3")))
                .isEqualTo("A-1,B-2,C-3");
        assertThat(IdentificadoresDeProducto.une(Arrays.asList(null, ""))).isNull();
        assertThat(IdentificadoresDeProducto.une(List.of())).isNull();
    }

    @Test
    @DisplayName("la longitud unida cuenta las comas y es cero sin valores")
    void longitudUnida() {
        assertThat(IdentificadoresDeProducto.longitudUnida(List.of("AB", "CD", "AB"))).isEqualTo(5);
        assertThat(IdentificadoresDeProducto.longitudUnida(List.of())).isZero();
    }
}
