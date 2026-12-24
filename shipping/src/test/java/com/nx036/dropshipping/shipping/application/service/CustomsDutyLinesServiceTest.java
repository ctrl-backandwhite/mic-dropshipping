package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.customs.application.service.DeclarationLine;
import com.nx036.dropshipping.customs.application.service.DutyParcel;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService.Line;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Derecho temporal de 3 EUR de la Unión Europea (Reglamento (UE) 2026/382, en vigor del 1-jul-2026 al
 * 1-jul-2028).
 *
 * <p>Lo que se protege aquí es dinero real en las dos direcciones: cobrar de más al cliente por artículos
 * que la aduana cuenta como UNA sola línea, o cobrar de menos y pagar nosotros la diferencia al despachar.
 * La regla que se comprueba es la de la guía de la Comisión: el derecho «will automatically apply per
 * declaration line irrespective of the quantity (number of the articles) in that declaration line», siendo
 * una línea el conjunto de mercancías que comparten clasificación arancelaria.
 */
class CustomsDutyLinesServiceTest {

    private CustomsDutyLinesService service;

    @BeforeEach
    void withoutParcelLimits() {
        service = new CustomsDutyLinesService(null);
        // 0 = sin límite: todo viaja en un bulto. Los límites reales del canal se prueban aparte.
        ReflectionTestUtils.setField(service, "maxParcelWeightGrams", 0);
        ReflectionTestUtils.setField(service, "maxParcelValueCents", 0);
        ReflectionTestUtils.setField(service, "maxParcelUnits", 0);
    }

    /** Línea sin descripción: el caso del catálogo incompleto, donde solo la partida puede agrupar. */
    private static Line linea(String hs, int quantity) {
        return linea(hs, quantity, null);
    }

    /** Línea tal y como se declara de verdad: con la descripción que se le transmite al transportista. */
    private static Line linea(String hs, int quantity, String descripcion) {
        return new Line(UUID.randomUUID(), hs, descripcion, "CN", quantity, 1000, 500, 0, 0, 0, false);
    }

    /**
     * El pedido tipo de la tienda: cinco vaqueros, tres camisetas, unos zapatos, tres bóxer y un abrigo,
     * cada familia con su clasificación. Son CINCO líneas de declaración → 5 × 3 EUR = 15 EUR.
     * Contando artículos serían trece → 39 EUR, es decir 24 EUR de más al cliente en un solo pedido.
     */
    @Test
    void anOrderOfFiveFamiliesPaysFiveLines() {
        List<DutyParcel> parcels = service.parcelsOf(List.of(linea("620342", 5), // vaqueros
                linea("610910", 3), // camisetas
                linea("640399", 1), // zapatos
                linea("610711", 3), // bóxer
                linea("620293", 1))); // abrigo

        assertThat(parcels).hasSize(1);
        assertThat(parcels.get(0).tariffLines()).isEqualTo(5);
    }

    /** La cantidad NO multiplica: cinco unidades de la misma referencia son una línea, no cinco. */
    @Test
    void quantityDoesNotMultiplyTheDuty() {
        assertThat(service.parcelsOf(List.of(linea("620342", 5))).get(0).tariffLines()).isEqualTo(1);
        assertThat(service.parcelsOf(List.of(linea("620342", 1))).get(0).tariffLines()).isEqualTo(1);
    }

    /**
     * Ejemplo literal de la guía de la Comisión: un anorak, un cortavientos y una cazadora de tres
     * referencias DISTINTAS que comparten la subpartida 6104 19 son UNA línea (3 EUR), no tres (9 EUR).
     * Es justo el caso que antes se cobraba de más, porque se contaban productos distintos.
     *
     * <p>La condición que lo hace cierto es que las tres se declaren con la MISMA descripción, que es lo
     * que hace el declarante del ejemplo al meterlas en una sola línea del H7. Por eso van aquí con el
     * mismo texto y no con tres títulos: con tres descripciones serían tres «items» (art. 1(61)) y tres
     * derechos, que es lo que comprueba
     * {@link #twoDifferentDescriptionsWithTheSameSubheadingAreTwoLines()}.
     */
    @Test
    void differentProductsWithTheSameSubheadingAreASingleLine() {
        List<DutyParcel> parcels = service.parcelsOf(List.of(linea("610419", 1, "Women's suit"),
                linea("610419", 1, "Women's suit"), linea("610419", 1, "Women's suit")));

        assertThat(parcels.get(0).tariffLines()).isEqualTo(1);
    }

    /** Se agrupa por los 6 primeros dígitos (subpartida del H7), aunque el código venga con más detalle. */
    @Test
    void itGroupsByTheFirstSixDigits() {
        List<DutyParcel> parcels = service
                .parcelsOf(List.of(linea("6104199010", 1), linea("610419 90 20", 1), linea("6104.19.90.90", 1)));

        assertThat(parcels.get(0).tariffLines()).isEqualTo(1);
    }

