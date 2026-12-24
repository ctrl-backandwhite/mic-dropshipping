package com.nx036.dropshipping.catalog.application;

import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn;
import com.nx036.dropshipping.catalog.api.mapper.ProductBulkExportMapper;
import com.nx036.dropshipping.catalog.application.service.BulkProductFields;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lo que el proveedor cobra de verdad por el porte nacional chino, medido en su ficha.
 *
 * <p>Hasta ahora el ecommerce recibía un ÚNICO importe por variante —{@code shippingCny}, los 6 /
 * 10 / 16 CNY por tramos de peso— y eso sirve para una unidad. Pero el proveedor no cobra por
 * peso: cobra <b>una primera unidad y un incremento por cada siguiente</b>. Medido sobre diez
 * puntos de una ficha real el 25-sep-2026: ¥8 la primera y ¥3 cada siguiente, exacto.
 *
 * <p>Con sólo el importe de una unidad, un pedido de cinco calculaba 5 × 8 = ¥40 cuando el
 * proveedor cobra 8 + 4 × 3 = ¥20. El error es del doble, y siempre en contra: se cotiza de más y
 * se pierde la venta.
 *
 * <p><b>Las dos direcciones tienen que seguir funcionando.</b> Un crawler que todavía no mande la
 * tarifa no puede romper la carga, y este backend no puede exigirla: los 7.649 productos ya
 * cargados no la traen.
 */
class SupplierRateTest {

    private static BulkProductDtoIn.BulkVariant variant(BigDecimal first, BigDecimal next) {
        BulkProductDtoIn.BulkVariant v = new BulkProductDtoIn.BulkVariant();
        v.setSku("SKU-1");
        v.setOptionValues(Map.of("Talla", "M"));
        if (first != null || next != null) {
            v.setSupplierShipping(new BulkProductDtoIn.BulkSupplierShipping(first, next));
        }
        return v;
    }

