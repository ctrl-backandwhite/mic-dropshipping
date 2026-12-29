package com.nx036.dropshipping.catalog.api.dto;

import com.nx036.dropshipping.catalog.application.service.EuComplianceService.ProductComplianceView;
import com.nx036.dropshipping.catalog.application.service.SupplierImage;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.common.domain.model.SaleTax;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** All Request + Response records for catalog endpoints. */
public final class CatalogDtos {
    private CatalogDtos() {
    }

    /* ============================ REQUESTS ============================ */

    public record IngestProductRequest(@NotBlank String source, @NotBlank String externalId, @NotBlank String titleZh,
            String shortDescriptionZh, String descriptionZh, String brand, Integer moq, BigDecimal basePrice,
            String currency, Integer weightGrams, Integer monthlySales, BigDecimal repurchaseRate, BigDecimal rating,
            Integer reviewCount, String sourceUrl, UUID supplierId, UUID categoryId, List<IngestImage> images,
            List<IngestVariantOption> options, List<IngestVariant> variants, List<IngestPriceTier> priceTiers) {
    }

    public record IngestImage(@NotBlank String sourceUrl, int position, String role) {
    }

    public record IngestVariantOption(@NotBlank String nameZh, int position, List<IngestVariantValue> values) {
    }

    public record IngestVariantValue(@NotBlank String valueZh, int position, String imageSourceUrl) {
    }

    public record IngestVariant(String externalId, String sku, String title, BigDecimal price, Integer stock,
            String imageSourceUrl, Map<String, String> options) {
    }

    public record IngestPriceTier(@Positive int minQty, Integer maxQty, BigDecimal unitPrice, String currency,
            BigDecimal surchargePct) {

        /** Sin recargo propio: el tramo hereda el del producto, que es el caso de siempre. */
        public IngestPriceTier(int minQty, Integer maxQty, BigDecimal unitPrice, String currency) {
            this(minQty, maxQty, unitPrice, currency, null);
        }
    }

    public record IngestSupplierRequest(@NotBlank String source, @NotBlank String externalId, String name,
            String nameZh, String country, String city, BigDecimal rating, Integer yearsActive, boolean verified,
            boolean trustPass, String profileUrl) {
    }

    public record IngestCategoryRequest(@NotBlank String slug, UUID parentId, String source, String externalId,
            String nameZh, int position, String icon, Map<String, String> nameTranslations) {
    }

    public record UpdateProductStatusRequest(@NotNull String status) {
    }

    /* ============================ RESPONSES ============================ */

    /**
     * Un producto al que le faltan datos obligatorios de aduana, con la lista de lo que le falta.
     *
     * <p>{@code missing} viene ya redactado ("partida arancelaria (HSCode)") porque quien lo lee es el
     * administrador que tiene que corregirlo, y son los mismos nombres que usan el aviso del despacho y
     * el fichero de carga.
     */
    public record ProductCustomsGapView(UUID id, String slug, String title, String externalId, String status,
            List<String> missing) {
    }

    /**
     * Resultado de repasar el catálogo buscando productos que no se podrían declarar en aduana.
     *
     * <p>Con miles de referencias, abrirlas una a una no es viable: esta vista las enumera de golpe.
     * {@code truncated} avisa de que se alcanzó el tope pedido y quedan más por revisar, para que nadie
     * lea una lista corta como «ya no queda nada».
     */
    public record CustomsAuditView(long scanned, long incomplete, boolean truncated,
            List<ProductCustomsGapView> products) {
    }

    public record SupplierView(UUID id, String source, String externalId, String name, String nameZh, String country,
            String city, BigDecimal rating, Integer yearsActive, boolean verified, boolean trustPass,
            String profileUrl) {
    }

    public record CategoryView(UUID id, String slug, String nameZh, Map<String, String> names, UUID parentId,
            int position, String icon, boolean active) {
    }

    public record CategoryTreeView(UUID id, String slug, String nameZh, Map<String, String> names, String icon,
            List<CategoryTreeView> children) {
    }

    /** Las medidas del PAQUETE del producto, que son las que cotizan el envío. Solo las pide el panel. */
    public record PackageMeasuresView(Integer lengthMm, Integer widthMm, Integer heightMm) {
    }

    public record ProductImageView(UUID id, int position, String role, String sourceUrl, String cdnUrl) {

        /**
         * La misma foto sin delatar de dónde salió. {@code sourceUrl} lleva la nuestra y no un nulo porque la app
         * móvil lo exige: con un nulo no abre la ficha.
         */
        public ProductImageView withoutSource() {
            return new ProductImageView(id, position, role, cdnUrl, cdnUrl);
        }
    }

    /**
     * Valor de un eje de variante. El campo {@code value} es el override neutral que se mantiene por
     * compatibilidad; {@code valueLocalized} es la etiqueta del idioma activo, que cae al override
     * cuando no hay traducción; y {@code translations} lleva todas las traducciones por idioma, que es
     * lo que necesita el editor del admin.
     */
    public record VariantValueView(UUID id, String valueZh, String value, String valueLocalized, String imageUrl,
            String imageSourceUrl, int position, Map<String, String> translations) {

        /** La misma muestra sin la dirección del proveedor. */
        public VariantValueView withoutSource() {
            return new VariantValueView(id, valueZh, value, valueLocalized, SupplierImage.onlyIfOurs(imageUrl), null,
                    position, translations);
        }
    }

