package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.api.dto.in.BulkProductDtoIn;
import com.nx036.dropshipping.catalog.domain.enums.CatalogMessage;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Los cinco datos que el transportista exige en CADA línea de la declaración aduanera.
 *
 * <p>Vive aquí, y no dentro del proveedor de envíos, porque hacen falta en DOS momentos muy distintos:
 * al preparar el catálogo —donde el fallo es barato de arreglar— y al transmitir la guía —donde el
 * pedido ya está cobrado—. Teniendo la regla en un solo sitio, el producto que el admin da por listo
 * para vender es exactamente el que el transportista va a aceptar; con dos comprobaciones separadas
 * bastaba con que una se quedara atrás para volver a la situación que esto viene a evitar.
 *
 * <p>Hasta ahora la ausencia de cualquiera de ellos solo dejaba un aviso en el registro y el envío se
 * transmitía igual: el transportista podía rechazar la guía —con el pedido ya cobrado— o la aduana
 * retener el paquete, y nadie se enteraba hasta que el cliente reclamaba.
 */
public final class CustomsDataCheck {

    /**
     * Dato obligatorio de la declaración, con el nombre que le da el transportista entre paréntesis.
     *
     * <p>La etiqueta lleva el nombre técnico a propósito: quien lee el error es el administrador que
     * tiene que corregir el producto, y ese nombre es el que aparece en la documentación de YunExpress
     * y en el fichero de carga.
     */
    public enum CustomsField {

        ENGLISH_NAME(CatalogMessage.FIELD_ENGLISH_NAME),
        CHINESE_NAME(CatalogMessage.FIELD_CHINESE_NAME),
        HS_CODE(CatalogMessage.FIELD_HS_CODE),
        UNIT_WEIGHT(CatalogMessage.FIELD_UNIT_WEIGHT),
        DECLARED_VALUE(CatalogMessage.FIELD_DECLARED_VALUE),
        ORIGIN_COUNTRY(CatalogMessage.FIELD_ORIGIN_COUNTRY);

        private final CatalogMessage label;

        CustomsField(CatalogMessage label) {
            this.label = label;
        }

        /** Cómo se nombra el dato en los mensajes que ve el administrador. */
        public String label() {
            return label.of(LocaleHolder.get());
        }
    }

    private CustomsDataCheck() {
    }

    /**
     * ¿El texto lleva algún ideograma? Es lo que YunExpress comprueba para dar por válido el CName
     * ({@code 必填，且不得为纯数字或纯字母}).
     *
     * <p>No basta con mirar si el campo viene relleno: en el catálogo actual {@code product.title_zh}
     * quedó poblado con el título en español, así que el dato «está» y aun así la guía se rechaza.
     */
    public static boolean hasIdeograms(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
    }

    /**
     * Qué le falta a una línea YA RESUELTA de la declaración (la que se va a transmitir).
     *
     * <p>Es la comprobación de último momento: aquí los nombres y el peso ya se han buscado en el pedido,
     * en el producto y en la variante comprada, así que lo que falte aquí falta de verdad.
     */
    public static List<CustomsField> missingInLine(String englishName, String chineseName, String hsCode,
            double unitWeightKg, double unitValue) {
        List<CustomsField> missingOnes = new ArrayList<>();
        if (isBlankValue(englishName)) {
            missingOnes.add(CustomsField.ENGLISH_NAME);
        }
        if (!hasIdeograms(chineseName)) {
            missingOnes.add(CustomsField.CHINESE_NAME);
        }
        if (isBlankValue(hsCode)) {
            missingOnes.add(CustomsField.HS_CODE);
        }
        if (unitWeightKg <= 0) {
            missingOnes.add(CustomsField.UNIT_WEIGHT);
        }
        if (unitValue <= 0) {
            missingOnes.add(CustomsField.DECLARED_VALUE);
        }
        return missingOnes;
    }

    /**
     * Qué le falta a un producto del catálogo para poder venderse y declararse.
     *
     * <p>Se comprueba sobre el producto y TODAS sus variantes porque el peso y el precio que se declaran
     * son los de la variante comprada: que una sola variante se quede sin peso basta para que el pedido
     * que la incluya salga con la declaración coja. Mirar solo la primera variante daría por bueno un
     * producto que falla en cuanto el cliente elige otra talla.
     */
    public static List<CustomsField> missingOf(ProductEntity product) {
        List<CustomsField> missingOnes = new ArrayList<>();
        if (isBlankValue(englishName(product))) {
            missingOnes.add(CustomsField.ENGLISH_NAME);
        }
        if (!hasIdeograms(chineseName(product))) {
            missingOnes.add(CustomsField.CHINESE_NAME);
        }
        if (isBlankValue(product.getHsCode())) {
            missingOnes.add(CustomsField.HS_CODE);
        }
        if (!hasDeclarableWeight(product)) {
            missingOnes.add(CustomsField.UNIT_WEIGHT);
        }
        if (!hasDeclarablePrice(product)) {
            missingOnes.add(CustomsField.DECLARED_VALUE);
        }
        return missingOnes;
    }