    private static ProductEntity productWith(BulkProductDtoIn.BulkVariant... variants) {
        ProductEntity p = new ProductEntity();
        ProductVariantEntity pv = new ProductVariantEntity();
        pv.setSku("SKU-1");
        p.setVariants(new java.util.ArrayList<>(List.of(pv)));
        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variants));
        BulkProductFields.applyVariantLogistics(p, r);
        return p;
    }

    @Test
    void the_rate_reaches_the_variant() {
        ProductEntity p = productWith(variant(new BigDecimal("8"), new BigDecimal("3")));

        ProductVariantEntity pv = p.getVariants().get(0);
        assertThat(pv.getSupplierShipFirstCny()).isEqualByComparingTo("8");
        assertThat(pv.getSupplierShipExtraCny()).isEqualByComparingTo("3");
    }

    @Test
    void freight_for_five_units_is_not_five_times_that_of_one() {
        ProductVariantEntity pv = productWith(variant(new BigDecimal("8"), new BigDecimal("3"))).getVariants().get(0);

        assertThat(pv.freightOf(5)).isEqualByComparingTo("20");
    }

    @Test
    void a_single_unit_pays_the_first() {
        ProductVariantEntity pv = productWith(variant(new BigDecimal("8"), new BigDecimal("3"))).getVariants().get(0);

        assertThat(pv.freightOf(1)).isEqualByComparingTo("8");
    }

    @Test
    void without_a_measured_rate_no_freight_is_made_up() {
        ProductVariantEntity pv = productWith(variant(null, null)).getVariants().get(0);

        assertThat(pv.getSupplierShipFirstCny()).isNull();
        assertThat(pv.freightOf(5)).isNull();
    }

    @Test
    void an_order_of_zero_units_pays_no_freight() {
        ProductVariantEntity pv = productWith(variant(new BigDecimal("8"), new BigDecimal("3"))).getVariants().get(0);

        assertThat(pv.freightOf(0)).isEqualByComparingTo("0");
    }

    /**
     * EL control de la retrocompatibilidad hacia atrás: el crawler viejo manda la variante sin
     * hablar de la tarifa. Antes de esto había 7.649 productos así, y una carga que exigiera el
     * campo los habría tumbado todos.
     */
    @Test
    void a_bulk_that_does_not_mention_the_rate_does_not_erase_it() {
        ProductEntity p = new ProductEntity();
        ProductVariantEntity pv = new ProductVariantEntity();
        pv.setSku("SKU-1");
        pv.setSupplierShipFirstCny(new BigDecimal("8"));
        pv.setSupplierShipExtraCny(new BigDecimal("3"));
        p.setVariants(new java.util.ArrayList<>(List.of(pv)));

        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variant(null, null)));
        BulkProductFields.applyVariantLogistics(p, r);

        assertThat(p.getVariants().get(0).getSupplierShipFirstCny()).isEqualByComparingTo("8");
    }

    /**
     * Un incremento de CERO sí es un dato: hay proveedores con porte plano. Tratarlo como ausencia
     * dejaría puesto el incremento anterior y cobraría de más en cada unidad extra.
     */
    @Test
    void a_zero_increment_is_saved() {
        ProductVariantEntity pv = productWith(variant(new BigDecimal("8"), BigDecimal.ZERO)).getVariants().get(0);

        assertThat(pv.getSupplierShipExtraCny()).isEqualByComparingTo("0");
        assertThat(pv.freightOf(10)).isEqualByComparingTo("8");
    }

    /**
     * La tarifa a medias, que es el hueco que descubrió la mutación.
     *
     * <p>Un crawler puede mandar la primera unidad y callarse el incremento —midió un solo punto,
     * o la página no recalculó—. Escribir un nulo encima del incremento medido lo borraría, y a
     * partir de ahí cada unidad extra saldría gratis.
     */
    @Test
    void a_bulk_sending_only_the_first_does_not_erase_the_increment() {
        ProductEntity p = new ProductEntity();
        ProductVariantEntity pv = new ProductVariantEntity();
        pv.setSku("SKU-1");
        pv.setSupplierShipExtraCny(new BigDecimal("3"));
        p.setVariants(new java.util.ArrayList<>(List.of(pv)));

        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variant(new BigDecimal("9"), null)));
        BulkProductFields.applyVariantLogistics(p, r);

        ProductVariantEntity stored = p.getVariants().get(0);
        assertThat(stored.getSupplierShipFirstCny()).isEqualByComparingTo("9");
        assertThat(stored.getSupplierShipExtraCny()).isEqualByComparingTo("3");
    }

    /**
     * Y si de verdad no hay incremento en ninguna parte, el porte no puede reventar: una tarifa a
     * medias es peor que ninguna si tumba el cálculo del pedido entero.
     */
    @Test
    void without_increment_freight_is_that_of_the_first_unit() {
        ProductVariantEntity pv = productWith(variant(new BigDecimal("8"), null)).getVariants().get(0);

        assertThat(pv.getSupplierShipExtraCny()).isNull();
        assertThat(pv.freightOf(5)).isEqualByComparingTo("8");
    }

    /**
     * Y al revés: un bulk que manda sólo el incremento no borra la primera unidad.
     *
     * <p>Lo destapó la mutación. Sin este control, la simetría del método era una apariencia:
     * una mitad estaba protegida por su test y la otra no, y una tarifa con la primera unidad a
     * nulo no se puede calcular — {@code freightOf} devuelve nulo y el pedido se cotiza sin flete.
     */
    @Test
    void a_bulk_sending_only_the_increment_does_not_erase_the_first() {
        ProductEntity p = new ProductEntity();
        ProductVariantEntity pv = new ProductVariantEntity();
        pv.setSku("SKU-1");
        pv.setSupplierShipFirstCny(new BigDecimal("8"));
        p.setVariants(new java.util.ArrayList<>(List.of(pv)));

        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setVariants(List.of(variant(null, new BigDecimal("4"))));
        BulkProductFields.applyVariantLogistics(p, r);

        ProductVariantEntity stored = p.getVariants().get(0);
        assertThat(stored.getSupplierShipFirstCny()).isEqualByComparingTo("8");
        assertThat(stored.getSupplierShipExtraCny()).isEqualByComparingTo("4");
    }

    /**
     * La tarifa es del PROVEEDOR, así que la variante que no declara la suya hereda la del
     * producto.
     *
     * <p>No es un adorno: el crawler sólo consigue medir el 67% de las fichas, y cuando lo logra
     * la medida vale para el proveedor entero. Sin la herencia, una variante añadida después se
     * quedaría sin tarifa aunque su producto la tenga.
     */
    @Test
    void the_variant_inherits_the_product_rate() {
        ProductEntity p = new ProductEntity();
        ProductVariantEntity pv = new ProductVariantEntity();
        pv.setSku("SKU-1");
        p.setVariants(new java.util.ArrayList<>(List.of(pv)));

        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setSupplierShipping(new BulkProductDtoIn.BulkSupplierShipping(new BigDecimal("6"), new BigDecimal("2")));
        r.setVariants(List.of(variant(null, null)));
        BulkProductFields.applyVariantLogistics(p, r);

        assertThat(p.getVariants().get(0).getSupplierShipFirstCny()).isEqualByComparingTo("6");
        assertThat(p.getVariants().get(0).getSupplierShipExtraCny()).isEqualByComparingTo("2");
    }

    /**
     * EL control: lo que la variante declara manda sobre lo heredado. Una talla que se midió
     * aparte no puede perder su medida por el promedio del proveedor.
     */
    @Test
    void what_the_variant_declares_prevails_over_the_inherited() {
        ProductEntity p = new ProductEntity();
        ProductVariantEntity pv = new ProductVariantEntity();
        pv.setSku("SKU-1");
        p.setVariants(new java.util.ArrayList<>(List.of(pv)));

        BulkProductDtoIn r = new BulkProductDtoIn();
        r.setSupplierShipping(new BulkProductDtoIn.BulkSupplierShipping(new BigDecimal("6"), new BigDecimal("2")));
        r.setVariants(List.of(variant(new BigDecimal("8"), new BigDecimal("3"))));
        BulkProductFields.applyVariantLogistics(p, r);

        assertThat(p.getVariants().get(0).getSupplierShipFirstCny()).isEqualByComparingTo("8");
    }

    /**
     * La tarifa tiene que sobrevivir al volcado que propaga el producto al otro entorno.
     *
     * <p>El bus no manda el producto entero: manda identificadores, y el destino lo reimporta con
     * el MISMO formato de bulk que produce {@link ProductBulkExportMapper}. Lo que no salga en ese
     * volcado no llega a producción, y no hay ningún error que lo delate — igual que le pasó al
     * envío por variante, que se perdía en cada ida y vuelta «en silencio» hasta que se añadió su
     * línea.
     *
     * <p>Con la tarifa perdida, pro vuelve a calcular cinco unidades como cinco veces la primera:
     * ¥40 donde el proveedor cobra ¥20.
     */
    @Test
    void the_rate_survives_the_dump_that_propagates_to_production() {
        ProductVariantEntity pv = new ProductVariantEntity();
        pv.setSku("SKU-1");
        pv.setSupplierShipFirstCny(new BigDecimal("8"));
        pv.setSupplierShipExtraCny(new BigDecimal("3"));

        BulkProductDtoIn.BulkVariant dumped = dump(pv);

        assertThat(dumped.getSupplierShipping()).isNotNull();
        assertThat(dumped.getSupplierShipping().getFirstUnitCny()).isEqualByComparingTo("8");
        assertThat(dumped.getSupplierShipping().getExtraUnitCny()).isEqualByComparingTo("3");
    }

    /**
     * EL control: una variante sin tarifa medida no inventa un bloque vacío en el volcado. Un
     * {@code supplierShipping} con los dos importes a nulo llegaría al destino y no diría nada,
     * pero ensucia el payload de las dos de cada tres fichas que no se pueden sondar.
     */
    @Test
    void without_rate_the_dump_has_no_block() {
        ProductVariantEntity pv = new ProductVariantEntity();
        pv.setSku("SKU-1");

        assertThat(dump(pv).getSupplierShipping()).isNull();
    }

    /** El volcado real que usa el bus para propagar al otro entorno. */
    private static BulkProductDtoIn.BulkVariant dump(ProductVariantEntity pv) {
        ProductEntity p = ProductEntity.builder().externalId("1688-1").build();
        p.setVariants(new java.util.ArrayList<>(List.of(pv)));

        return new ProductBulkExportMapper().toBulk(p, null, null, null, null).getVariants().get(0);
    }
}
