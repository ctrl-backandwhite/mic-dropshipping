package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.catalog.application.service.CustomsDataCheck;
import com.nx036.dropshipping.catalog.application.service.ProductIdentifiers;
import com.nx036.dropshipping.catalog.application.service.ProductWeight;
import com.nx036.dropshipping.catalog.domain.enums.CatalogMessage;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantOptionEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantValueEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.VariantValueTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.customs.application.service.DeclarationLine;
import com.nx036.dropshipping.customs.application.service.DeclaredBrand;
import com.nx036.dropshipping.customs.application.service.DutyParcel;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.OrderDeclaredValue;
import com.nx036.dropshipping.shipping.application.service.ParcelAggregator;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter;
import com.nx036.dropshipping.shipping.application.service.ShippingPlan;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Qué se le declara a la aduana de un pedido, <b>con independencia del transportista</b>.
 *
 * <p>Vive aquí y no dentro de un proveedor porque desde que hay dos transportistas
 * ({@code YUNEXPRESS} y {@code FOURPX}) <b>los dos tienen que declarar exactamente lo mismo</b>, y eso
 * no es una cuestión de estilo:
 *
 * <ul>
 *   <li><b>El derecho de 3 EUR de la UE se cobra por línea de declaración.</b> Lo que separa una línea
 *       de otra es la terna partida + descripción + origen, y es la MISMA clave con la que
 *       {@link CustomsDutyLinesService} cuenta lo que se le cobra al comprador en el checkout. Si cada
 *       transportista agrupara a su manera, el número de derechos declarados dejaría de coincidir con
 *       el número de derechos cobrados, y la diferencia la pone el comercio al despachar.</li>
 *   <li><b>El nombre declarado tiene que ser el del snapshot del pedido</b>, no el que tenga el producto
 *       hoy: es la descripción con la que el checkout contó. Resolverlo de nuevo en cada proveedor abre
 *       la puerta a que uno de los dos lo resuelva distinto.</li>
 * </ul>
 *
 * <p>Estaba dentro de {@code YunExpressFulfillmentService}, que lo expone y lo seguirá exponiendo con
 * sus propios tipos; aquí está la lógica y allí solo la traducción a la forma que pide su API.
 *
 * <p>Lo que <b>no</b> está aquí es el peso facturable ni los topes del reparto: dependen de divisores y
 * de límites que cada transportista publica a su manera, así que cada proveedor aplica los suyos sobre
 * las {@link ParcelSplitter.Unit unidades} que sí se construyen una sola vez.
 */
@Service
@RequiredArgsConstructor
public class OrderDeclaration {

    /** Peso que se asume para un artículo cuyo producto ya no está en el catálogo. */
    private static final int UNKNOWN_WEIGHT_GRAMS = 500;
    /** Largo maximo de la especificacion que se declara. */
    private static final int MAX_ESPECIFICACION = 100;
    /** Ideogramas: una especificacion con ellos no es inglesa. */
    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");

    private final ProductRepository productRepository;
    private final CustomsDutyLinesService customsDutyLines;

    /** Base de la tienda: la {@code sales_url} declarada es la ficha en ella, nunca la del proveedor. */
    @Value("${nexadrop.storefront.base-url:http://localhost:3003}")
    private String storefrontBaseUrl;

