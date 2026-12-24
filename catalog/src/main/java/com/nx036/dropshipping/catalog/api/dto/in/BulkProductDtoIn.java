package com.nx036.dropshipping.catalog.api.dto.in;

import com.fasterxml.jackson.annotation.JsonAlias;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * One product row of a bulk JSON import. Friendly, flat shape (the heavy
 * {@code IngestProductRequest} is built server-side). The category is referenced
 * by slug; the supplier is optional (a default is picked when omitted).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class BulkProductDtoIn {

    /**
     * Slug de la categoría interna. DROP-677: ya NO es obligatorio; si se omite, la categoría se
     * resuelve automáticamente desde category1688Id/category1688Name vía la tabla de mapeo.
     */
    private String categorySlug;

    /** DROP-677: id de la categoría de origen en 1688 (para resolución automática vía mapeo). */
    private String category1688Id;

    /** DROP-677: nombre de la categoría de origen en 1688 (resolución por nombre si no hay id mapeado). */
    private String category1688Name;

    // Ya NO es @NotBlank: el contenido puede venir por el mapa `translations` (cualquier idioma). El
    // caso de uso valida que exista al menos un título y devuelve un mensaje claro si falta.
    private String titleEs;

    private String titleEn;

    private String titlePt;

    private String titleZh;

    private String descriptionEs;

    private String descriptionEn;

    private String descriptionPt;

    private String descriptionZh;

    // Los otros cuatro idiomas de la plataforma. Antes solo existían es/en/pt/zh y fr/it/de/nl había
    // que mandarlos por el mapa `translations`, lo que dejaba la ficha asimétrica: cuatro idiomas
    // arriba y cuatro escondidos. Son los OCHO que publica la tienda, así que los ocho tienen clave.
    private String titleFr;

    private String titleIt;

    private String titleDe;

    private String titleNl;

    private String descriptionFr;

    private String descriptionIt;

    private String descriptionDe;

    private String descriptionNl;

    private BigDecimal price;

    /**
     * OBLIGATORIO. Flete de envío en CNY (misma moneda que {@code price}). Se suma al total SIN margen.
     * Regla de carga: {@code envío = max(10, flete_1688)}.
     */
    private BigDecimal shippingCny;

    /**
     * OBLIGATORIO. Importe de IVA en CNY (misma moneda que {@code price}). Valor fijo que se ingresa en la
     * carga (la plataforma NO lo recalcula). Se suma al total SIN margen.
     */
    /**
     * Margen interno en PORCENTAJE sobre el coste.
     *
     * <p>Sustituye al antiguo {@code ivaCny}, que era un importe absoluto. Los JSON viejos siguen
     * valiendo: si llega {@code ivaCny} y no este campo, se convierte a porcentaje con la base.
     */
    private BigDecimal margenInternoPct;

    /** @deprecated importe absoluto; se convierte a {@link #margenInternoPct}. Solo para JSON viejos. */
    @Deprecated(since = "2026-09-25")
    private BigDecimal ivaCny;

    /**
     * Recargo por producto en PORCENTAJE sobre el coste. Lo fija el admin (por producto, categoría o en
     * lote) y se suma al precio de venta SIN margen. Viaja en el export/import del bus para que el
     * recargo sea el mismo en todos los entornos (PRE y PROD).
     *
     * <p>Sustituye al antiguo {@code surchargeCny}, que era un importe absoluto. Los JSON viejos siguen
     * valiendo: si llega {@code surchargeCny} y no este campo, se convierte a porcentaje con la base.
     */
    private BigDecimal surchargePct;

    /** @deprecated importe absoluto; se convierte a {@link #surchargePct}. Solo para JSON viejos. */
    @Deprecated(since = "25-sep-2026")
    private BigDecimal surchargeCny;

    /**
     * Bolsas de subvención por producto en CNY (default 0). La del porte cubre porte y la del arancel
     * cubre arancel, cada una la suya. Viajan en el export/import del bus para que la cobertura sea la
     * misma en todos los entornos: el recargo se olvidó de esto y el destino perdía el valor en silencio.
     */
    private BigDecimal shippingUserCny;

    /**
     * La del arancel va en EUROS fijos desde la v198 (13-dic-2026): cubre el cargo de 5 EUR por partida de
     * la UE. Ausente NO es cero: no se toca la que hubiera. El viejo {@code dutyUserCny} ya no se lee.
     */
    private BigDecimal dutyUserEur;

    /**
     * Servicios de almacén (etiquetado y reempaquetado), en CNY por unidad vendida. OPCIONALES y sin valor
     * por defecto: AUSENTE = nulo = «hereda el global» del entorno (que no viaja por el bus). Un bulk o un
     * mensaje del bus anteriores a la v190 no los traen y siguen valiendo.
     */
    private BigDecimal etiquetadoCny;

    private BigDecimal reempaquetadoCny;

    private Integer moq;

    private Integer monthlySales;

    private BigDecimal rating;

    /** Optional supplier external id (1688); first available supplier used when null. */
    private String supplierExternalId;

    /** Nombre del proveedor/fábrica; si no existe se crea y se vincula (en vez de reutilizar el primero). */
    private String supplierName;

    /** Optional product manufacturer (stored in the product's brand field). */
    private String manufacturer;

    /**
     * URLs de imagen del producto. Se aceptan claves alternativas comunes ({@code images},
     * {@code photos}, {@code pictures}, {@code mainImage}) para que un JSON razonable no se rechace
     * por el nombre del campo. Para una sola imagen como string, usar {@link #imageUrl}.
     */
    @JsonAlias({"images", "photos", "pictures", "mainImage", "imageURLs"})
    private List<String> imageUrls;

    /**
     * Atajo para una sola imagen como string ({@code "imageUrl": "https://..."}). Se pliega sobre
     * {@link #imageUrls} en el caso de uso. Acepta también las claves {@code image} y {@code photo}.
     */
    @JsonAlias({"image", "photo"})
    private String imageUrl;

    /**
     * Imágenes de la DESCRIPCIÓN del producto, aparte de la galería.
     *
     * <p>Son las fotos largas que el proveedor monta debajo de la ficha —medidas, materiales, cómo se
     * lleva—. Van en su propio campo y no mezcladas en {@link #imageUrls} a propósito: la galería del
     * escaparate es el carrusel de la ficha, y meter ahí carteles en chino la llenaría de ruido. El
     * front las pinta en la sección de detalle, en una galería horizontal aparte.
     *
     * <p>En base se guardan como filas de {@code product_image} con {@code role = "DETAIL"}, así que
     * heredan el espejado, la compresión y el reordenar/eliminar del panel sin nada propio.
     */
    @JsonAlias({"detailImages", "descriptionImages"})
    private List<String> detailImageUrls;

    /** ACTIVE (default) or DRAFT. */
    private String status;

    /**
     * Si el producto ya pasó la verificación.
     *
     * <p>Existe por el bus. La ficha viaja de preproducción a producción en este mismo formato, y sin
     * este campo el producto llegaba certificado —el evento se llama {@code producto.certificado}— pero
     * marcado como NO verificado en el destino: el panel de producción decía «sin verificar» de algo
     * que sí lo estaba, que es peor que no enseñar nada.
     *
     * <p>Nulo significa «no lo toques»: una importación por JSON que no lo traiga no puede desmarcar lo
     * que ya estaba verificado en el destino.
     */
    private Boolean verified;

    /**
     * Países donde está físicamente el producto (ISO-3166 alfa-2). Solo para mostrar y filtrar: no cambia
     * envío, aduana ni precio. Nulo = «no lo toques» (una carga que no habla de países no los borra); lista
     * vacía = quitarlos todos. Por el bus viaja siempre, para que PRO muestre lo mismo que PRE.
     */
    private java.util.List<String> stockCountries;

    /** Optional stable id; generated from the title when omitted. */
    private String externalId;

    /**
     * URL de origen del producto (ficha de detalle en 1688). El operador la usa en la gestión de
     * órdenes para ir a comprar el producto al proveedor. Si se omite, se deriva del externalId
     * ({@code https://detail.1688.com/offer/<externalId>.html}).
     */
    private String sourceUrl;

    // ── Logística / aduana internacional (mapean a columnas existentes de product) ──
    /** Peso neto del producto en gramos. */
    private Integer weightGrams;
    /** Peso bruto (con embalaje) en gramos. */
    private Integer packageWeightGrams;
    private Integer lengthMm;
    private Integer widthMm;
    private Integer heightMm;
    /** País de origen (COO), código ISO-2 (ej. CN). */
    private String countryOfOrigin;
    /** Código arancelario HS. Si no viene, se hereda del perfil aduanero de la categoría. */
    private String hsCode;
    /** Material declarado en aduana ({@code InvoicePart}/材质), en inglés. Por defecto, el de la categoría. */
    private String customsMaterial;
    /** Uso declarado en aduana ({@code InvoiceUsage}/用途), en inglés. Por defecto, el de la categoría. */
    private String customsUsage;
    /**
     * Batería del artículo: NONE, BUILT_IN (dentro del aparato) o WITH_EQUIPMENT (incluida y acoplada).
     * Determina el {@code PackageType} del transportista y, con él, el canal y la tarifa. Por defecto,
     * el de la categoría. Las baterías SUELTAS no se pueden cargar (prohibición aérea).
     */
    private String batteryType;
    /** Certificaciones (CE, RoHS, FDA…). */
    private List<String> certifications;
    /** País/almacén de despacho, código ISO-2. */
    private String shipFrom;
    /** Plazo de despacho del proveedor, en días. */
    private Integer leadTimeDays;
    /** URL del vídeo principal. */
    private String videoUrl;

    // ── v44: campos internacionales/1688 adicionales ──
    /** Vídeos adicionales del producto. */
    private List<String> videoUrls;
    /** Regiones de venta sugeridas/autorizadas (ej. ["EU","LATAM"]). */
    private List<String> salesRegions;
    /** Desglose de reseñas por estrellas: {"5":120,"4":30,...}. */
    private Map<String, Integer> ratingBreakdown;
    /** Soporte transfronterizo: {labeling, foreignManual, foreignPackaging, boxMark}. */
    private Map<String, Object> crossBorderSupport;
    /** Unidades despachadas en 30 días (fiabilidad del proveedor). */
    private Integer dropshipShipped30d;
    /** Tasa de recolección en 48 h (0-100). */
    private BigDecimal dropshipPickupRate48h;

    /** Porcentaje de compradores que repiten. Es la señal de calidad más directa del origen. */
    private BigDecimal repurchaseRate;

    /** Resumen de las opiniones tal y como lo publica el proveedor. */
    private String reviewsSummary;

    /** Precios escalonados por cantidad (tiered pricing). */
    private List<BulkTier> tieredPricing;

    /** Ejes de variación (Color, Talla…) con sus valores posibles. */
    private List<BulkAxis> variantAxes;

    /** Combinaciones concretas (SKU) con stock y precio por variante. */
    /**
     * La tarifa del proveedor para el producto entero. Las variantes que no declaren la suya la
     * heredan: es del proveedor, no de la talla.
     */
    private BulkSupplierShipping supplierShipping;

    private List<BulkVariant> variants;

    /** Atributos taxonómicos para facetas: [{key:"material", value:"algodón"}]. */
    private List<BulkAttr> attributes;

    /** Ficha técnica por idioma: [{locale:"es", key:"Material", value:"Algodón", position:0}]. */
    private List<BulkSpec> specifications;

    /**
     * Contenido por idioma en CUALQUIER idioma (ilimitado): {"fr": {"title":"…","description":"…"}, "ja": {…}}.
     * Complementa/override a titleEs/En/Pt/Zh; permite cargar manualmente todos los idiomas que se deseen.
     */
    private Map<String, BulkTranslation> translations;

    /** Reseñas reales del producto (cada una con su idioma). */
    private List<BulkReview> reviews;

    /** Título + descripción de un idioma. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BulkTranslation {
        private String title;
        private String shortDescription;
        private String description;
    }

    /** Una reseña real del producto, con su idioma. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BulkReview {
        private String authorName;
        private String authorCountry;
        private Integer rating;
        private String title;
        private String body;
        /** Idioma de la reseña (es/en/pt/zh…). */
        private String language;
        private Boolean verifiedPurchase;
        private List<String> tags;
    }

    /** Un tramo de precio por cantidad. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BulkTier {
        private Integer minQty;
        private Integer maxQty;
        private BigDecimal unitPrice;
        private String currency;
        /**
         * El recargo propio de ESTE tramo, en PORCENTAJE sobre el coste. Vacio = hereda el del producto.
         *
         * <p>Viaja en el bulk porque el bulk RECREA los tramos: sin este campo, reenviar la ficha
         * borraria en silencio los recargos por tramo que alguien acababa de fijar a mano, y el
         * export-import los perderia al cruzar de un entorno a otro.
         */
        private BigDecimal surchargePct;
    }

    /**
     * Un eje de variación: {"name":"Color","values":["Blanco","Negro"]}. DROP-674: opcionalmente,
     * una imagen real por valor: {"valueImages":{"Blanco":"https://...","Negro":"https://..."}}.
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BulkAxis {
        private String name;
        private List<String> values;
        private Map<String, String> valueImages;
        /** Traducciones por valor: {"白色1": {"es":"Blanco","en":"White"}}. */
        private Map<String, Map<String, String>> valueTranslations;
    }

    /** Una variante/SKU: {"sku":"...","optionValues":{"Color":"Blanco","Talla":"42"},"price":..,"stock":..}. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BulkVariant {
        private String sku;
        private Map<String, String> optionValues;
        private BigDecimal price;
        private Integer stock;
        private String imageUrl;
        /** SKU del proveedor (1688) para esta combinación. */
        private String supplierSkuId;
        // DROP-675: peso/dimensiones reales POR VARIANTE (para envío). Si faltan, se usa el del producto.
        private Integer weightGrams;
        private Integer packageWeightGrams;

        /**
         * Envío nacional chino de esta variante, en CNY. Lo manda el scraper por tramos de peso.
         *
         * <p>Sin este campo el importe llegaba en el JSON y se perdía en silencio: Spring ignora
         * lo que el DTO no declara, así que el ecommerce cobraba el envío del producto para todas
         * las tallas, incluida la que pesa el doble.
         */
        private BigDecimal shippingCny;

        /**
         * Lo que el proveedor cobra DE VERDAD por el porte, medido en su ficha de 1688.
         *
         * <p>{@code shippingCny} de aquí arriba es el importe de UNA unidad. El proveedor no cobra
         * por peso: cobra una primera unidad y un incremento por cada siguiente. Con sólo el
         * importe de una, un pedido de cinco calculaba 5 × 8 = ¥40 donde el proveedor cobra
         * 8 + 4 × 3 = ¥20 — el doble, y siempre en contra.
         *
         * <p>Nulo es lo normal y no es un error: sólo el 67% de las fichas se puede sondar, y los
         * 7.649 productos cargados antes de que la sonda existiera no la traen.
         */
        private BulkSupplierShipping supplierShipping;
        private Integer lengthMm;
        private Integer widthMm;
        private Integer heightMm;

        /**
         * Si la variante se puede comprar. Nulo = «no hablo de ello» (los JSON de carga de siempre no lo
         * traen y siguen dejando todas activas); {@code false} la deja inactiva en destino.
         *
         * <p>Lo manda el export, y por tanto el bus: sin él, una variante que preproducción había
         * desactivado llegaba a producción ACTIVA, porque el importador activa todo lo que recibe
         * (22 productos el 19-nov-2026).
         */
        private Boolean active;
    }

    /**
     * La tarifa del proveedor: una primera unidad y un incremento por cada siguiente.
     *
     * <p>Medido sobre diez puntos de una ficha real el 25-sep-2026: ¥8 la primera y ¥3 cada
     * siguiente, exacto. Es una recta, así que con dos medidas queda determinada.
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BulkSupplierShipping {
        private BigDecimal firstUnitCny;
        private BigDecimal extraUnitCny;
    }

    /** Un atributo taxonómico (faceta). DROP-672: {@code locale} opcional para el valor traducido. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BulkAttr {
        private String key;
        private String value;
        /** es/en/pt/zh para un valor traducido; vacío/omitido = neutral (faceta). */
        private String locale;
    }

    /** Una fila de ficha técnica por idioma. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BulkSpec {
        private String locale;
        private String key;
        private String value;
        private Integer position;
    }
}
