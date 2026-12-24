package com.nx036.dropshipping.common.infrastructure.cache;

/** Nombres de las cachés, para que cada módulo los use sin conocer cómo se configuran. */
public final class CacheNames {

    // Nombres centralizados para que los @Cacheable apunten al mismo bucket
    // que su contrato de evicción.
    public static final String CACHE_PRODUCT_DETAIL = "pdp"; // PDP completo por slug+lang+ccy
    public static final String CACHE_PRODUCT_SUMMARY = "summary"; // ProductSummaryView por id+lang
    public static final String CACHE_PRODUCT_LIST = "product-list"; // página de listado por (filtros+page+size+lang+sort)
    /**
     * Recuento de productos por país donde están (para el desplegable del filtro). Corta: 60 s en Redis (PRE y PRO)
     * y el TTL global de Caffeine (5 min) si la caché es local. Se vacía al editar un producto. La clave lleva el cliente (web/app): las categorías ocultas en la app cambian la cuenta.
     */
    public static final String CACHE_STOCK_COUNTRIES = "stock-countries";
    public static final String CACHE_CATEGORY_TREE = "category-tree";
    /** Claves de atributo con su recuento: recorre toda la tabla de atributos y la puede pedir cualquiera. */
    public static final String CACHE_ATTRIBUTE_KEYS = "attribute-keys";
    public static final String CACHE_CATEGORIES_FLAT = "categories-flat";
    public static final String CACHE_SUPPLIERS_FLAT = "suppliers";
    public static final String CACHE_PRICING_AMOUNT = "pricing"; // PricedAmount por productId+ccy
    public static final String CACHE_CURRENCY_RATES = "currency-rates";
    public static final String CACHE_PRODUCT_SPECS = "product-specs";
    public static final String CACHE_PRODUCT_ATTRS = "product-attrs";
    public static final String CACHE_SEARCH = "search"; // resultados de /api/search por keyword+lang+page+size (TTL corto)
    /**
     * Secciones de la portada. Vivía dentro de {@link #CACHE_PRODUCT_LIST} y se separó el 20-oct-2026:
     * cada caché que va a Redis guarda UN tipo, porque su serializador se ata a ese tipo. Mezclar
     * {@code PageResponse} y {@code HomeSectionsResponse} en el mismo bucket lo hace imposible.
     */
    public static final String CACHE_HOME_SECTIONS = "home-sections";
    // Operador económico de la UE y advertencias por categoría: se leen en CADA ficha y cambian casi nunca.
    // Separadas por el mismo motivo que `home-sections`: una guardaba Optional<ResponsiblePersonView>
    // y la otra List<String>, y un serializador tipado no puede servir a las dos.
    public static final String CACHE_EU_RESPONSIBLE = "eu-responsible";
    public static final String CACHE_EU_WARNINGS = "eu-warnings";
    // Regla aduanera del país (86 filas que cambian casi nunca). Se cachea porque el precio pregunta por
    // el arancel por artículo del destino UNA VEZ POR PRODUCTO: sin esto, pintar un listado de veinticuatro
    // fichas son veinticuatro consultas, que es exactamente cómo una consulta por producto llevó un listado
    // a 78 segundos. Se invalida entera al editar cualquier regla desde el panel.
    public static final String CACHE_CUSTOMS_RULE = "customs-rule";

    private CacheNames() {
    }
}
