package com.nx036.dropshipping.catalog.infrastructure.persistence.mapper;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.BreakdownView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.PriceTierView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductDetailView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductImageView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.SaleTaxView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.VariantOptionView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.VariantValueView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.VariantView;
import com.nx036.dropshipping.catalog.application.port.ProductPricing;
import com.nx036.dropshipping.catalog.application.service.EuComplianceService;
import com.nx036.dropshipping.catalog.domain.enums.VariantAxisLabel;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductPriceTierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantOptionEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantValueEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantValueTranslationEntity;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.common.infrastructure.security.SecurityUtils;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class ProductMapper {

    private final SupplierMapper supplierMapper;
    private final ProductPricing pricingService;
    private final CurrencyRateService currencyRateService;
    private final EuComplianceService euComplianceService;

    public ProductSummaryView toSummary(ProductEntity p, String language) {
        return toSummary(p, language, null);
    }

    /**
     * Igual, pero con el precio YA RESUELTO en vez de calcularlo.
     *
     * <p>Lo usa el historial de visitas, que guarda el precio tal como lo vio la persona en el momento de
     * abrir la ficha. Rehacerlo al pintar la página son, por cada una de las cincuenta fichas, una
     * conversión de divisa, el margen del país de registro, el IVA, el envío, las dos bolsas de subvención
     * y el recargo fijo: eso era lo que hacía lento el historial, no leer las visitas.
     *
     * <p>Con {@code precioYaResuelto} a nulo se calcula como siempre, que es lo que necesitan las visitas
     * anteriores a que se empezara a guardar.
     */
    public ProductSummaryView toSummary(ProductEntity p, String language, PricedAmount priceAlreadyResolved) {
        if (p == null)
            return null;
        String title = pickTitle(p, language);
        String image = p.getImages().stream().findFirst().map(this::pickImageUrl).orElse(null);
        PricedAmount priced = priceAlreadyResolved != null ? priceAlreadyResolved : pricingService.priceFor(p);
        // Unidades sumando las variantes ACTIVAS. Sin ninguna variante activa se devuelve `null`, no
        // cero: son cosas distintas y el escaparate las trata distinto. Cero significa «lo hay y se ha
        // agotado» y pinta la marca de agua «SIN STOCK»; null significa «este producto no lleva el
        // stock por variante», que no impide venderlo. Sumar sobre una lista vacía da cero, así que
        // los productos sin variantes salían marcados como agotados sin estarlo.
        Integer availableUnits = null;
        try {
            List<ProductVariantEntity> activeOnes = p.getVariants() == null
                    ? List.of()
                    : p.getVariants().stream().filter(v -> v != null && v.isActive()).toList();
            availableUnits = activeOnes.isEmpty() ? null : activeOnes.stream().mapToInt(v -> v.getStock()).sum();
        } catch (Exception ignored) {
            /* lazy init fuera de tx → fallback a null */ }

        // Coste del proveedor SOLO para ADMIN, igual que en toDetail. `basePrice` NO es un precio de venta:
        // es el importe que se paga al proveedor en CNY, la base sobre la que PricingService aplica el
        // margen. Publicarlo junto al precio final permite a cualquiera calcular la ganancia exacta por
        // producto — y el listado lo devolvía a todo el mundo, incluida la API de partners, mientras la
        // ficha sí lo filtraba desde el principio. El escaparate ya pinta `displayFormatted`, que es la
        // única cifra que le corresponde ver.
        boolean admin = SecurityUtils.isAdmin();
        return new ProductSummaryView(p.getId(), p.getSlug(), title, image, admin ? p.getBasePrice() : null,
                admin ? p.getCurrency() : null,
                // El recuento viaja junto a la nota: sin él, la tarjeta pinta las cinco estrellas del
                // 5,0 de origen que trae el catálogo para lo que nadie ha valorado.
                p.getRating(), p.getReviewCount(), p.getMonthlySales(), p.getTrendScore(),
                // `retailUsd` también SOLO para admin, por el mismo motivo y con la misma incoherencia que
                // `basePrice`: la ficha ya lo ocultaba a quien no es admin (línea ~84) y el listado lo
                // publicaba a todo el mundo. Es el precio canónico en USD antes de convertir; al cliente le
                // corresponde `displayFormatted`, en su divisa.
                p.getStatus() != null ? p.getStatus().name() : null, admin ? priced.retailUsd() : null,
                priced.displayAmount(), priced.displayCurrency(), priced.displaySymbol(), priced.displayFormatted(),
                p.getInventoryCount(), availableUnits, Boolean.TRUE.equals(p.getVerified()),
                // La rebaja viaja YA resuelta desde el motor de precios: el escaparate solo la pinta.
                priced.originalFormatted(), priced.discountPercent(), priced.promotionName())
                // La tienda pone parte del porte de este producto. Se resuelve AQUÍ, dentro del listado,
                // y no fuera con el arancel: la bolsa de envío se descuenta del porte del pedido vaya a
                // donde vaya, así que no depende del país ni del carrito y puede viajar en la caché.
                .withShippingCovered(putFreightShare(p)).withStockCountries(countriesOf(p));
    }

    /**
     * ¿Pone la tienda parte del porte de este producto?
     *
     * <p>Un importe nulo, cero o negativo cuenta como que no: un negativo no es una subvención al revés
     * —que le cobraría al cliente MÁS porte del cotizado—, es un dato mal metido. Misma regla que aplica
     * {@code ProductSubsidyService} al repartir las bolsas en el cobro, para que el catálogo no prometa
     * algo que luego no se descuenta.
     */
    private static boolean putFreightShare(ProductEntity p) {
        return p.getShippingUserCny() != null && p.getShippingUserCny().signum() > 0;
    }

    public ProductDetailView toDetail(ProductEntity p, String language, List<ProductPriceTierEntity> tiers) {
        ProductTranslationEntity tr = resolveTranslation(p.getTranslations(), language);
        PricedAmount priced = pricingService.priceFor(p);
        // Coste y margen/ganancia SOLO para ADMIN. OPERATOR (soporte) y USER ven el precio de venta
        // (displayAmount/displayFormatted) pero NO el coste (costUsd), el retail USD ni el % de margen.
        boolean admin = SecurityUtils.isAdmin();
        BigDecimal costUsd = admin ? priced.costUsd() : null;
        BigDecimal retailUsd = admin ? priced.retailUsd() : null;
        BigDecimal appliedMarginPercent = admin ? priced.appliedMarginPercent() : null;
        // Coste del proveedor en la FICHA, con el mismo criterio que ya se aplicaba aquí a costUsd/retailUsd
        // y que se aplicó al listado (toSummary). `basePrice` es lo que se paga al proveedor en CNY y
        // `currency` la etiqueta que lo delata: publicados junto al precio de venta, una sola división deja
        // a la vista la ganancia exacta de cada producto. Cerrar el listado y dejar la ficha abierta no
        // tapaba nada, porque a la ficha se llega con un enlace directo. El escaparate no los necesita —solo
        // pinta `displayFormatted`, que ya viene compuesto y formateado—, mientras que el editor del admin sí
        // tarifica con ellos, así que siguen viajando para ADMIN.
        BigDecimal basePrice = admin ? p.getBasePrice() : null;
        String currency = admin ? p.getCurrency() : null;
        // Desglose base/IVA/envío/recargo: SOLO admin (el usuario final ve únicamente el total = displayFormatted).
        String baseFormatted = admin ? priced.baseFormatted() : null;
        String internalMarginFormatted = admin ? priced.internalMarginFormatted() : null;
        String shippingFormatted = admin ? priced.shippingFormatted() : null;
        // Recargo fijo por producto (30-ago-2026): el valor crudo en CNY (lo que edita el admin) y el
        // formateado. SOLO admin; el cliente solo ve displayFormatted (que ya lo incluye en el total).
        // El IVA crudo en CNY, para poder editarlo desde la ficha (23-sep-2026). Mismo par que el
        // recargo: valor tecleado + valor ya convertido a la moneda de la peticion.
        // El porcentaje crudo es dato interno: solo viaja para quien administra, igual que el recargo.
        BigDecimal internalMarginPct = admin ? p.getInternalMarginPct() : null;
        BigDecimal surchargePct = admin ? p.getSurchargePct() : null;
        // Las bolsas de subvención son SOLO admin: el cliente ve su efecto en el desglose del checkout,
        // nunca el importe que se les ha asignado.
        BigDecimal shippingUserCny = admin ? p.getShippingUserCny() : null;
        BigDecimal dutyUserEur = admin ? p.getDutyUserEur() : null;
        String surchargeFormatted = admin ? priced.surchargeFormatted() : null;
        // La ganancia es dato interno: no sale nunca del panel.
        String profitFormatted = admin ? priced.profitFormatted() : null;
        // El margen de ganancia y el precio base son importes internos, como el resto del desglose:
        // el precio base dice hasta dónde puede bajar una campaña y el margen, cuánto se gana.
        String profitMarginFormatted = admin ? priced.profitMarginFormatted() : null;
        String basePriceFormatted = admin ? priced.basePriceFormatted() : null;
        String shippingUserFormatted = admin ? priced.shippingUserFormatted() : null;
        String dutyUserFormatted = admin ? priced.dutyUserFormatted() : null;
        // Servicios de almacén: el valor propio (nulo = hereda) y el importe aplicado. Solo admin.
        BigDecimal labelingCny = admin ? p.getLabelingCny() : null;
        BigDecimal repackagingCny = admin ? p.getRepackagingCny() : null;
        String labelingFormatted = admin ? priced.labelingFormatted() : null;
        String repackagingFormatted = admin ? priced.repackagingFormatted() : null;
        return new ProductDetailView(p.getId(), p.getSlug(), p.getSource(), p.getExternalId(),
                p.getSupplier() != null ? supplierMapper.toView(p.getSupplier()) : null,
                p.getCategory() != null ? p.getCategory().getId() : null, tr != null ? tr.getTitle() : p.getTitleZh(),
                tr != null ? tr.getShortDescription() : p.getShortDescriptionZh(),
                tr != null ? tr.getDescription() : p.getDescriptionZh(), p.getTitleZh(), p.getShortDescriptionZh(),
                p.getDescriptionZh(), p.getBrand(), p.getMoq(), basePrice, currency, p.getRating(), p.getReviewCount(),
                p.getMonthlySales(), p.getRepurchaseRate(), p.getTrendScore(),
                p.getStatus() != null ? p.getStatus().name() : null, p.getSourceUrl(), p.getIngestedAt(),
                p.getLastSyncedAt(), p.getImages().stream().map(this::toImageView).toList(),
                p.getVariantOptions().stream().map(o -> toOptionView(o, language)).toList(),
                p.getVariants().stream().map(v -> toVariantView(p, v, language, admin)).toList(),
                tiers == null ? Collections.emptyList() : tiers.stream().map(x -> toPriceTierView(x, tiers)).toList(),
                costUsd, retailUsd, priced.displayAmount(), priced.displayCurrency(), priced.displaySymbol(),
                priced.displayFormatted(), appliedMarginPercent, baseFormatted, internalMarginFormatted,
                shippingFormatted, internalMarginPct, surchargePct, surchargeFormatted, profitFormatted,
                profitMarginFormatted, basePriceFormatted, shippingUserCny, dutyUserEur, shippingUserFormatted,
                dutyUserFormatted, tr != null ? tr.getMetaTitle() : null, tr != null ? tr.getMetaDescription() : null,
                Boolean.TRUE.equals(p.getVerified()), videoUrlOf(p), Boolean.TRUE.equals(p.getHasVideo()),
                priced.originalFormatted(), priced.discountPercent(), priced.promotionName(),
                // Cumplimiento del Reglamento (UE) 2023/988. Va en TODAS las fichas, también las del admin:
                // el art. 19 obliga a mostrarlo en la oferta, y el panel necesita el mismo bloque para saber
                // qué le falta a cada referencia.
                euComplianceService.forProduct(p.getCategory() != null ? p.getCategory().getId() : null,
                        p.getManufacturerName(), p.getManufacturerAddress(), p.getManufacturerEmail(), language),
                // El arancel adicional no se resuelve aquí: depende del CARRITO de quien mira, no del
                // producto, y este mapeo va cacheado. Lo decora el controlador con la ficha ya construida,
                // y con él el indicador de quién paga el derecho, que además depende del país.
                null, null, null, false,
                // El porte que pone la tienda SÍ se resuelve aquí, igual que en el listado: no depende del
                // carrito ni del país, así que puede viajar dentro de la caché. Con la misma regla que
                // toSummary, para que la ficha no desmienta a la tarjeta que ha traído hasta ella.
                putFreightShare(p), labelingCny, repackagingCny, labelingFormatted, repackagingFormatted,
                countriesOf(p), SaleTaxView.of(priced.saleTax(), admin ? priced.saleTaxFormatted() : null));
    }

    /**
     * Países donde está el producto, ordenados y nunca nulos. Se leen de la colección perezosa del producto,
     * que se trae por lotes (@BatchSize): pintar una página de cincuenta tarjetas es UNA consulta más, no
     * cincuenta. Si la colección no se puede leer (producto fuera de sesión) se devuelve vacía en vez de
     * romper el listado: es un dato informativo.
     */
    private static List<String> countriesOf(ProductEntity p) {
        try {
            return p.getStockCountries() == null ? List.of() : p.getStockCountries().stream().sorted().toList();
        } catch (org.hibernate.LazyInitializationException e) {
            return List.of();
        }
    }

    public ProductImageView toImageView(ProductImageEntity img) {
        return new ProductImageView(img.getId(), img.getPosition(), img.getRole(), img.getSourceUrl(), img.getCdnUrl());
    }

    /** Sin el desglose: el escaparate y los usos que no administran. */
    public VariantView toVariantView(ProductEntity product, ProductVariantEntity v, String language) {
        return toVariantView(product, v, language, false);
    }

    public VariantView toVariantView(ProductEntity product, ProductVariantEntity v, String language, boolean admin) {
        // Display variant price converted via PricingService too
        PricedAmount priced = pricingService.priceFor(product, v);
        // El desglose de ESTA variante. Se arma aquí porque `priced` ya está calculado para poder
        // enseñar su precio: lo que se hacía era quedarse con el total y tirar las líneas que lo
        // forman. El del producto sale de priceFor(product, null), que cae en la variante
        // representativa —la MÁS BARATA—, así que en cuanto una ficha tiene variantes a precios
        // distintos el desglose y el precio de arriba son de productos distintos y no suman.
        BreakdownView breakdown = admin
                ? new BreakdownView(priced.baseFormatted(), priced.internalMarginFormatted(),
                        product.getInternalMarginPct(), priced.shippingFormatted(), priced.surchargeFormatted(),
                        product.getSurchargePct(), priced.shippingUserFormatted(), priced.dutyUserFormatted(),
                        priced.basePriceFormatted(), priced.profitMarginFormatted(), priced.profitFormatted(),
                        product.getLabelingCny(), product.getRepackagingCny(), priced.labelingFormatted(),
                        priced.repackagingFormatted(), priced.saleTaxFormatted())
                : null;
        // Peso por variante: usa el del paquete (bruto) si existe, si no el neto. Dimensiones tal cual (mm).
        Integer weight = (v.getPackageWeightGrams() != null && v.getPackageWeightGrams() > 0)
                ? v.getPackageWeightGrams()
                : v.getWeightGrams();
        return new VariantView(v.getId(), v.getSku(), v.getTitle(), priced.displayAmount(), // shown in user currency
                priced.displayFormatted(), v.getStock(), pickVariantImage(v),
                VariantOptionTranslator.translate(v.getOptions(), product, language), v.isActive(), weight,
                v.getLengthMm(), v.getWidthMm(), v.getHeightMm(), priced.originalFormatted(), priced.discountPercent(),
                // El envío de ESTA variante, tal cual: no se sustituye por el del producto cuando
                // falta. Un null dice "no declara envío propio" y quien pinta decide qué enseñar;
                // rellenarlo aquí con el del producto borraría esa diferencia.
                v.getShippingCny(), breakdown);
    }

    /**
     * Dirección del vídeo que se le da al navegador: la NUESTRA si ya está espejado, la del proveedor si
     * todavía no.
     *
     * <p>Es la misma preferencia que las imágenes hacen con {@code cdnUrl} sobre {@code sourceUrl}. Mientras
     * el espejado no ha terminado se sigue sirviendo la del origen —vale más un vídeo de Alibaba que
     * ninguno—, y en cuanto termina la ficha deja de salir de nuestro dominio sin que haya que tocar nada.
     */
    static String videoUrlOf(ProductEntity p) {
        String ownOne = p.getVideoCdnUrl();
        return ownOne != null && !ownOne.isBlank() ? ownOne : p.getVideoUrl();
    }

    /** Back-compat overload (without product); used by ProductMapperTest. */
    public VariantView toVariantView(ProductVariantEntity v) {
        Integer weight = (v.getPackageWeightGrams() != null && v.getPackageWeightGrams() > 0)
                ? v.getPackageWeightGrams()
                : v.getWeightGrams();
        return new VariantView(v.getId(), v.getSku(), v.getTitle(), v.getPrice(), null, v.getStock(),
                pickVariantImage(v), v.getOptions(), v.isActive(), weight, v.getLengthMm(), v.getWidthMm(),
                v.getHeightMm());
    }

    /** Back-compat: opción sin idioma (no resuelve traducción) — usado por tests/llamadas heredadas. */
    public VariantOptionView toOptionView(VariantOptionEntity o) {
        return toOptionView(o, null);
    }

    public VariantOptionView toOptionView(VariantOptionEntity o, String language) {
        List<VariantValueView> vals = o.getValues().stream().map(v -> toValueView(v, language)).toList();
        /*
         * El NOMBRE del eje va traducido en `name`, y `nameZh` se queda COMO ESTÁ.
         *
         * No es una asimetría caprichosa: `nameZh` es la clave con la que cada variante guarda sus
         * opciones (`options_json`), así que traducirlo rompe el emparejado —la ficha en inglés
         * buscaba «Size» donde la variante dice «Talla» y todas las combinaciones salían agotadas—.
         * Uno identifica, el otro se enseña.
         */
        String shown = o.getName() != null && !o.getName().isBlank() ? o.getName() : o.getNameZh();
        return new VariantOptionView(o.getId(), o.getNameZh(), VariantAxisLabel.localize(shown, language),
                o.getPosition(), vals);
    }

    public VariantValueView toValueView(VariantValueEntity v, String language) {
        // Traducciones por idioma + override neutral (value). valueLocalized = traducción del idioma
        // pedido, si no el override neutral; el frontend cae a translateVariantCN(valueZh) si ambos faltan.
        Map<String, String> tr = new LinkedHashMap<>();
        for (VariantValueTranslationEntity t : v.getTranslations()) {
            if (t.getLanguage() != null && t.getValue() != null) {
                tr.put(t.getLanguage().toLowerCase(), t.getValue());
            }
        }
        String localized = language != null ? tr.get(language.toLowerCase()) : null;
        if (localized == null) {
            localized = v.getValue();
        }
        return new VariantValueView(v.getId(), v.getValueZh(), v.getValue(), localized, pickValueImage(v),
                v.getImageSourceUrl(), v.getPosition(), tr);
    }

    /**
     * Traduce el mapa {@code options} de UNA variante (SKU) al idioma pedido — el mismo dato que
     * {@code toOptionView}/{@code toValueView} ya traducen para el selector visual, pero que hasta ahora
     * viajaba crudo en chino para cada variante del carrito. Las claves (nombre del eje, p.ej. "Color")
     * NO se tocan: el pipeline de carga ya las traduce antes de guardarlas. Solo el VALOR ("黑色") se
     * resuelve contra {@code variant_value_translation}, emparejando por el chino igual que hace
     * {@code BulkProductFields.applyVariantValueTranslations} al importar.
     *
     * <p>Si el valor no tiene traducción para el idioma pedido —o no aparece entre los ejes del
     * producto—, se conserva el valor crudo tal cual llegó: nunca se deja el campo vacío.
     */

    /** Índice valor-en-chino → valor localizado, aplanando TODOS los ejes del producto. */

    /** Idioma pedido → override neutral (value). Mismo criterio que {@link #toValueView}. */

    public PriceTierView toPriceTierView(ProductPriceTierEntity t) {
        return toPriceTierView(t, List.of(t));
    }

    /**
     * La fila de la tabla de cantidades, tarificada por la MISMA via que el cobro.
     *
     * <p>Necesita la escalera entera, no solo su propia fila, porque el tramo se aplica como proporcion
     * sobre el precio de la variante y esa proporcion se mide contra el primer escalon. Es lo que hace
     * que la primera fila valga exactamente lo mismo que la cifra grande de la ficha —factor 1— y que
     * las demas bajen lo que el proveedor declara, sin regalar el sobreprecio de una variante cara.
     */
    public PriceTierView toPriceTierView(ProductPriceTierEntity t, List<ProductPriceTierEntity> ladder) {
        // El tramo se guarda en la moneda del proveedor (CNY) como COSTE, y se tarifica por la MISMA vía
        // que el precio de la ficha, el de la variante y el del pedido.
        //
        // Antes tenía su propia cuenta —coste → USD → margen— y se quedaba ahí: le faltaban el IVA y el
        // envío, que sí lleva el precio que se cobra. La ficha anunciaba «2+ → 1,99 $» y al pagar salían
        // 3,57 $ la unidad, un 79% más de lo prometido en la tabla de cantidades.
        //
        // Y el RECARGO es el del tramo, no el del producto (23-sep-2026). Es un coste que no escala con
        // la cantidad -gestion de la compra, manipulado, la parte fija del despacho-, asi que cobrarlo
        // igual por una unidad que por diez mil encarece el pedido grande justo donde esta tabla promete
        // lo contrario. Nulo = el tramo no tiene uno propio y hereda el del producto, que es lo que deja
        // intactos los que ya estaban cargados.
        // Se tarifica la CANTIDAD MINIMA del tramo por la misma puerta que la cesta y el pedido. Antes
        // esta fila usaba el importe del tramo tal cual: en los 713 productos cuya variante mas barata no
        // coincide con el primer escalon, la tabla contradecia al precio de portada de su propia ficha.
        PricedAmount priced = pricingService.priceFor(t.getProduct(), null, t.getMinQty(), ladder);
        BigDecimal displayAmount = priced.displayAmount();
        String displayCode = priced.displayCurrency() != null
                ? priced.displayCurrency()
                : pricingService.displayCurrencyCode();
        // El recargo crudo es un dato interno: viaja SOLO para quien administra, como el resto del
        // desglose. Para todos los demas lo borra ademas sinDatosInternos(), que es el segundo cerrojo.
        BigDecimal surchargePct = SecurityUtils.isAdmin() ? t.getSurchargePct() : null;
        return new PriceTierView(t.getMinQty(), t.getMaxQty(), displayAmount, displayCode,
                priced.displayFormatted() != null
                        ? priced.displayFormatted()
                        : currencyRateService.formatDisplay(displayAmount, displayCode),
                surchargePct);
    }

    /* ------------------ helpers ------------------ */

    private String pickTitle(ProductEntity p, String language) {
        String lang = resolveLanguage(language);
        // Try requested lang → en → zh (titleZh)
        return findTranslation(p.getTranslations(), lang).map(ProductTranslationEntity::getTitle)
                .filter(s -> s != null && !s.isBlank()).or(() -> findTranslation(p.getTranslations(), "en")
                        .map(ProductTranslationEntity::getTitle).filter(s -> s != null && !s.isBlank()))
                .orElse(p.getTitleZh());
    }

    private String resolveLanguage(String requested) {
        if (requested != null && !requested.isBlank())
            return requested.toLowerCase();
        return LocaleHolder.get();
    }

    private Optional<ProductTranslationEntity> findTranslation(List<ProductTranslationEntity> ts, String lang) {
        if (ts == null || lang == null)
            return Optional.empty();
        return ts.stream().filter(t -> lang.equalsIgnoreCase(t.getLanguage())).findFirst();
    }

    /**
     * Traducción efectiva para mostrar: idioma pedido → inglés → primera disponible. Nunca cae al
     * chino canónico salvo que no exista ninguna traducción (entonces devuelve null y el caller usa zh).
     * Así un idioma sin traducción propia (fr/de/…) ve inglés, no el título original en chino.
     */
    private ProductTranslationEntity resolveTranslation(List<ProductTranslationEntity> ts, String lang) {
        if (ts == null || ts.isEmpty()) {
            return null;
        }
        return findTranslation(ts, lang).or(() -> findTranslation(ts, "en")).orElseGet(() -> ts.stream()
                .filter(t -> t.getTitle() != null && !t.getTitle().isBlank()).findFirst().orElse(null));
    }

    private String pickImageUrl(ProductImageEntity img) {
        return img.getCdnUrl() != null && !img.getCdnUrl().isBlank() ? img.getCdnUrl() : img.getSourceUrl();
    }

    private String pickVariantImage(ProductVariantEntity v) {
        if (v.getImageCdnUrl() != null && !v.getImageCdnUrl().isBlank())
            return v.getImageCdnUrl();
        return v.getImageSourceUrl();
    }

    private String pickValueImage(VariantValueEntity v) {
        if (v.getImageCdnUrl() != null && !v.getImageCdnUrl().isBlank())
            return v.getImageCdnUrl();
        return v.getImageSourceUrl();
    }
}