    public record VariantOptionView(UUID id, String nameZh, String name, int position, List<VariantValueView> values) {

        public VariantOptionView withoutSource() {
            return new VariantOptionView(id, nameZh, name, position,
                    values == null ? null : values.stream().map(VariantValueView::withoutSource).toList());
        }
    }

    /**
     * El IVA de un precio: {@code INCLUDED} (va dentro), {@code ON_DELIVERY} (se paga al recibir) o {@code NONE}.
     *
     * @param rateBps         solo cuando se paga al recibir: con el IVA dentro el escaparate no enseña el porcentaje
     * @param amountFormatted al recibir, la estimación (cotización y pedido). Dentro, cuánto del precio es IVA: SOLO ADMIN
     */
    public record SaleTaxView(String mode, int rateBps, String amountFormatted) {

        public static SaleTaxView of(SaleTax tax, String amountFormatted) {
            return new SaleTaxView(tax.mode().name(), tax.onDelivery() ? tax.rateBps() : 0, amountFormatted);
        }

        public SaleTaxView withoutAmount() {
            return new SaleTaxView(mode, rateBps, null);
        }
    }

    /**
     * El desglose del precio de UNA variante: las cuatro líneas que suman el suelo, las dos bolsas de
     * subvención y lo que se gana.
     *
     * <p><b>Por qué existe.</b> El desglose viajaba solo a nivel de producto, y lo calculaba
     * {@code PricingService.priceFor(product, null)}, que cae en la variante representativa — la MÁS
     * BARATA—. El precio de arriba, en cambio, es el de la variante ELEGIDA. En cuanto una ficha tiene
     * variantes a precios distintos, las dos cifras son de productos distintos y el desglose no suma
     * el total: medido en la ficha 888558090941 el 29-sep-2026, con la variante barata a 5 CNY y la
     * elegida a 16, la caja enseñaba 0,65 + 0,78 + 0,65 = 2,08 € y un total de 4,96 €. Casi tres euros
     * de diferencia, y seis líneas que el administrador deja de creerse.
     *
     * <p>No cuesta cálculo: {@code toVariantView} ya pide el {@link PricedAmount} de
     * cada variante para poder enseñar su precio, y lo que hacía era tirar el resto.
     *
     * <p>Es SOLO ADMIN, igual que el del producto: nulo para quien compra.
     */
    public record BreakdownView(String baseFormatted, String margenInternoFormatted, BigDecimal margenInternoPct,
            String shippingFormatted, String surchargeFormatted, BigDecimal surchargePct, String shippingUserFormatted,
            String dutyUserFormatted, String precioBaseFormatted, String margenGananciaFormatted,
            String gananciaFormatted,
            // Servicios de almacén (27-nov-2026). El valor PROPIO del producto (nulo = hereda el global) y el
            // importe que se aplica, ya en la moneda de la petición. SOLO ADMIN, como el resto del desglose.
            BigDecimal etiquetadoCny, BigDecimal reempaquetadoCny, String etiquetadoFormatted,
            String reempaquetadoFormatted, /** La parte del precio que es IVA. Va fuera de la ganancia. */
            String saleTaxFormatted) {
    }

    public record VariantView(UUID id, String sku, String title, BigDecimal price, String priceFormatted, int stock,
            String imageUrl, Map<String, String> options, boolean active,
            // Báscula de peso por variante (peso en gramos, dimensiones en mm). El volumen se calcula en el front.
            Integer weightGrams, Integer lengthMm, Integer widthMm, Integer heightMm,
            // Rebaja de ESTA variante. Tiene que ser suya y no la del producto: cada variante parte de
            // un precio distinto, así que el «antes» del producto junto al «ahora» de la variante da
            // un tachado incoherente — y puede salir MENOR que el precio rebajado.
            String originalFormatted, Integer discountPercent,
            // Envío nacional chino de ESTA variante, en CNY. El scraper lo calcula por tramos de peso
            // (6 / 10 / 16) porque una misma ficha tiene tallas que pesan el doble que otras, y con un
            // único importe por producto a la pesada se le cobraba el flete de la ligera.
            // Null = no declara envío propio y manda el del producto; cero = envío gratis.
            BigDecimal shippingCny,
            // El desglose de ESTA variante, por la misma razón que la rebaja de aquí arriba: con varias
            // variantes a precios distintos, el del producto es el de otra. Solo admin. Ver DesgloseView.
            BreakdownView desglose) {

        /** Sin promoción: atajo para los usos que no la calculan. */
        public VariantView(UUID id, String sku, String title, BigDecimal price, String priceFormatted, int stock,
                String imageUrl, Map<String, String> options, boolean active, Integer weightGrams, Integer lengthMm,
                Integer widthMm, Integer heightMm) {
            this(id, sku, title, price, priceFormatted, stock, imageUrl, options, active, weightGrams, lengthMm,
                    widthMm, heightMm, null, null, null, null);
        }

        /** La misma variante con el desglose fuera: es importe interno, como el recargo del tramo. */
        public VariantView withoutBreakdown() {
            return new VariantView(id, sku, title, price, priceFormatted, stock, imageUrl, options, active, weightGrams,
                    lengthMm, widthMm, heightMm, originalFormatted, discountPercent, shippingCny);
        }

        /** La misma variante sin una foto que siga en casa del proveedor. */
        public VariantView withoutSource() {
            return new VariantView(id, sku, title, price, priceFormatted, stock, SupplierImage.onlyIfOurs(imageUrl),
                    options, active, weightGrams, lengthMm, widthMm, heightMm, originalFormatted, discountPercent,
                    shippingCny, desglose);
        }

        /** Sin desglose: atajo para el escaparate y para quien no administra. */
        public VariantView(UUID id, String sku, String title, BigDecimal price, String priceFormatted, int stock,
                String imageUrl, Map<String, String> options, boolean active, Integer weightGrams, Integer lengthMm,
                Integer widthMm, Integer heightMm, String originalFormatted, Integer discountPercent,
                BigDecimal shippingCny) {
            this(id, sku, title, price, priceFormatted, stock, imageUrl, options, active, weightGrams, lengthMm,
                    widthMm, heightMm, originalFormatted, discountPercent, shippingCny, null);
        }
    }