    /**
     * Sin clasificación no se puede agrupar: cada producto cuenta como línea propia. Se cobra de más en el
     * peor caso, nunca de menos — una línea sin cubrir la pagaríamos nosotros en el despacho.
     */
    @Test
    void anUnclassifiedProductCountsAsItsOwnLine() {
        List<DutyParcel> parcels = service
                .parcelsOf(List.of(linea(null, 1), linea("", 2), linea("123", 1), linea("620342", 4)));

        assertThat(parcels.get(0).tariffLines()).isEqualTo(4);
    }

    /**
     * La fuga: dos productos con la MISMA subpartida pero DISTINTA descripción son dos líneas de
     * declaración, porque la declaración que se transmite lleva una entrada por cada descripción y el
     * art. 1(61) del Reglamento Delegado (UE) 2015/2446 define «item» como las mercancías que comparten
     * clasificación, descripción Y origen — las tres, no solo la primera.
     *
     * <p>Agrupando solo por partida se cobraba UNA línea (3 EUR) y el transportista despachaba DOS
     * (6 EUR): los 3 EUR de diferencia los ponía el comercio en cada pedido con este patrón.
     */
    @Test
    void twoDifferentDescriptionsWithTheSameSubheadingAreTwoLines() {
        List<DutyParcel> parcels = service
                .parcelsOf(List.of(linea("620342", 1, "Men denim trousers"), linea("620342", 1, "Women denim skirt")));

        assertThat(parcels.get(0).tariffLines()).isEqualTo(2);
    }

    /**
     * La misma descripción escrita con otro espaciado o en otras mayúsculas es la misma mercancía: cobrar
     * dos derechos por una diferencia de tecleo sería cobrarle al cliente 3 EUR que no debe.
     */
    @Test
    void theDescriptionIsNormalizedInSpacesAndCase() {
        List<DutyParcel> parcels = service.parcelsOf(List.of(linea("620342", 1, "Cotton T-Shirt"),
                linea("620342", 1, "  cotton   t-shirt "), linea("620342", 1, "COTTON T-SHIRT")));

        assertThat(parcels.get(0).tariffLines()).isEqualTo(1);
    }

    /**
     * Misma partida y misma descripción, orígenes distintos: son dos «items» según el art. 1(61), que
     * cierra la terna con «<i>and, if provided…, origin</i>».
     */
    @Test
    void twoDifferentOriginsWithTheSameDescriptionAreTwoLines() {
        List<DutyParcel> parcels = service.parcelsOf(
                List.of(new Line(UUID.randomUUID(), "620342", "Denim trousers", "CN", 1, 1000, 500, 0, 0, 0, false),
                        new Line(UUID.randomUUID(), "620342", "Denim trousers", "VN", 1, 1000, 500, 0, 0, 0, false)));

        assertThat(parcels.get(0).tariffLines()).isEqualTo(2);
    }

    /**
     * Sin descripción no se separa: no hay dato que permita afirmar que dos mercancías de la misma partida
     * se declaran por separado, y separarlas por si acaso le cobraría al cliente un derecho de más.
     */
    @Test
    void withoutDescriptionOnlyTheSubheadingGroups() {
        List<DutyParcel> parcels = service
                .parcelsOf(List.of(linea("610419", 1, null), linea("610419", 1, "   "), linea("610419", 1, null)));

        assertThat(parcels.get(0).tariffLines()).isEqualTo(1);
    }

    /** Un carrito vacío no declara nada: no hay envío y no hay derecho que cobrar. */
    @Test
    void withoutLinesThereAreNoParcelsToDeclare() {
        assertThat(service.parcelsOf(List.of())).isEmpty();
        assertThat(service.parcelsOf(null)).isEmpty();
    }

    /**
     * La descripción que agrupa es el título en inglés del producto, que es el {@code EName} que se le
     * transmite al transportista. Sin traducción inglesa no hay descripción declarada y se devuelve nula:
     * inventarse una haría que la vista previa y el despacho contasen líneas distintas.
     */
    @Test
    void theDeclaredDescriptionIsTheEnglishTitle() {
        assertThat(DeclarationLine.descriptionOf(producto("620342", "Men denim trousers")))
                .isEqualTo("Men denim trousers");
        assertThat(DeclarationLine.descriptionOf(producto("620342", null))).isNull();
        assertThat(DeclarationLine.descriptionOf(null)).isNull();
    }