    /**
     * Lo que el DESTINO exige de una ficha que llega por el bus para darla de alta ACTIVE: partida, país
     * de origen y un peso declarable. Es lo que, faltando, convierte un pedido cobrado en una guía
     * rechazada; el resto de datos ({@link #missingOf(ProductEntity)}) se exige al anunciar, en origen.
     *
     * <p>Se mira la ficha y no la entidad porque la decisión hay que tomarla ANTES de escribir nada: una
     * vez reconstruidas las variantes ya no hay vuelta atrás limpia.
     */
    public static List<CustomsField> missingInProductSheet(BulkProductDtoIn sheet) {
        List<CustomsField> missingOnes = new ArrayList<>();
        if (isBlankValue(sheet.getHsCode())) {
            missingOnes.add(CustomsField.HS_CODE);
        }
        if (isBlankValue(sheet.getCountryOfOrigin())) {
            missingOnes.add(CustomsField.ORIGIN_COUNTRY);
        }
        if (!hasDeclarableWeight(sheet)) {
            missingOnes.add(CustomsField.UNIT_WEIGHT);
        }
        return missingOnes;
    }

    /** Mismo criterio de peso que para la entidad: el del producto sirve a todas; si no, cada variante el suyo. */
    private static boolean hasDeclarableWeight(BulkProductDtoIn sheet) {
        if (isPositive(sheet.getPackageWeightGrams()) || isPositive(sheet.getWeightGrams())) {
            return true;
        }
        List<BulkProductDtoIn.BulkVariant> variants = sheet.getVariants();
        if (variants == null || variants.isEmpty()) {
            return false;
        }
        return variants.stream().allMatch(v -> isPositive(v.getPackageWeightGrams()) || isPositive(v.getWeightGrams()));
    }

    /**
     * Frase para el administrador: de qué producto se trata y qué datos le faltan.
     *
     * <p>Se enumeran TODOS de golpe, no el primero: corregirlos de uno en uno obliga a guardar, reintentar
     * y descubrir el siguiente, y con miles de referencias eso es inasumible.
     */
    public static String describe(String whichProduct, List<CustomsField> missingOnes) {
        List<String> labels = new ArrayList<>();
        for (CustomsField field : missingOnes) {
            labels.add(field.label());
        }
        return CatalogMessage.MISSING_DATA.of(LocaleHolder.get(), whichProduct, String.join(", ", labels));
    }

    /** Título en inglés declarado: la traducción {@code en} del catálogo. */
    private static String englishName(ProductEntity product) {
        return translatedTitle(product, "en");
    }

    /**
     * Nombre chino declarable: la traducción {@code zh} del catálogo y, si no la hay, la columna
     * {@code title_zh}. En ambos casos tiene que llevar ideogramas de verdad.
     */
    private static String chineseName(ProductEntity product) {
        String translated = translatedTitle(product, "zh");
        if (hasIdeograms(translated)) {
            return translated;
        }
        return product.getTitleZh();
    }

    private static String translatedTitle(ProductEntity product, String language) {
        if (product.getTranslations() == null) {
            return null;
        }
        for (ProductTranslationEntity translation : product.getTranslations()) {
            if (language.equalsIgnoreCase(translation.getLanguage()) && !isBlankValue(translation.getTitle())) {
                return translation.getTitle();
            }
        }
        return null;
    }

    /**
     * ¿Hay peso que declarar para CUALQUIER variante que el cliente pueda comprar?
     *
     * <p>El peso del producto vale para todas; si no lo tiene, cada variante debe traer el suyo. Un
     * producto sin peso propio y sin variantes no tiene de dónde sacarlo.
     */
    private static boolean hasDeclarableWeight(ProductEntity product) {
        if (isPositive(product.getPackageWeightGrams()) || isPositive(product.getWeightGrams())) {
            return true;
        }
        List<ProductVariantEntity> variants = product.getVariants();
        if (variants == null || variants.isEmpty()) {
            return false;
        }
        return variants.stream().allMatch(v -> isPositive(v.getPackageWeightGrams()) || isPositive(v.getWeightGrams()));
    }

    /** Mismo criterio para el valor declarado: el precio base sirve para todas, si no lo trae cada variante. */
    private static boolean hasDeclarablePrice(ProductEntity product) {
        if (isPositive(product.getBasePrice())) {
            return true;
        }
        List<ProductVariantEntity> variants = product.getVariants();
        if (variants == null || variants.isEmpty()) {
            return false;
        }
        return variants.stream().allMatch(v -> isPositive(v.getPrice()));
    }

    private static boolean isPositive(Integer value) {
        return value != null && value > 0;
    }

    private static boolean isPositive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    private static boolean isBlankValue(String text) {
        return text == null || text.isBlank();
    }
}