    /**
     * Un escalon de la tabla de cantidades, ya tarificado.
     *
     * <p>{@code surchargePct} es el recargo de ESTE tramo, en PORCENTAJE sobre el coste del proveedor
     * y tal como lo teclea quien administra (25-sep-2026). Nulo significa dos cosas distintas segun
     * quien mire:
     * para quien administra, que el tramo no tiene recargo propio y hereda el del producto; para
     * cualquier otro, que no se publica -es un importe interno, como el resto del desglose-.
     */
    public record PriceTierView(int minQty, Integer maxQty, BigDecimal unitPrice, String currency,
            String unitPriceFormatted, BigDecimal surchargePct) {

        /** Sin el recargo: lo que ve quien no administra. */
        public PriceTierView withoutSurcharge() {
            return new PriceTierView(minQty, maxQty, unitPrice, currency, unitPriceFormatted, null);
        }
    }

    /**
     * Un producto que no se pudo anunciar al bus del catálogo.
     *
     * <p>Existe para que el fallo SE VEA. El admin marca un producto como certificado, la petición
     * responde al instante y el envío se hace después: si ese envío no llega, sin esta lista nadie se
     * enteraría hasta echar en falta el producto en producción, semanas más tarde.
     *
     * <p>{@code estado} distingue lo que este entorno no pudo anunciar ({@code FALLIDO}, incluida la
     * puerta de aduana incompleta) de lo que el destino rechazó ({@code RECHAZADO_EN_DESTINO}).
     */
    public record FailedBusAnnouncementView(UUID id, String externalId, String slug, String title, int intentos,
            String error, Instant actualizadoEn, String estado) {
    }

    /**
     * Resultado de re-anunciar productos al bus.
     *
     * @param marcados     cuántos quedaron en cola; el barrido los publica de 50 en 50
     * @param noMarcados   identificadores pedidos que no existen o no están verificados (no se anuncian)
     * @param quedanMas    hay más «cambiados desde el anuncio» de los que cupieron en el tope: repetir la llamada
     */
    public record ReannouncementView(int marcados, List<String> noMarcados, boolean quedanMas) {
    }