    /**
     * Una línea de la declaración aduanera, en forma neutra: ni los nombres de campo de YunExpress ni
     * los de 4PX.
     *
     * <p>{@code marca} y {@code origen} están aquí porque <b>4PX los exige</b> —la marca en los dos
     * sentidos, con {@code none} si no hay— y YunExpress no los pide. Que el que no los use no los mande
     * es decisión del proveedor; que se calculen igual para los dos, no.
     *
     * <p>El unitario va en {@code double} y no en céntimos porque es un <b>promedio</b>: al fusionar
     * varios artículos en una línea se suma la cantidad y se promedia el precio, que es lo que admite
     * una línea de declaración. Lo que no cambia al promediar es el valor total declarado.
     *
     * <p>{@code urlVenta} es la URL del proveedor (la sigue usando 4PX). Los campos nuevos son para la UE:
     * {@code mpid}, {@code nspid} y {@code spid} llevan los PID de todos los artículos fusionados en la
     * línea, distintos y separados por coma, y {@code salesUrl} es la ficha en la tienda (vacía si el
     * producto no tiene slug; jamás la de 1688).
     */
    public record Linea(String nameEn, String localName, String tariffLine, String brand, String origen, int quantity,
            double unitAmount, String currency, double unitWeightKg, String material, String uso, String sku,
            String saleUrl, String mpid, String nspid, String spid, String salesUrl, String manufacturer,
            String especificacion) {

        /** Linea sin fabricante ni especificacion (quien no los declara). */
        public Linea(String nameEn, String localName, String tariffLine, String brand, String origen, int quantity,
                double unitAmount, String currency, double unitWeightKg, String material, String uso, String sku,
                String saleUrl, String mpid, String nspid, String spid, String salesUrl) {
            this(nameEn, localName, tariffLine, brand, origen, quantity, unitAmount, currency, unitWeightKg, material,
                    uso, sku, saleUrl, mpid, nspid, spid, salesUrl, null, null);
        }
    }

    /**
     * La declaración del pedido: una línea <b>por línea de declaración</b>, no por artículo comprado.
     *
     * <p>Emitir una por artículo hacía que dos productos que el checkout contó como UNA línea —porque
     * comparten grupo aprobado y viajan con la misma descripción— llegaran a la aduana como DOS, y el
     * segundo derecho lo acababa pagando el comercio.
     */
    public List<Linea> lineasDe(Order order) {
        return lineas(order, null);
    }

    /**
     * La declaración de UN bulto: exactamente las unidades de cada artículo que viajan en él, con su valor
     * y sus PID, fusionadas con la misma clave que {@link #lineasDe}.
     *
     * <p>Antes cada proveedor tomaba las líneas fusionadas del pedido entero y las indexaba con el
     * {@code lineIndex} de las unidades del bulto, que es el del <b>artículo</b>. Mientras no se fusionara
     * nada coincidían; en cuanto dos artículos compartían línea (o un PID obligaba a partirla) los índices
     * se desplazaban y el bulto declaraba cantidades y valores de otro artículo. Aquí el bulto se declara
     * desde sus propias unidades, así que no hay índice que se pueda descuadrar.
     */
    public List<Linea> parcelLines(Order order, ParcelSplitter.Bin parcel) {
        return lineas(order, parcel, null);
    }

    /**
     * La declaración de UN bulto con el valor que le toca ({@link #declaredValue}): cada línea declara su
     * mercancía neta de descuento más, donde el transportista cobra sobre lo declarado, su parte del porte y
     * de los derechos, con el unitario redondeado hacia arriba.
     */
    public List<Linea> parcelLines(Order order, ParcelSplitter.Bin parcel, OrderDeclaredValue.Parcel valor) {
        return lineas(order, parcel, valor);
    }