    /**
     * La vista previa del checkout y el pedido arman la línea aduanera en clases distintas, y la única
     * forma de que el cliente vea un importe y se le cobre otro es que una clasifique distinto que la
     * otra. Aquí se reproducen las DOS construcciones sobre el mismo catálogo —la del pedido no pasa
     * medidas, la de la vista previa sí, que es la única diferencia real entre ambas— y se exige que
     * cuenten lo mismo.
     */
    @Test
    void thePreviewAndTheOrderCountTheSameLines() {
        ProductEntity trousers = producto("620342", "Men denim trousers");
        ProductEntity skirt = producto("620342", "Women denim skirt");

        List<DutyParcel> likeThePreview = service
                .parcelsOf(List.of(lineaDe(trousers, 200, 150, 30), lineaDe(skirt, 180, 140, 25)));
        List<DutyParcel> likeTheOrder = service.parcelsOf(List.of(lineaDe(trousers, 0, 0, 0), lineaDe(skirt, 0, 0, 0)));

        assertThat(likeThePreview).isEqualTo(likeTheOrder);
        assertThat(likeThePreview.get(0).tariffLines()).isEqualTo(2);
    }

    /** Producto de catálogo con su partida y, si se le pasa, su título en inglés (el {@code EName}). */
    private static ProductEntity producto(String hs, String titleEn) {
        ProductEntity p = new ProductEntity();
        p.setId(UUID.randomUUID());
        p.setHsCode(hs);
        p.setCountryOfOrigin("CN");
        if (titleEn != null) {
            ProductTranslationEntity en = new ProductTranslationEntity();
            en.setLanguage("en");
            en.setTitle(titleEn);
            p.setTranslations(List.of(en));
        }
        return p;
    }

    /** La línea aduanera tal y como la construyen los dos llamantes reales, a partir del producto. */
    private static Line lineaDe(ProductEntity p, int largoMm, int widthMm, int altoMm) {
        return new Line(p.getId(), p.getHsCode(), DeclarationLine.descriptionOf(p), p.getCountryOfOrigin(), 1, 1000,
                500, largoMm, widthMm, altoMm, false);
    }

    /**
     * Cuando el transportista parte la mercancía en varios bultos, cada uno lleva SU declaración: las
     * líneas se cuentan dentro de cada bulto, no una sola vez para todo el pedido.
     */
    @Test
    void withSeveralParcelsEachDeclaresItsOwnLines() {
        ReflectionTestUtils.setField(service, "maxParcelUnits", 2);

        List<DutyParcel> parcels = service.parcelsOf(List.of(linea("620342", 2), linea("610910", 2)));

        assertThat(parcels).hasSizeGreaterThan(1);
        assertThat(parcels.stream().mapToInt(DutyParcel::tariffLines).sum()).isGreaterThanOrEqualTo(2);
    }

    // ── Valores netos (19-dic-2026) ──────────────────────────────────────────────────────────────────────

    @Test
    void withDiscountParcelsCarryTheNetValueNotTheListPrice() {
        // Qué se rompía: el umbral de 150 EUR por bulto se medía sobre el precio de lista y el descuento por la compra
        // y los cupones no contaban (10 relojes de 15,50 con 5 de bolsa sumaban 155 brutos y 110 netos).
        Line watches = new Line(UUID.randomUUID(), "910211", "Wrist watch", "CN", 10, 1550, 60, 0, 0, 0, false);

        List<DutyParcel> parcels = service.parcelsOf(List.of(watches), null, null, "ES", 5_000);

        assertThat(parcels).hasSize(1);
        assertThat(parcels.get(0).valueCents()).isEqualTo(10 * 1550 - 5_000);
    }

    @Test
    void withoutDiscountTheValueIsStillTheListOne() {
        Line watches = new Line(UUID.randomUUID(), "910211", "Wrist watch", "CN", 10, 1550, 60, 0, 0, 0, false);

        assertThat(service.parcelsOf(List.of(watches)).get(0).valueCents()).isEqualTo(15_500);
        assertThat(service.parcelsOf(List.of(watches), null, null, "ES", 0).get(0).valueCents()).isEqualTo(15_500);
    }

    @Test
    void theDiscountIsSplitAcrossParcelsAndAddsUpToTheNetOrder() {
        // 2 kg por bulto con unidades de 900 g: tres bultos. El descuento se reparte entre las unidades y la suma de los
        // bultos es la mercancía menos el descuento.
        ReflectionTestUtils.setField(service, "maxParcelWeightGrams", 2000);
        Line heavy = new Line(UUID.randomUUID(), "610910", "Shirt", "CN", 5, 1000, 900, 0, 0, 0, false);

        List<DutyParcel> parcels = service.parcelsOf(List.of(heavy), null, null, "ES", 700);

        assertThat(parcels).hasSizeGreaterThan(1);
        assertThat(parcels.stream().mapToInt(DutyParcel::valueCents).sum()).isEqualTo(5 * 1000 - 700);
    }

    @Test
    void aDiscountLargerThanTheOrderLeavesParcelsAtZero() {
        Line l = new Line(UUID.randomUUID(), "610910", "Shirt", "CN", 2, 1000, 500, 0, 0, 0, false);

        assertThat(service.parcelsOf(List.of(l), null, null, "ES", 99_999).get(0).valueCents()).isZero();
    }
}