    public record ProductSummaryView(UUID id, String slug, String title, String mainImage, BigDecimal basePrice, // legacy display in CNY (kept for back-compat)
            String currency, // legacy CNY label
            // rating SIN reviewCount no se puede pintar: el catálogo trae un 5,0 de origen para lo que
            // nadie ha valorado, y sin el recuento la tarjeta enseña cinco estrellas llenas de una nota
            // que nadie ha puesto. La ficha ya lo recibía; el listado no, así que las dos pantallas
            // contaban cosas distintas del mismo producto.
            BigDecimal rating, int reviewCount, int monthlySales, BigDecimal trendScore, String status,
            // canonical + display
            BigDecimal priceUsd, // retail in USD canon
            BigDecimal displayPrice, // converted to user's currency (X-Currency)
            String displayCurrency, String displaySymbol, String displayFormatted, // string ya formateado por el backend ("28,26 €") — el front solo lo pinta
            // stock: inventoryCount es el rollup del proveedor; availableUnits es
            // la suma del stock por variantes activas (más fiel para fulfillment).
            Integer inventoryCount, Integer availableUnits,
            // verificación manual del admin (false = pendiente/con error, true = revisado OK)
            boolean verified,
            // Rebaja. Nulos cuando el producto no está en promoción: es lo que decide si el escaparate
            // pinta el precio anterior tachado o solo uno. Ya vienen formateados por el backend.
            String originalFormatted, Integer discountPercent, String promotionName,
            // Arancel: cuánto sube el derecho de aduana del carrito al añadir ESTE producto, y a qué grupo
            // de declaración pertenece. Nulos = no hay nada que prometer (carrito vacío) o el país ya no
            // cobra derecho por artículo, y entonces el distintivo no se pinta. El importe viene formateado
            // por el backend: el front no calcula importes.
            // dutyCovered = la tienda paga el derecho de aduana de este producto. NO depende del carrito,
            // así que se sabe también con el carrito vacío, y solo puede ser cierto donde hay derecho por
            // artículo que cubrir: hoy los 27 de la UE.
            Integer extraDutyCents, String extraDutyFormatted, UUID dutyGroupId, boolean dutyCovered,
            // shippingCovered = la tienda pone algo del porte de este producto de su bolsa de envío.
            // A diferencia del arancel, NO depende del país: la bolsa se descuenta del porte del pedido
            // vaya a donde vaya, así que se resuelve DENTRO del listado —es una propiedad del producto,
            // como `verified`— y no fuera con el carrito.
            boolean shippingCovered,
            // Países donde está físicamente el producto (ISO-3166 alfa-2, ordenados). SOLO informativo: no
            // cambia envío, aduana ni precio. Nunca nulo: sin país, lista vacía.
            List<String> stockCountries) {

        /** Forma anterior a los países: lista vacía. Mantiene intactos los llamadores que no los conocen. */
        public ProductSummaryView(UUID id, String slug, String title, String mainImage, BigDecimal basePrice,
                String currency, BigDecimal rating, int reviewCount, int monthlySales, BigDecimal trendScore,
                String status, BigDecimal priceUsd, BigDecimal displayPrice, String displayCurrency,
                String displaySymbol, String displayFormatted, Integer inventoryCount, Integer availableUnits,
                boolean verified, String originalFormatted, Integer discountPercent, String promotionName,
                Integer extraDutyCents, String extraDutyFormatted, UUID dutyGroupId, boolean dutyCovered,
                boolean shippingCovered) {
            this(id, slug, title, mainImage, basePrice, currency, rating, reviewCount, monthlySales, trendScore, status,
                    priceUsd, displayPrice, displayCurrency, displaySymbol, displayFormatted, inventoryCount,
                    availableUnits, verified, originalFormatted, discountPercent, promotionName, extraDutyCents,
                    extraDutyFormatted, dutyGroupId, dutyCovered, shippingCovered, List.of());
        }

        /** Sin nada del proveedor: la foto que aún no está en nuestro almacén no se publica. */
        public ProductSummaryView withoutSource() {
            return new ProductSummaryView(id, slug, title, SupplierImage.onlyIfOurs(mainImage), null, null, rating,
                    reviewCount, monthlySales, trendScore, status, null, displayPrice, displayCurrency, displaySymbol,
                    displayFormatted, inventoryCount, availableUnits, verified, originalFormatted, discountPercent,
                    promotionName, extraDutyCents, extraDutyFormatted, dutyGroupId, dutyCovered, shippingCovered,
                    stockCountries);
        }

        /** Se garantiza «nunca nulo»: quien consume el JSON no tiene que distinguir ausente de vacío. */
        public ProductSummaryView {
            stockCountries = stockCountries == null ? List.of() : List.copyOf(stockCountries);
        }

        /** Sin arancel resuelto: el listado lo decora después, fuera de la caché, porque depende del carrito. */
        public ProductSummaryView(UUID id, String slug, String title, String mainImage, BigDecimal basePrice,
                String currency, BigDecimal rating, int reviewCount, int monthlySales, BigDecimal trendScore,
                String status, BigDecimal priceUsd, BigDecimal displayPrice, String displayCurrency,
                String displaySymbol, String displayFormatted, Integer inventoryCount, Integer availableUnits,
                boolean verified, String originalFormatted, Integer discountPercent, String promotionName) {
            this(id, slug, title, mainImage, basePrice, currency, rating, reviewCount, monthlySales, trendScore, status,
                    priceUsd, displayPrice, displayCurrency, displaySymbol, displayFormatted, inventoryCount,
                    availableUnits, verified, originalFormatted, discountPercent, promotionName, null, null, null,
                    false, false, List.of());
        }

        /** Sin promoción: atajo para los usos que no la calculan. */
        public ProductSummaryView(UUID id, String slug, String title, String mainImage, BigDecimal basePrice,
                String currency, BigDecimal rating, int reviewCount, int monthlySales, BigDecimal trendScore,
                String status, BigDecimal priceUsd, BigDecimal displayPrice, String displayCurrency,
                String displaySymbol, String displayFormatted, Integer inventoryCount, Integer availableUnits,
                boolean verified) {
            this(id, slug, title, mainImage, basePrice, currency, rating, reviewCount, monthlySales, trendScore, status,
                    priceUsd, displayPrice, displayCurrency, displaySymbol, displayFormatted, inventoryCount,
                    availableUnits, verified, null, null, null, null, null, null, false, false, List.of());
        }

        /**
         * La misma ficha con el arancel resuelto.
         *
         * <p>Se decora <b>después</b> del listado y no dentro, a propósito: el listado está cacheado y su
         * clave incluye los argumentos del método. Meter el carrito ahí crearía una entrada de caché por
         * cada combinación de carrito —que no tiene fin— y echaría del hueco a las páginas que de verdad
         * se repiten.
         */
        public ProductSummaryView withDuty(Integer extraDutyCents, String extraDutyFormatted, UUID dutyGroupId,
                boolean dutyCovered) {
            return new ProductSummaryView(id, slug, title, mainImage, basePrice, currency, rating, reviewCount,
                    monthlySales, trendScore, status, priceUsd, displayPrice, displayCurrency, displaySymbol,
                    displayFormatted, inventoryCount, availableUnits, verified, originalFormatted, discountPercent,
                    promotionName, extraDutyCents, extraDutyFormatted, dutyGroupId, dutyCovered, shippingCovered,
                    stockCountries);
        }

        /**
         * La misma ficha declarando que la tienda pone parte del porte.
         *
         * <p>Va aparte de {@link #withDuty} porque no comparte nada con él: el arancel depende del carrito
         * y del país y se resuelve fuera de la caché; esto es una propiedad fija del producto. Mezclarlos
         * en un decorador único obligaría a conocer el carrito para contestar algo que no lo necesita.
         */
        public ProductSummaryView withShippingCovered(boolean covered) {
            return new ProductSummaryView(id, slug, title, mainImage, basePrice, currency, rating, reviewCount,
                    monthlySales, trendScore, status, priceUsd, displayPrice, displayCurrency, displaySymbol,
                    displayFormatted, inventoryCount, availableUnits, verified, originalFormatted, discountPercent,
                    promotionName, extraDutyCents, extraDutyFormatted, dutyGroupId, dutyCovered, covered,
                    stockCountries);
        }

        /** La misma ficha con los países donde está el producto. */
        public ProductSummaryView withStockCountries(List<String> countries) {
            return new ProductSummaryView(id, slug, title, mainImage, basePrice, currency, rating, reviewCount,
                    monthlySales, trendScore, status, priceUsd, displayPrice, displayCurrency, displaySymbol,
                    displayFormatted, inventoryCount, availableUnits, verified, originalFormatted, discountPercent,
                    promotionName, extraDutyCents, extraDutyFormatted, dutyGroupId, dutyCovered, shippingCovered,
                    countries);
        }
    }