    /**
     * El valor declarado de cada bulto del pedido ({@link OrderDeclaredValue}): lo que paga el comprador
     * sin su impuesto, repartido por bulto y partida. Con {@code conAnadidos} falso (el transportista no
     * cobra sobre lo declarado) solo la mercancía neta de descuento.
     *
     * @param tarifasCents la tarifa de cada bulto en el mismo orden, para repartir el porte; nulo = por peso
     */
    public List<OrderDeclaredValue.Parcel> declaredValue(Order order, List<ParcelSplitter.Bin> parcels,
            List<Integer> ratesCents, boolean withAdditions) {
        List<OrderItem> items = order.getItems();
        String[] keys = new String[items.size()];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = claveDeLinea(items.get(i), productOf(items.get(i)));
        }
        List<List<OrderDeclaredValue.Unit>> unidades = new ArrayList<>();
        for (ParcelSplitter.Bin bin : parcels) {
            unidades.add(bin.units().stream()
                    .map(u -> new OrderDeclaredValue.Unit(u.weightGrams(), u.valueCents(), keys[u.lineIndex()]))
                    .toList());
        }
        OrderDeclaredValue.ChargedAmounts chargedOnes = OrderDeclaredValue.charged(order.getChargedFreightCents(),
                order.getChargedDutyCents(), order.getShippingCents(), order.getCustomsDutyCents());
        // Descuento 0: los bultos salen de unidadesDe(), cuyas unidades YA son netas. Restarlo otra vez sería un doble
        // descuento y se declararía de menos.
        return OrderDeclaredValue.reparte(new OrderDeclaredValue.Entry(unidades, ratesCents, 0,
                chargedOnes.porteCents(), chargedOnes.dutyCents(), withAdditions));
    }

    /** La clave de la línea de declaración de un artículo: la misma con la que se cuentan los derechos. */
    private String claveDeLinea(OrderItem item, ProductEntity product) {
        return DeclarationLine.keyOf(product != null ? product.getHsCode() : null, nameInEnglish(item, product),
                product != null ? product.getCountryOfOrigin() : null, item.getProductId());
    }

    /** Fusiona los artículos (o, con bulto, solo sus unidades presentes en él) en líneas de declaración. */
    private List<Linea> lineas(Order order, ParcelSplitter.Bin parcel) {
        return lineas(order, parcel, null);
    }

    private List<Linea> lineas(Order order, ParcelSplitter.Bin parcel, OrderDeclaredValue.Parcel valor) {
        String currency = order.getCurrency() != null && !order.getCurrency().isBlank()
                ? order.getCurrency().toUpperCase()
                : "USD";
        Map<String, Accumulator> byLine = new LinkedHashMap<>();
        List<OrderItem> items = order.getItems();
        for (int indice = 0; indice < items.size(); indice++) {
            OrderItem item = items.get(indice);
            int quantity = parcel == null ? Math.max(1, item.getQuantity()) : parcel.quantityOfLine(indice);
            if (quantity <= 0) {
                continue;
            }
            ProductEntity product = productOf(item);
            String nameEn = nameInEnglish(item, product);
            String tariffLine = product != null ? product.getHsCode() : null;
            String origen = product != null ? product.getCountryOfOrigin() : null;
            ProductIdentifiers.Ids pid = ProductIdentifiers.de(product, variantOf(product, item));
            byLine.computeIfAbsent(DeclarationLine.keyOf(tariffLine, nameEn, origen, item.getProductId()),
                    clave -> new Accumulator(new Linea(nameEn, nameInChinese(item, product), tariffLine,
                            DeclaredBrand.de(product != null ? product.getBrand() : null), origen, 0, 0.0, currency,
                            unitWeightKg(product, item), product != null ? product.getCustomsMaterial() : null,
                            product != null ? product.getCustomsUsage() : null, item.getSkuSnapshot(),
                            item.getProductSourceUrl(), null, null, null, saleUrl(product), manufacturerOf(product),
                            null)))
                    .sum(quantity, (long) item.getUnitPriceCents() * quantity, pid,
                            specificationInEnglish(product, variantOf(product, item)));
        }
        List<Linea> out = new ArrayList<>();
        for (Map.Entry<String, Accumulator> e : byLine.entrySet()) {
            out.addAll(e.getValue().cierra(valor == null ? null : valor.de(e.getKey())));
        }
        return out;
    }

    /**
     * El proveedor de 1688 del producto, que es quien lo fabrica (decision del dueno, 7-dic-2026). Sale del
     * proveedor enlazado y, si el producto no lo tiene, de la columna {@code brand}, que en este catalogo
     * guarda el nombre de la fabrica (ver {@link DeclaredBrand}).
     */
    private static String manufacturerOf(ProductEntity product) {
        if (product == null) {
            return null;
        }
        if (product.getSupplier() != null && product.getSupplier().getName() != null
                && !product.getSupplier().getName().isBlank()) {
            return product.getSupplier().getName().trim();
        }
        return product.getBrand() == null || product.getBrand().isBlank() ? null : product.getBrand().trim();
    }

    /**
     * La variante comprada con sus valores en INGLES, solo si hay traduccion al ingles de cada uno: lo que no
     * esta traducido se omite, porque a la aduana no se le manda chino ni otro idioma que no sea el ingles.
     */
    static String specificationInEnglish(ProductEntity product, ProductVariantEntity variant) {
        if (product == null || variant == null || variant.getOptions() == null || variant.getOptions().isEmpty()
                || product.getVariantOptions() == null) {
            return null;
        }
        List<String> values = new ArrayList<>();
        for (String raw : variant.getOptions().values()) {
            String english = englishTranslation(product, raw);
            if (english != null) {
                values.add(english);
            }
        }
        if (values.isEmpty()) {
            return null;
        }
        String spec = String.join(" / ", values);
        return spec.length() > MAX_ESPECIFICACION ? spec.substring(0, MAX_ESPECIFICACION) : spec;
    }

    private static String englishTranslation(ProductEntity product, String valorEnChino) {
        for (VariantOptionEntity opcion : product.getVariantOptions()) {
            if (opcion.getValues() == null) {
                continue;
            }
            for (VariantValueEntity valor : opcion.getValues()) {
                if (valor.getValueZh() == null || !valor.getValueZh().equals(valorEnChino)
                        || valor.getTranslations() == null) {
                    continue;
                }
                for (VariantValueTranslationEntity t : valor.getTranslations()) {
                    if ("en".equalsIgnoreCase(t.getLanguage()) && t.getValue() != null && !t.getValue().isBlank()
                            && !HAN.matcher(t.getValue()).find()) {
                        return t.getValue().trim();
                    }
                }
            }
        }
        return null;
    }

    /** Ficha del producto en la tienda; vacía si no hay slug o no hay base. Nunca la URL del proveedor. */
    private String saleUrl(ProductEntity product) {
        if (product == null || product.getSlug() == null || product.getSlug().isBlank() || storefrontBaseUrl == null
                || storefrontBaseUrl.isBlank()) {
            return "";
        }
        String base = storefrontBaseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/catalog/" + product.getSlug().trim();
    }

    /**
     * Qué le falta a la declaración para pasar aduana sin fricción (vacío = completa).
     *
     * <p>Los cinco datos obligatorios los decide {@link CustomsDataCheck}: son los mismos que el panel
     * exige para dar un producto por listo para vender, y tenerlos escritos dos veces era pedir que un
     * día dejaran de coincidir.
     */
    public List<String> customsGaps(List<Linea> lineas) {
        List<String> gaps = new ArrayList<>();
        for (Linea linea : lineas) {
            String who = linea.sku() != null ? linea.sku() : linea.nameEn();
            for (CustomsDataCheck.CustomsField campo : CustomsDataCheck.missingInLine(linea.nameEn(), linea.localName(),
                    linea.tariffLine(), linea.unitWeightKg(), linea.unitAmount())) {
                gaps.add(CatalogMessage.WITHOUT_FIELD.of(LocaleHolder.get(), campo.label(), who));
            }
        }
        return gaps;
    }

    /**
     * Las unidades físicas del pedido, una por artículo comprado, listas para repartir en bultos, con su valor NETO de
     * descuento ({@link OrderDeclaredValue#netUnits}).
     *
     * <p>Cada unidad recuerda de qué línea del pedido salió, que es lo que permite después saber qué
     * lleva cada paquete. Los <b>topes</b> del reparto no se aplican aquí: los pone cada transportista,
     * porque el peso máximo lo fija el canal por el que va a salir la guía.
     */
    public List<ParcelSplitter.Unit> unidadesDe(Order order) {
        List<ParcelSplitter.Unit> unidades = new ArrayList<>();
        List<OrderItem> items = order.getItems();
        for (int linea = 0; linea < items.size(); linea++) {
            OrderItem item = items.get(linea);
            ProductEntity product = productOf(item);
            ProductVariantEntity variant = variantOf(product, item);
            int unitWeight = product != null ? ProductWeight.unitGrams(product, variant) : UNKNOWN_WEIGHT_GRAMS;
            boolean bateria = product != null && ParcelAggregator.hasBattery(product);
            // El proveedor (paquete de entrada al almacén) y la línea de declaración: con ellos el reparto
            // respeta lo que el almacén sabe hacer y junta las partidas iguales (13-dic-2026).
            String group = CustomsDutyLinesService.groupOf(product);
            // La clave es la de la LÍNEA DE DECLARACIÓN del pedido (la misma que usa el checkout, con el
            // snapshot del pedido por delante): con ella se cuentan los derechos y se reparte el valor.
            String clave = claveDeLinea(item, product);
            for (int q = 0; q < Math.max(1, item.getQuantity()); q++) {
                unidades.add(new ParcelSplitter.Unit(linea, unitWeight, item.getUnitPriceCents(),
                        measure(product, variant, Measure.LARGO), measure(product, variant, Measure.ANCHO),
                        measure(product, variant, Measure.ALTO), bateria, group, clave));
            }
        }
        // NETAS: cada unidad lleva el precio menos su parte del descuento TOTAL del pedido (cupón o referido más el
        // descuento por la compra). El checkout reparte con las mismas unidades netas, y por eso el umbral de 150 EUR,
        // el tope del contrato y el tope de valor declarado miden aquí lo mismo que midió el cobro.
        return OrderDeclaredValue.netUnits(unidades, order.getDiscountCents());
    }

    /**
     * Los bultos del pedido con sus partidas arancelarias, para valorar el derecho fijo.
     *
     * <p>Se cuenta con el MISMO transportista y canal que usa el reparto real: si el derecho se contase
     * sobre otro número de bultos, lo cobrado al cliente y lo liquidado en aduana dejarían de coincidir.
     */
    public List<DutyParcel> dutiableParcels(Order order, String carrier, String canal) {
        List<CustomsDutyLinesService.Line> lineas = new ArrayList<>();
        for (OrderItem item : order.getItems()) {
            ProductEntity product = productOf(item);
            if (product == null) {
                continue;
            }
            ProductVariantEntity variant = variantOf(product, item);
            lineas.add(new CustomsDutyLinesService.Line(product.getId(), product.getHsCode(),
                    DeclarationLine.descriptionOf(product), product.getCountryOfOrigin(),
                    Math.max(1, item.getQuantity()), item.getUnitPriceCents(),
                    ProductWeight.unitGrams(product, variant), measure(product, variant, Measure.LARGO),
                    measure(product, variant, Measure.ANCHO), measure(product, variant, Measure.ALTO),
                    ParcelAggregator.hasBattery(product), CustomsDutyLinesService.groupOf(product)));
        }
        ShippingPlan plan = ShippingPlan.de(order.getShippingGroups());
        // Con el descuento TOTAL del pedido, como el cobro: la franquicia por bulto se mide en neto.
        return customsDutyLines.parcelsOf(lineas, carrier, canal, plan, order.getShippingCountry(),
                Math.max(0, order.getDiscountCents()), java.util.function.UnaryOperator.identity());
    }

    // ── Resolución de cada dato declarado ────────────────────────────────────────────────────────

    /**
     * Nombre declarado en inglés: el snapshot del pedido manda.
     *
     * <p>Es la descripción con la que el checkout CONTÓ los derechos. Si se transmitiera otra, la aduana
     * armaría otras líneas y el número de derechos dejaría de cuadrar con lo que se le cobró al cliente.
     */
    private String nameInEnglish(OrderItem item, ProductEntity product) {
        if (item.getDeclaredDescription() != null && !item.getDeclaredDescription().isBlank()) {
            return item.getDeclaredDescription();
        }
        if (item.getProductTitles() != null) {
            String ofOrder = item.getProductTitles().get("en");
            if (ofOrder != null && !ofOrder.isBlank()) {
                return ofOrder;
            }
        }
        if (product != null && product.getTranslations() != null) {
            Optional<String> ofProduct = product.getTranslations().stream()
                    .filter(t -> "en".equalsIgnoreCase(t.getLanguage())).map(ProductTranslationEntity::getTitle)
                    .filter(t -> t != null && !t.isBlank()).findFirst();
            if (ofProduct.isPresent()) {
                return ofProduct.get();
            }
        }
        return item.getTitleSnapshot();
    }

    /**
     * Nombre declarado en chino. No es un adorno: los <b>dos</b> transportistas lo validan y rechazan la
     * guía si falta o si no lleva ideogramas.
     *
     * <p>Por eso se exige que el texto contenga caracteres Han y se prefiere la traducción {@code zh} del
     * catálogo antes que la columna {@code product.title_zh}: esa columna quedó poblada con el título en
     * español en el catálogo actual, y mandarla haría fallar todos los envíos.
     */
    private String nameInChinese(OrderItem item, ProductEntity product) {
        if (tieneChino(item.getDeclaredDescriptionZh())) {
            return item.getDeclaredDescriptionZh();
        }
        if (tieneChino(item.getProductTitleZh())) {
            return item.getProductTitleZh();
        }
        if (product != null && product.getTranslations() != null) {
            Optional<String> deLaTraduccion = product.getTranslations().stream()
                    .filter(t -> "zh".equalsIgnoreCase(t.getLanguage())).map(ProductTranslationEntity::getTitle)
                    .filter(OrderDeclaration::tieneChino).findFirst();
            if (deLaTraduccion.isPresent()) {
                return deLaTraduccion.get();
            }
        }
        return product != null && tieneChino(product.getTitleZh()) ? product.getTitleZh() : null;
    }

    /** ¿El texto lleva algún ideograma? El mismo criterio que aplica el panel al dar un producto por listo. */
    public static boolean tieneChino(String text) {
        return CustomsDataCheck.hasIdeograms(text);
    }

    /** Peso unitario declarado en kg: el de la variante comprada si lo tiene, si no el del producto. */
    private double unitWeightKg(ProductEntity product, OrderItem item) {
        if (product == null) {
            return 0.0;
        }
        if (item.getVariantId() != null && product.getVariants() != null) {
            Optional<Integer> grams = product.getVariants().stream().filter(v -> item.getVariantId().equals(v.getId()))
                    .map(v -> v.getPackageWeightGrams() != null && v.getPackageWeightGrams() > 0
                            ? v.getPackageWeightGrams()
                            : v.getWeightGrams())
                    .filter(g -> g != null && g > 0).findFirst();
            if (grams.isPresent()) {
                return grams.get() / 1000.0;
            }
        }
        Integer ofProduct = product.getPackageWeightGrams() != null && product.getPackageWeightGrams() > 0
                ? product.getPackageWeightGrams()
                : product.getWeightGrams();
        return ofProduct != null && ofProduct > 0 ? ofProduct / 1000.0 : 0.0;
    }

    private ProductEntity productOf(OrderItem item) {
        return item.getProductId() != null ? productRepository.findById(item.getProductId()).orElse(null) : null;
    }

    /** Qué medida del paquete se está pidiendo; el producto manda sobre la variante. */
    private enum Measure {
        LARGO,
        ANCHO,
        ALTO
    }

    private static int measure(ProductEntity product, ProductVariantEntity variant, Measure which) {
        Integer ofProduct = product == null ? null : switch (which) {
            case LARGO -> product.getLengthMm();
            case ANCHO -> product.getWidthMm();
            case ALTO -> product.getHeightMm();
        };
        if (ofProduct != null && ofProduct > 0) {
            return ofProduct;
        }
        Integer ofVariant = variant == null ? null : switch (which) {
            case LARGO -> variant.getLengthMm();
            case ANCHO -> variant.getWidthMm();
            case ALTO -> variant.getHeightMm();
        };
        return ofVariant != null && ofVariant > 0 ? ofVariant : 0;
    }

    private static ProductVariantEntity variantOf(ProductEntity product, OrderItem item) {
        if (product == null || item.getVariantId() == null || product.getVariants() == null) {
            return null;
        }
        return product.getVariants().stream().filter(v -> item.getVariantId().equals(v.getId())).findFirst()
                .orElse(null);
    }

    /**
     * Va sumando lo que cae en una misma línea de declaración.
     *
     * <p>Guarda el valor en céntimos y solo divide al final: promediar unitarios sobre la marcha
     * arrastraría el redondeo de cada paso al valor declarado, que es justo lo que no puede moverse.
     */
    private static final class Accumulator {

        private final Linea template;
        private final List<Contribution> contributions = new ArrayList<>();

        private Accumulator(Linea template) {
            this.template = template;
        }

        private Accumulator sum(int quantity, long valorCents, ProductIdentifiers.Ids pid, String especificacion) {
            contributions.add(new Contribution(quantity, valorCents, pid, especificacion));
            return this;
        }

        /**
         * Cierra la línea. Si los PID distintos no caben en 2350 caracteres por campo, la fusión se parte
         * en tantas líneas como haga falta: cada trozo conserva su cantidad y su valor, así que el total
         * declarado no cambia.
         */
        private List<Linea> cierra(OrderDeclaredValue.Linea declaredOne) {
            List<List<Contribution>> chunks = new ArrayList<>();
            List<Contribution> chunk = new ArrayList<>();
            for (Contribution contribution : contributions) {
                if (!chunk.isEmpty() && !fits(chunk, contribution)) {
                    chunks.add(chunk);
                    chunk = new ArrayList<>();
                }
                chunk.add(contribution);
            }
            chunks.add(chunk);
            // Con valor declarado, el total de la línea se reparte entre los trozos por su mercancía (resto
            // mayor), de modo que partir una línea por sus PID no cambia lo que se declara.
            long[] totales = declaredOne == null
                    ? null
                    : OrderDeclaredValue.splitProportionally(declaredOne.totalCents(), chunks.stream()
                            .mapToLong(t -> t.stream().mapToLong(Contribution::valorCents).sum()).toArray());
            List<Linea> out = new ArrayList<>();
            for (int i = 0; i < chunks.size(); i++) {
                out.add(linea(chunks.get(i), totales == null ? null : totales[i]));
            }
            return out;
        }

        private static boolean fits(List<Contribution> chunk, Contribution newOne) {
            List<Contribution> withIt = new ArrayList<>(chunk);
            withIt.add(newOne);
            return ProductIdentifiers
                    .joinedLength(withIt.stream().map(a -> a.pid().mpid()).toList()) <= ProductIdentifiers.MAX_CAMPO
                    && ProductIdentifiers.joinedLength(
                            withIt.stream().map(a -> a.pid().nspid()).toList()) <= ProductIdentifiers.MAX_CAMPO
                    && ProductIdentifiers.joinedLength(
                            withIt.stream().map(a -> a.pid().spid()).toList()) <= ProductIdentifiers.MAX_CAMPO;
        }

        private Linea linea(List<Contribution> chunk, Long totalDeclaredCents) {
            int quantity = chunk.stream().mapToInt(Contribution::quantity).sum();
            long valorCents = chunk.stream().mapToLong(Contribution::valorCents).sum();
            // Con valor declarado, el unitario se redondea HACIA ARRIBA al céntimo: nunca se declara menos
            // de lo cobrado. Sin él (declaración antigua, 4PX) se conserva el promedio sin redondear.
            double unitAmount = quantity == 0
                    ? 0.0
                    : totalDeclaredCents != null
                            ? Math.ceilDiv(totalDeclaredCents, (long) quantity) / 100.0
                            : valorCents / 100.0 / quantity;
            return new Linea(template.nameEn(), template.localName(), template.tariffLine(), template.brand(),
                    template.origen(), quantity, unitAmount, template.currency(), template.unitWeightKg(),
                    template.material(), template.uso(), template.sku(), template.saleUrl(),
                    ProductIdentifiers.une(chunk.stream().map(a -> a.pid().mpid()).toList()),
                    ProductIdentifiers.une(chunk.stream().map(a -> a.pid().nspid()).toList()),
                    ProductIdentifiers.une(chunk.stream().map(a -> a.pid().spid()).toList()), template.salesUrl(),
                    template.manufacturer(), especificacionComun(chunk));
        }

        /** La especificacion solo se declara si TODAS las unidades fusionadas comparten la misma. */
        private static String especificacionComun(List<Contribution> chunk) {
            String first = chunk.get(0).especificacion();
            return chunk.stream().allMatch(a -> Objects.equals(a.especificacion(), first)) ? first : null;
        }
    }

    /** Lo que aporta un artículo a una línea fusionada: unidades, valor en céntimos y sus PID. */
    private record Contribution(int quantity, long valorCents, ProductIdentifiers.Ids pid, String especificacion) {
    }
}
