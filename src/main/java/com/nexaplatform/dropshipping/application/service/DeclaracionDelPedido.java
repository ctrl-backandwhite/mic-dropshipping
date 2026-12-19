package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.OrderItem;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.VariantOptionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.VariantValueEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.VariantValueTranslationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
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
public class DeclaracionDelPedido {

    /** Peso que se asume para un artículo cuyo producto ya no está en el catálogo. */
    private static final int PESO_DESCONOCIDO_GRAMOS = 500;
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
    public record Linea(String nombreEn, String nombreLocal, String partida, String marca, String origen, int cantidad,
            double unitario, String moneda, double pesoUnitarioKg, String material, String uso, String sku,
            String urlVenta, String mpid, String nspid, String spid, String salesUrl, String fabricante,
            String especificacion) {

        /** Linea sin fabricante ni especificacion (quien no los declara). */
        public Linea(String nombreEn, String nombreLocal, String partida, String marca, String origen, int cantidad,
                double unitario, String moneda, double pesoUnitarioKg, String material, String uso, String sku,
                String urlVenta, String mpid, String nspid, String spid, String salesUrl) {
            this(nombreEn, nombreLocal, partida, marca, origen, cantidad, unitario, moneda, pesoUnitarioKg, material,
                    uso, sku, urlVenta, mpid, nspid, spid, salesUrl, null, null);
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
    public List<Linea> lineasDeBulto(Order order, ParcelSplitter.Bin bulto) {
        return lineas(order, bulto, null);
    }

    /**
     * La declaración de UN bulto con el valor que le toca ({@link #valorDeclarado}): cada línea declara su
     * mercancía neta de descuento más, donde el transportista cobra sobre lo declarado, su parte del porte y
     * de los derechos, con el unitario redondeado hacia arriba.
     */
    public List<Linea> lineasDeBulto(Order order, ParcelSplitter.Bin bulto, ValorDeclaradoDelPedido.Bulto valor) {
        return lineas(order, bulto, valor);
    }

    /**
     * El valor declarado de cada bulto del pedido ({@link ValorDeclaradoDelPedido}): lo que paga el comprador
     * sin su impuesto, repartido por bulto y partida. Con {@code conAnadidos} falso (el transportista no
     * cobra sobre lo declarado) solo la mercancía neta de descuento.
     *
     * @param tarifasCents la tarifa de cada bulto en el mismo orden, para repartir el porte; nulo = por peso
     */
    public List<ValorDeclaradoDelPedido.Bulto> valorDeclarado(Order order, List<ParcelSplitter.Bin> bultos,
            List<Integer> tarifasCents, boolean conAnadidos) {
        List<OrderItem> items = order.getItems();
        String[] claves = new String[items.size()];
        for (int i = 0; i < claves.length; i++) {
            claves[i] = claveDeLinea(items.get(i), productoDe(items.get(i)));
        }
        List<List<ValorDeclaradoDelPedido.Unidad>> unidades = new ArrayList<>();
        for (ParcelSplitter.Bin bin : bultos) {
            unidades.add(bin.units().stream().map(
                    u -> new ValorDeclaradoDelPedido.Unidad(u.weightGrams(), u.valueCents(), claves[u.lineIndex()]))
                    .toList());
        }
        ValorDeclaradoDelPedido.Cobrados cobrados = ValorDeclaradoDelPedido.cobrados(order.getPorteCobradoCents(),
                order.getArancelCobradoCents(), order.getShippingCents(), order.getCustomsDutyCents());
        // Descuento 0: los bultos salen de unidadesDe(), cuyas unidades YA son netas. Restarlo otra vez sería un doble
        // descuento y se declararía de menos.
        return ValorDeclaradoDelPedido.reparte(new ValorDeclaradoDelPedido.Entrada(unidades, tarifasCents, 0,
                cobrados.porteCents(), cobrados.arancelCents(), conAnadidos));
    }

    /** La clave de la línea de declaración de un artículo: la misma con la que se cuentan los derechos. */
    private String claveDeLinea(OrderItem item, ProductEntity product) {
        return CustomsDutyLinesService.claveDeLineaDeDeclaracion(product != null ? product.getHsCode() : null,
                nombreEnIngles(item, product), product != null ? product.getCountryOfOrigin() : null,
                item.getProductId());
    }

    /** Fusiona los artículos (o, con bulto, solo sus unidades presentes en él) en líneas de declaración. */
    private List<Linea> lineas(Order order, ParcelSplitter.Bin bulto) {
        return lineas(order, bulto, null);
    }

    private List<Linea> lineas(Order order, ParcelSplitter.Bin bulto, ValorDeclaradoDelPedido.Bulto valor) {
        String moneda = order.getCurrency() != null && !order.getCurrency().isBlank()
                ? order.getCurrency().toUpperCase()
                : "USD";
        Map<String, Acumulador> porLinea = new LinkedHashMap<>();
        List<OrderItem> items = order.getItems();
        for (int indice = 0; indice < items.size(); indice++) {
            OrderItem item = items.get(indice);
            int cantidad = bulto == null ? Math.max(1, item.getQuantity()) : bulto.quantityOfLine(indice);
            if (cantidad <= 0) {
                continue;
            }
            ProductEntity product = productoDe(item);
            String nombreEn = nombreEnIngles(item, product);
            String partida = product != null ? product.getHsCode() : null;
            String origen = product != null ? product.getCountryOfOrigin() : null;
            IdentificadoresDeProducto.Ids pid = IdentificadoresDeProducto.de(product, varianteDe(product, item));
            porLinea.computeIfAbsent(
                    CustomsDutyLinesService.claveDeLineaDeDeclaracion(partida, nombreEn, origen, item.getProductId()),
                    clave -> new Acumulador(new Linea(nombreEn, nombreEnChino(item, product), partida,
                            MarcaDeclarada.de(product != null ? product.getBrand() : null), origen, 0, 0.0, moneda,
                            pesoUnitarioKg(product, item), product != null ? product.getCustomsMaterial() : null,
                            product != null ? product.getCustomsUsage() : null, item.getSkuSnapshot(),
                            item.getProductSourceUrl(), null, null, null, urlDeVenta(product), fabricanteDe(product),
                            null)))
                    .suma(cantidad, (long) item.getUnitPriceCents() * cantidad, pid,
                            especificacionEnIngles(product, varianteDe(product, item)));
        }
        List<Linea> out = new ArrayList<>();
        for (Map.Entry<String, Acumulador> e : porLinea.entrySet()) {
            out.addAll(e.getValue().cierra(valor == null ? null : valor.de(e.getKey())));
        }
        return out;
    }

    /**
     * El proveedor de 1688 del producto, que es quien lo fabrica (decision del dueno, 7-dic-2026). Sale del
     * proveedor enlazado y, si el producto no lo tiene, de la columna {@code brand}, que en este catalogo
     * guarda el nombre de la fabrica (ver {@link MarcaDeclarada}).
     */
    private static String fabricanteDe(ProductEntity product) {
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
    static String especificacionEnIngles(ProductEntity product, ProductVariantEntity variante) {
        if (product == null || variante == null || variante.getOptions() == null || variante.getOptions().isEmpty()
                || product.getVariantOptions() == null) {
            return null;
        }
        List<String> valores = new ArrayList<>();
        for (String crudo : variante.getOptions().values()) {
            String ingles = traduccionAlIngles(product, crudo);
            if (ingles != null) {
                valores.add(ingles);
            }
        }
        if (valores.isEmpty()) {
            return null;
        }
        String spec = String.join(" / ", valores);
        return spec.length() > MAX_ESPECIFICACION ? spec.substring(0, MAX_ESPECIFICACION) : spec;
    }

    private static String traduccionAlIngles(ProductEntity product, String valorEnChino) {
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
    private String urlDeVenta(ProductEntity product) {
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
    public List<String> huecosAduaneros(List<Linea> lineas) {
        List<String> huecos = new ArrayList<>();
        for (Linea linea : lineas) {
            String quien = linea.sku() != null ? linea.sku() : linea.nombreEn();
            for (CustomsDataCheck.CustomsField campo : CustomsDataCheck.faltantesEnLinea(linea.nombreEn(),
                    linea.nombreLocal(), linea.partida(), linea.pesoUnitarioKg(), linea.unitario())) {
                huecos.add("sin " + campo.etiqueta() + ": " + quien);
            }
        }
        return huecos;
    }

    /**
     * Las unidades físicas del pedido, una por artículo comprado, listas para repartir en bultos, con su valor NETO de
     * descuento ({@link ValorDeclaradoDelPedido#unidadesNetas}).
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
            ProductEntity product = productoDe(item);
            ProductVariantEntity variante = varianteDe(product, item);
            int pesoUnidad = product != null
                    ? ParcelAggregator.unitWeightGrams(product, variante)
                    : PESO_DESCONOCIDO_GRAMOS;
            boolean bateria = product != null && ParcelAggregator.hasBattery(product);
            // El proveedor (paquete de entrada al almacén) y la línea de declaración: con ellos el reparto
            // respeta lo que el almacén sabe hacer y junta las partidas iguales (13-dic-2026).
            String grupo = CustomsDutyLinesService.grupoDe(product);
            // La clave es la de la LÍNEA DE DECLARACIÓN del pedido (la misma que usa el checkout, con el
            // snapshot del pedido por delante): con ella se cuentan los derechos y se reparte el valor.
            String clave = claveDeLinea(item, product);
            for (int q = 0; q < Math.max(1, item.getQuantity()); q++) {
                unidades.add(new ParcelSplitter.Unit(linea, pesoUnidad, item.getUnitPriceCents(),
                        medida(product, variante, Medida.LARGO), medida(product, variante, Medida.ANCHO),
                        medida(product, variante, Medida.ALTO), bateria, grupo, clave));
            }
        }
        // NETAS: cada unidad lleva el precio menos su parte del descuento TOTAL del pedido (cupón o referido más el
        // descuento por la compra). El checkout reparte con las mismas unidades netas, y por eso el umbral de 150 EUR,
        // el tope del contrato y el tope de valor declarado miden aquí lo mismo que midió el cobro.
        return ValorDeclaradoDelPedido.unidadesNetas(unidades, order.getDiscountCents());
    }

    /**
     * Los bultos del pedido con sus partidas arancelarias, para valorar el derecho fijo.
     *
     * <p>Se cuenta con el MISMO transportista y canal que usa el reparto real: si el derecho se contase
     * sobre otro número de bultos, lo cobrado al cliente y lo liquidado en aduana dejarían de coincidir.
     */
    public List<CustomsDutyLinesService.DutyParcel> bultosArancelarios(Order order, String carrier, String canal) {
        List<CustomsDutyLinesService.Line> lineas = new ArrayList<>();
        for (OrderItem item : order.getItems()) {
            ProductEntity product = productoDe(item);
            if (product == null) {
                continue;
            }
            ProductVariantEntity variante = varianteDe(product, item);
            lineas.add(new CustomsDutyLinesService.Line(product.getId(), product.getHsCode(),
                    CustomsDutyLinesService.declaredDescriptionOf(product), product.getCountryOfOrigin(),
                    Math.max(1, item.getQuantity()), item.getUnitPriceCents(),
                    ParcelAggregator.unitWeightGrams(product, variante), medida(product, variante, Medida.LARGO),
                    medida(product, variante, Medida.ANCHO), medida(product, variante, Medida.ALTO),
                    ParcelAggregator.hasBattery(product), CustomsDutyLinesService.grupoDe(product)));
        }
        PlanDeEnvio plan = PlanDeEnvio.de(order.getShippingGroups());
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
    private String nombreEnIngles(OrderItem item, ProductEntity product) {
        if (item.getDeclaredDescription() != null && !item.getDeclaredDescription().isBlank()) {
            return item.getDeclaredDescription();
        }
        if (item.getProductTitles() != null) {
            String delPedido = item.getProductTitles().get("en");
            if (delPedido != null && !delPedido.isBlank()) {
                return delPedido;
            }
        }
        if (product != null && product.getTranslations() != null) {
            Optional<String> delProducto = product.getTranslations().stream()
                    .filter(t -> "en".equalsIgnoreCase(t.getLanguage())).map(ProductTranslationEntity::getTitle)
                    .filter(t -> t != null && !t.isBlank()).findFirst();
            if (delProducto.isPresent()) {
                return delProducto.get();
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
    private String nombreEnChino(OrderItem item, ProductEntity product) {
        if (tieneChino(item.getDeclaredDescriptionZh())) {
            return item.getDeclaredDescriptionZh();
        }
        if (tieneChino(item.getProductTitleZh())) {
            return item.getProductTitleZh();
        }
        if (product != null && product.getTranslations() != null) {
            Optional<String> deLaTraduccion = product.getTranslations().stream()
                    .filter(t -> "zh".equalsIgnoreCase(t.getLanguage())).map(ProductTranslationEntity::getTitle)
                    .filter(DeclaracionDelPedido::tieneChino).findFirst();
            if (deLaTraduccion.isPresent()) {
                return deLaTraduccion.get();
            }
        }
        return product != null && tieneChino(product.getTitleZh()) ? product.getTitleZh() : null;
    }

    /** ¿El texto lleva algún ideograma? El mismo criterio que aplica el panel al dar un producto por listo. */
    public static boolean tieneChino(String texto) {
        return CustomsDataCheck.tieneIdeogramas(texto);
    }

    /** Peso unitario declarado en kg: el de la variante comprada si lo tiene, si no el del producto. */
    private double pesoUnitarioKg(ProductEntity product, OrderItem item) {
        if (product == null) {
            return 0.0;
        }
        if (item.getVariantId() != null && product.getVariants() != null) {
            Optional<Integer> gramos = product.getVariants().stream().filter(v -> item.getVariantId().equals(v.getId()))
                    .map(v -> v.getPackageWeightGrams() != null && v.getPackageWeightGrams() > 0
                            ? v.getPackageWeightGrams()
                            : v.getWeightGrams())
                    .filter(g -> g != null && g > 0).findFirst();
            if (gramos.isPresent()) {
                return gramos.get() / 1000.0;
            }
        }
        Integer delProducto = product.getPackageWeightGrams() != null && product.getPackageWeightGrams() > 0
                ? product.getPackageWeightGrams()
                : product.getWeightGrams();
        return delProducto != null && delProducto > 0 ? delProducto / 1000.0 : 0.0;
    }

    private ProductEntity productoDe(OrderItem item) {
        return item.getProductId() != null ? productRepository.findById(item.getProductId()).orElse(null) : null;
    }

    /** Qué medida del paquete se está pidiendo; el producto manda sobre la variante. */
    private enum Medida {
        LARGO, ANCHO, ALTO
    }

    private static int medida(ProductEntity product, ProductVariantEntity variante, Medida cual) {
        Integer delProducto = product == null ? null : switch (cual) {
            case LARGO -> product.getLengthMm();
            case ANCHO -> product.getWidthMm();
            case ALTO -> product.getHeightMm();
        };
        if (delProducto != null && delProducto > 0) {
            return delProducto;
        }
        Integer deLaVariante = variante == null ? null : switch (cual) {
            case LARGO -> variante.getLengthMm();
            case ANCHO -> variante.getWidthMm();
            case ALTO -> variante.getHeightMm();
        };
        return deLaVariante != null && deLaVariante > 0 ? deLaVariante : 0;
    }

    private static ProductVariantEntity varianteDe(ProductEntity product, OrderItem item) {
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
    private static final class Acumulador {

        private final Linea plantilla;
        private final List<Aporte> aportes = new ArrayList<>();

        private Acumulador(Linea plantilla) {
            this.plantilla = plantilla;
        }

        private Acumulador suma(int cantidad, long valorCents, IdentificadoresDeProducto.Ids pid,
                String especificacion) {
            aportes.add(new Aporte(cantidad, valorCents, pid, especificacion));
            return this;
        }

        /**
         * Cierra la línea. Si los PID distintos no caben en 2350 caracteres por campo, la fusión se parte
         * en tantas líneas como haga falta: cada trozo conserva su cantidad y su valor, así que el total
         * declarado no cambia.
         */
        private List<Linea> cierra(ValorDeclaradoDelPedido.Linea declarada) {
            List<List<Aporte>> trozos = new ArrayList<>();
            List<Aporte> trozo = new ArrayList<>();
            for (Aporte aporte : aportes) {
                if (!trozo.isEmpty() && !cabe(trozo, aporte)) {
                    trozos.add(trozo);
                    trozo = new ArrayList<>();
                }
                trozo.add(aporte);
            }
            trozos.add(trozo);
            // Con valor declarado, el total de la línea se reparte entre los trozos por su mercancía (resto
            // mayor), de modo que partir una línea por sus PID no cambia lo que se declara.
            long[] totales = declarada == null
                    ? null
                    : ValorDeclaradoDelPedido.reparteProporcional(declarada.totalCents(),
                            trozos.stream().mapToLong(t -> t.stream().mapToLong(Aporte::valorCents).sum()).toArray());
            List<Linea> out = new ArrayList<>();
            for (int i = 0; i < trozos.size(); i++) {
                out.add(linea(trozos.get(i), totales == null ? null : totales[i]));
            }
            return out;
        }

        private static boolean cabe(List<Aporte> trozo, Aporte nuevo) {
            List<Aporte> con = new ArrayList<>(trozo);
            con.add(nuevo);
            return IdentificadoresDeProducto.longitudUnida(
                    con.stream().map(a -> a.pid().mpid()).toList()) <= IdentificadoresDeProducto.MAX_CAMPO
                    && IdentificadoresDeProducto.longitudUnida(
                            con.stream().map(a -> a.pid().nspid()).toList()) <= IdentificadoresDeProducto.MAX_CAMPO
                    && IdentificadoresDeProducto.longitudUnida(
                            con.stream().map(a -> a.pid().spid()).toList()) <= IdentificadoresDeProducto.MAX_CAMPO;
        }

        private Linea linea(List<Aporte> trozo, Long totalDeclaradoCents) {
            int cantidad = trozo.stream().mapToInt(Aporte::cantidad).sum();
            long valorCents = trozo.stream().mapToLong(Aporte::valorCents).sum();
            // Con valor declarado, el unitario se redondea HACIA ARRIBA al céntimo: nunca se declara menos
            // de lo cobrado. Sin él (declaración antigua, 4PX) se conserva el promedio sin redondear.
            double unitario = cantidad == 0
                    ? 0.0
                    : totalDeclaradoCents != null
                            ? Math.ceilDiv(totalDeclaradoCents, (long) cantidad) / 100.0
                            : valorCents / 100.0 / cantidad;
            return new Linea(plantilla.nombreEn(), plantilla.nombreLocal(), plantilla.partida(), plantilla.marca(),
                    plantilla.origen(), cantidad, unitario, plantilla.moneda(), plantilla.pesoUnitarioKg(),
                    plantilla.material(), plantilla.uso(), plantilla.sku(), plantilla.urlVenta(),
                    IdentificadoresDeProducto.une(trozo.stream().map(a -> a.pid().mpid()).toList()),
                    IdentificadoresDeProducto.une(trozo.stream().map(a -> a.pid().nspid()).toList()),
                    IdentificadoresDeProducto.une(trozo.stream().map(a -> a.pid().spid()).toList()),
                    plantilla.salesUrl(), plantilla.fabricante(), especificacionComun(trozo));
        }

        /** La especificacion solo se declara si TODAS las unidades fusionadas comparten la misma. */
        private static String especificacionComun(List<Aporte> trozo) {
            String primera = trozo.get(0).especificacion();
            return trozo.stream().allMatch(a -> Objects.equals(a.especificacion(), primera)) ? primera : null;
        }
    }

    /** Lo que aporta un artículo a una línea fusionada: unidades, valor en céntimos y sus PID. */
    private record Aporte(int cantidad, long valorCents, IdentificadoresDeProducto.Ids pid, String especificacion) {
    }
}