    public record ProductDetailView(UUID id, String slug, String source, String externalId, SupplierView supplier,
            UUID categoryId, String title, String shortDescription, String description, String titleZh,
            String shortDescriptionZh, String descriptionZh, String brand, int moq, BigDecimal basePrice,
            String currency, BigDecimal rating, int reviewCount, int monthlySales, BigDecimal repurchaseRate,
            BigDecimal trendScore, String status, String sourceUrl, Instant ingestedAt, Instant lastSyncedAt,
            List<ProductImageView> images, List<VariantOptionView> variantOptions, List<VariantView> variants,
            List<PriceTierView> priceTiers,
            // pricing
            BigDecimal costUsd, BigDecimal retailUsd, BigDecimal displayPrice, String displayCurrency,
            String displaySymbol, String displayFormatted, BigDecimal appliedMarginPercent,
            // Desglose del total (base×margen + IVA + envío + recargo). SOLO ADMIN (null para usuario
            // final); el displayFormatted ya es el TOTAL que ve todo el mundo.
            String baseFormatted, String margenInternoFormatted, String shippingFormatted,
            // IVA chino en CNY, el valor CRUDO que teclea el admin (23-sep-2026). Venia solo formateado,
            // y sin el crudo no se podia ofrecer para editar: el 13 % es lo habitual, no una ley, y
            // corregirlo obligaba a reenviar la ficha entera por el importador. SOLO ADMIN.
            /** Margen interno en % sobre el coste. Solo viaja para quien administra. */
            BigDecimal margenInternoPct,
            // Recargo por producto, en PORCENTAJE sobre el coste (25-sep-2026). surchargePct = el valor
            // crudo que edita el admin; surchargeFormatted = el importe que sale de ese porcentaje, ya
            // convertido a la moneda de la petición. Mismo par que el margen interno. SOLO ADMIN.
            BigDecimal surchargePct, String surchargeFormatted,
            /**
             * Lo que queda para la casa en esta venta, ya con la rebaja aplicada y sin las bolsas de
             * subvención, que no son nuestras. SOLO ADMIN. Ver {@code PricedAmount.gananciaFormatted}.
             */
            String gananciaFormatted,
            /**
             * El MARGEN DE GANANCIA como línea propia, y el PRECIO BASE que suman las cuatro de
             * encima. SOLO ADMIN.
             *
             * <p>El precio base es el SUELO de cualquier rebaja, así que verlo al lado del margen dice
             * de un vistazo cuánto recorrido tiene una campaña en esta ficha. Lo compone el backend en
             * vez de dejar que el front sume cuatro cifras: sumar en el cliente es como se acaba
             * enseñando un total que no es el que se cobra.
             */
            String margenGananciaFormatted, String precioBaseFormatted,
            // Bolsas de subvención por producto (1-sep-2026), tal como las teclea el admin: la del porte en
            // CNY y la del arancel en EUROS fijos (v198, 13-dic-2026), porque cubre un cargo fijo en euros.
            // Cada una subvenciona una sola cosa: shippingUserCny el porte del pedido, dutyUserEur el
            // arancel. SOLO ADMIN: el cliente ve su efecto en el desglose del checkout, no el importe.
            // Valor CRUDO (lo que teclea el admin al editar) y el mismo importe ya convertido a la
            // moneda de la petición, que es como se enseña. Mismo par que el recargo.
            BigDecimal shippingUserCny, BigDecimal dutyUserEur, String shippingUserFormatted, String dutyUserFormatted,
            // DROP-679: SEO por idioma (generado al publicar a partir del contenido real)
            String metaTitle, String metaDescription,
            // verificación manual del admin (false = pendiente/con error, true = revisado OK)
            boolean verified,
            // Vídeo de explicación del producto (columna product.video_url). El front lo muestra en la galería.
            String videoUrl, boolean hasVideo,
            // Rebaja vigente sobre este producto. Nulos si no la hay.
            String originalFormatted, Integer discountPercent, String promotionName,
            // Cumplimiento del Reglamento (UE) 2023/988: fabricante (art. 19.a), advertencias de seguridad
            // (art. 19.d) y operador económico establecido en la Unión (art. 16.3). Va agrupado en un solo
            // campo para no sumar seis más a un record que ya arrastra cuarenta.
            ProductComplianceView compliance,
            // Arancel: lo mismo que en la tarjeta del catálogo. Cuánto sube el derecho de aduana del
            // carrito por llevarse ESTE producto y a qué grupo de declaración pertenece. La ficha promete
            // lo mismo que el listado porque lo calcula el mismo servicio.
            // dutyCovered = la tienda paga el derecho de aduana de este producto; lo mismo que anuncia la
            // tarjeta, calculado igual. Solo puede ser cierto donde hay derecho por artículo: hoy la UE.
            Integer extraDutyCents, String extraDutyFormatted, UUID dutyGroupId, boolean dutyCovered,
            // shippingCovered = la tienda pone algo del porte de este producto de su bolsa de envío. Es el
            // mismo dato que ya anunciaba la TARJETA del catálogo y que la ficha no llevaba, así que el
            // producto prometía en el listado algo que al abrirlo desaparecía. Es PÚBLICO —un booleano, no
            // el importe— y por eso sobrevive a sinDatosInternos(): lo que no se publica es cuánto pone la
            // tienda, no que lo ponga.
            boolean shippingCovered,
            // Servicios de almacén (27-nov-2026): etiquetado y reempaquetado. `...Cny` es el valor PROPIO del
            // producto (nulo = hereda el global; la web pinta «(global)») y `...Formatted` el importe que se
            // aplica, propio o global, en la moneda de la petición. SOLO ADMIN: sinDatosInternos() y
            // sinImportesInternos() los anulan.
            BigDecimal etiquetadoCny, BigDecimal reempaquetadoCny, String etiquetadoFormatted,
            String reempaquetadoFormatted,
            // Países donde está físicamente el producto (ISO-3166 alfa-2, ordenados). SOLO informativo: no
            // cambia envío, aduana ni precio. Es PÚBLICO y sobrevive a sinDatosInternos(). Nunca nulo.
            List<String> stockCountries,
            /** Qué pasa con el IVA del precio de esta ficha en el país de quien mira. Es público. */
            SaleTaxView saleTax) {

        /** Forma anterior a los países: lista vacía. Mantiene intactos los llamadores que no los conocen. */
        public ProductDetailView(UUID id, String slug, String source, String externalId, SupplierView supplier,
                UUID categoryId, String title, String shortDescription, String description, String titleZh,
                String shortDescriptionZh, String descriptionZh, String brand, int moq, BigDecimal basePrice,
                String currency, BigDecimal rating, int reviewCount, int monthlySales, BigDecimal repurchaseRate,
                BigDecimal trendScore, String status, String sourceUrl, Instant ingestedAt, Instant lastSyncedAt,
                List<ProductImageView> images, List<VariantOptionView> variantOptions, List<VariantView> variants,
                List<PriceTierView> priceTiers, BigDecimal costUsd, BigDecimal retailUsd, BigDecimal displayPrice,
                String displayCurrency, String displaySymbol, String displayFormatted, BigDecimal appliedMarginPercent,
                String baseFormatted, String internalMarginFormatted, String shippingFormatted,
                BigDecimal internalMarginPct, BigDecimal surchargePct, String surchargeFormatted,
                String profitFormatted, String profitMarginFormatted, String basePriceFormatted,
                BigDecimal shippingUserCny, BigDecimal dutyUserEur, String shippingUserFormatted,
                String dutyUserFormatted, String metaTitle, String metaDescription, boolean verified, String videoUrl,
                boolean hasVideo, String originalFormatted, Integer discountPercent, String promotionName,
                ProductComplianceView compliance, Integer extraDutyCents, String extraDutyFormatted, UUID dutyGroupId,
                boolean dutyCovered, boolean shippingCovered, BigDecimal labelingCny, BigDecimal repackagingCny,
                String labelingFormatted, String repackagingFormatted) {
            this(id, slug, source, externalId, supplier, categoryId, title, shortDescription, description, titleZh,
                    shortDescriptionZh, descriptionZh, brand, moq, basePrice, currency, rating, reviewCount,
                    monthlySales, repurchaseRate, trendScore, status, sourceUrl, ingestedAt, lastSyncedAt, images,
                    variantOptions, variants, priceTiers, costUsd, retailUsd, displayPrice, displayCurrency,
                    displaySymbol, displayFormatted, appliedMarginPercent, baseFormatted, internalMarginFormatted,
                    shippingFormatted, internalMarginPct, surchargePct, surchargeFormatted, profitFormatted,
                    profitMarginFormatted, basePriceFormatted, shippingUserCny, dutyUserEur, shippingUserFormatted,
                    dutyUserFormatted, metaTitle, metaDescription, verified, videoUrl, hasVideo, originalFormatted,
                    discountPercent, promotionName, compliance, extraDutyCents, extraDutyFormatted, dutyGroupId,
                    dutyCovered, shippingCovered, labelingCny, repackagingCny, labelingFormatted, repackagingFormatted,
                    List.of(), null);
        }

        /** Se garantiza «nunca nulo»: quien consume el JSON no tiene que distinguir ausente de vacío. */
        public ProductDetailView {
            stockCountries = stockCountries == null ? List.of() : List.copyOf(stockCountries);
        }

        /** La misma ficha con el arancel resuelto; se decora fuera del detalle, que va cacheado. */
        public ProductDetailView withDuty(Integer extraDutyCents, String extraDutyFormatted, UUID dutyGroupId,
                boolean dutyCovered) {
            return new ProductDetailView(id, slug, source, externalId, supplier, categoryId, title, shortDescription,
                    description, titleZh, shortDescriptionZh, descriptionZh, brand, moq, basePrice, currency, rating,
                    reviewCount, monthlySales, repurchaseRate, trendScore, status, sourceUrl, ingestedAt, lastSyncedAt,
                    images, variantOptions, variants, priceTiers, costUsd, retailUsd, displayPrice, displayCurrency,
                    displaySymbol, displayFormatted, appliedMarginPercent, baseFormatted, margenInternoFormatted,
                    shippingFormatted, margenInternoPct, surchargePct, surchargeFormatted, gananciaFormatted,
                    margenGananciaFormatted, precioBaseFormatted, shippingUserCny, dutyUserEur, shippingUserFormatted,
                    dutyUserFormatted, metaTitle, metaDescription, verified, videoUrl, hasVideo, originalFormatted,
                    discountPercent, promotionName, compliance, extraDutyCents, extraDutyFormatted, dutyGroupId,
                    dutyCovered, shippingCovered, etiquetadoCny, reempaquetadoCny, etiquetadoFormatted,
                    reempaquetadoFormatted, stockCountries, saleTax);
        }

        /**
         * La misma ficha SIN nada que solo le incumba a quien administra.
         *
         * <p>FUGA QUE CIERRA ESTO, medida contra producción el 8-sep-2026: la ficha pública entregaba a
         * cualquiera —sin sesión siquiera— el enlace exacto a la oferta de origen en 1688, su
         * identificador y el proveedor entero. Seis de seis fichas comprobadas. La interfaz sí ocultaba
         * el panel de administración, pero el JSON viajaba igual: bastaba abrir las herramientas del
         * navegador, o pedir la API a pelo, para saber de qué oferta sale cada producto y comprarla al
         * coste. En una tienda de dropshipping eso no es un dato de más, es el activo.
         *
         * <p>Se limpian TRES familias:
         * <ul>
         *   <li>el ORIGEN —proveedor, enlace, identificador externo, tasa de recompra—, que es lo que se
         *       filtraba;
         *   <li>los importes internos —coste, margen aplicado, recargo y las dos bolsas de subvención—,
         *       que este mismo record ya declara «SOLO ADMIN» y que hoy llegan vacíos por cómo se
         *       construyen: aquí se hace explícito, para que dejen de depender de eso;
         *   <li>las marcas de tiempo de ingesta, que delatan cuándo se cargó y cuándo se sincronizó.
         * </ul>
         *
         * <p>Y lo que sirve para buscar la oferta: los textos originales en chino, que pegados en 1688 la encuentran,
         * y la «marca», que es el nombre de la fábrica (10-dic-2026).
         *
         * <p>Las IMÁGENES también (10-dic-2026): su dirección de origen apunta a la oferta del proveedor. Se
         * daba por necesaria para servirlas y no lo es —el proveedor responde 403—, así que la que aún no está
         * copiada no se publica.
         *
         * <p>Va como copia del record y no como filtro de serialización a propósito: el día que alguien
         * añada un campo, el compilador le obliga a pasar por aquí y a decidir si es público. Un filtro
         * por anotaciones se olvida en silencio, que es exactamente como se llegó a esto.
         */
        public ProductDetailView withoutInternalData() {
            return new ProductDetailView(id, slug, null, null, null, categoryId, title, shortDescription, description,
                    null, null, null, null, moq, null, null, rating, reviewCount, monthlySales, null, trendScore,
                    status, null, null, null, imagesWithoutSource(), axesWithoutSource(), variantsWithoutSource(),
                    tiersWithoutSurcharge(), null, null, displayPrice, displayCurrency, displaySymbol, displayFormatted,
                    // margen aplicado, base, margen interno y envio formateados, los crudos, el recargo
                    // y la GANANCIA: nada de esto sale del panel.
                    null, null, null, null, null, null, null, null, null, null, null, null, null, null, metaTitle,
                    metaDescription, verified, videoUrl, hasVideo, originalFormatted, discountPercent, promotionName,
                    complianceWithManufacturer(), extraDutyCents, extraDutyFormatted, dutyGroupId, dutyCovered,
                    shippingCovered, null, null, null, null, stockCountries,
                    saleTax == null ? null : saleTax.withoutAmount());
        }

        /**
         * La misma ficha SIN los importes internos, pero CON el origen.
         *
         * <p>Es el recorte de quien REVISA las fotos. Necesita el enlace a la oferta de origen para
         * cotejar la galería contra lo que vende el proveedor —sin él la revisión es a ciegas—, y no
         * necesita saber a cuánto sale el artículo ni cuánto se gana con él.
         *
         * <p>Se limpia UNA de las tres familias que limpia {@link #withoutInternalData()}: coste, precio de
         * venta interno, margen aplicado, el desglose en yuanes y las dos bolsas de subvención. El origen
         * y las marcas de ingesta se quedan.
         *
         * <p>Va como copia del record, igual que su hermana y por el mismo motivo: el día que alguien
         * añada un campo, el compilador le obliga a pasar por aquí y a decidir de quién es.
         */
        public ProductDetailView withoutInternalAmounts() {
            return new ProductDetailView(id, slug, source, externalId, supplier, categoryId, title, shortDescription,
                    description, titleZh, shortDescriptionZh, descriptionZh, brand, moq, null, null, rating,
                    reviewCount, monthlySales, repurchaseRate, trendScore, status, sourceUrl, ingestedAt, lastSyncedAt,
                    images, variantOptions, variantsWithoutBreakdown(), tiersWithoutSurcharge(), null, null,
                    displayPrice, displayCurrency, displaySymbol, displayFormatted,
                    // margen aplicado, base, margen interno y envio formateados, los crudos, el recargo
                    // y la GANANCIA: nada de esto sale del panel.
                    null, null, null, null, null, null, null, null, null, null, null, null, null, null, metaTitle,
                    metaDescription, verified, videoUrl, hasVideo, originalFormatted, discountPercent, promotionName,
                    compliance, extraDutyCents, extraDutyFormatted, dutyGroupId, dutyCovered, shippingCovered, null,
                    null, null, null, stockCountries, saleTax == null ? null : saleTax.withoutAmount());
        }

        /**
         * Las variantes con su desglose fuera.
         *
         * <p>Hermana de {@link #tiersWithoutSurcharge()} y por el mismo motivo: desde que el desglose viaja
         * POR VARIANTE, limpiar solo los campos sueltos de la ficha dejaba las mismas cifras dentro de
         * cada variante. Una lista anidada no la ve quien repasa la lista de nulos de arriba.
         */
        private List<VariantView> variantsWithoutBreakdown() {
            return variants == null ? null : variants.stream().map(VariantView::withoutBreakdown).toList();
        }

        /** La marca no se publica —es la fábrica—, pero la ley obliga a nombrar al fabricante en la oferta. */
        private ProductComplianceView complianceWithManufacturer() {
            return compliance == null ? null : compliance.withManufacturer(brand);
        }

        private List<ProductImageView> imagesWithoutSource() {
            return images == null
                    ? null
                    : images.stream().filter(i -> i.cdnUrl() != null && !i.cdnUrl().isBlank())
                            .map(ProductImageView::withoutSource).toList();
        }

        private List<VariantOptionView> axesWithoutSource() {
            return variantOptions == null
                    ? null
                    : variantOptions.stream().map(VariantOptionView::withoutSource).toList();
        }

        private List<VariantView> variantsWithoutSource() {
            return variants == null
                    ? null
                    : variantsWithoutBreakdown().stream().map(VariantView::withoutSource).toList();
        }

        /** Los tramos con el recargo fuera: es un importe interno, igual que el resto del desglose. */
        private List<PriceTierView> tiersWithoutSurcharge() {
            return priceTiers == null ? null : priceTiers.stream().map(PriceTierView::withoutSurcharge).toList();
        }

        /** Sin promoción: atajo para los usos que no la calculan. */
        public ProductDetailView(UUID id, String slug, String source, String externalId, SupplierView supplier,
                UUID categoryId, String title, String shortDescription, String description, String titleZh,
                String shortDescriptionZh, String descriptionZh, String brand, int moq, BigDecimal basePrice,
                String currency, BigDecimal rating, int reviewCount, int monthlySales, BigDecimal repurchaseRate,
                BigDecimal trendScore, String status, String sourceUrl, Instant ingestedAt, Instant lastSyncedAt,
                List<ProductImageView> images, List<VariantOptionView> variantOptions, List<VariantView> variants,
                List<PriceTierView> priceTiers, BigDecimal costUsd, BigDecimal retailUsd, BigDecimal displayPrice,
                String displayCurrency, String displaySymbol, String displayFormatted, BigDecimal appliedMarginPercent,
                String baseFormatted, String internalMarginFormatted, String shippingFormatted, String metaTitle,
                String metaDescription, boolean verified, String videoUrl, boolean hasVideo) {
            this(id, slug, source, externalId, supplier, categoryId, title, shortDescription, description, titleZh,
                    shortDescriptionZh, descriptionZh, brand, moq, basePrice, currency, rating, reviewCount,
                    monthlySales, repurchaseRate, trendScore, status, sourceUrl, ingestedAt, lastSyncedAt, images,
                    variantOptions, variants, priceTiers, costUsd, retailUsd, displayPrice, displayCurrency,
                    displaySymbol, displayFormatted, appliedMarginPercent, baseFormatted, internalMarginFormatted,
                    shippingFormatted, null, null, null, null, null, null, null, null, null, null, metaTitle,
                    metaDescription, verified, videoUrl, hasVideo, null, null, null, null, null, null, null, false,
                    false, null, null, null, null);
        }
    }

    /**
     * Un país del desplegable del filtro «dónde está el producto» y cuántos productos visibles tiene.
     *
     * @param code  ISO-3166 alfa-2 en mayúsculas
     * @param count productos ACTIVE con imagen espejada, los que puede ver el listado
     */
    public record StockCountryView(String code, long count) {
    }

    public record BestsellerView(UUID productId, String slug, String title, String mainImage, int rank, String listCode,
            Instant capturedAt) {
    }

    /**
     * Una promoción vigente, para anunciarla en la portada.
     *
     * <p>Solo lleva lo que el escaparate necesita pintar: ni el alcance interno ni los topes de uso,
     * que son cosa del admin.
     */
    public record LivePromotionView(UUID id, String name, Integer percentOff, String endsAt, String scope,
            List<ProductSummaryView> products) {
    }

}
