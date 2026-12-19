package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductVariantEntity;

/**
 * Arma el bulto que se manda a cotizar a partir de las líneas del carrito o del pedido: peso, medidas
 * y presencia de batería.
 *
 * <p>Existe para que la <b>vista previa del checkout</b> ({@link ShippingQuoteService}) y el <b>cobro</b>
 * ({@code OrderUseCaseImpl}) construyan el bulto EXACTAMENTE igual. Si divergen, el cliente ve un importe
 * de envío y se le cobra otro.
 *
 * <p>Medidas: se toman las del PRODUCTO, que son las del paquete (sembradas desde
 * {@code category_customs_profile}); las de la variante describen el artículo, no el embalaje, y solo se
 * usan si el producto no las trae. Al apilar varias unidades se conserva el mayor largo y el mayor ancho
 * y se suman las alturas, que es la aproximación conservadora habitual para un bulto único.
 */
public final class ParcelAggregator {

    /** Peso por unidad cuando ni la variante ni el producto lo traen (no debería ocurrir: el catálogo lo exige). */
    private static final int FALLBACK_WEIGHT_GRAMS = 500;
    /** Tope de artículos que se expanden para repartir: el mismo que usa la aduana (CustomsDutyLinesService). */
    private static final int MAX_UNIDADES = 10_000;

    private int weightGrams;
    private int maxLengthMm;
    private int maxWidthMm;
    private int totalHeightMm;
    private boolean withBattery;
    /** Cada artículo por separado, con su proveedor y su partida: lo que necesita el reparto en bultos. */
    private final java.util.List<ParcelSplitter.Unit> unidades = new java.util.ArrayList<>();

    /** Añade {@code quantity} unidades de un producto (con su variante, si la hay) al bulto. */
    public void add(ProductEntity product, ProductVariantEntity variant, int quantity) {
        add(product, variant, quantity, 0);
    }

    /** Igual, con el valor declarado de cada unidad (céntimos USD): el reparto también parte por valor. */
    public void add(ProductEntity product, ProductVariantEntity variant, int quantity, int unitValueCents) {
        int qty = Math.max(1, quantity);
        weightGrams = Math.addExact(weightGrams, Math.multiplyExact(unitWeightGrams(product, variant), qty));

        int length = dimension(product.getLengthMm(), variant != null ? variant.getLengthMm() : null);
        int width = dimension(product.getWidthMm(), variant != null ? variant.getWidthMm() : null);
        int height = dimension(product.getHeightMm(), variant != null ? variant.getHeightMm() : null);
        if (length > 0 && width > 0 && height > 0) {
            maxLengthMm = Math.max(maxLengthMm, length);
            maxWidthMm = Math.max(maxWidthMm, width);
            totalHeightMm = Math.addExact(totalHeightMm, Math.multiplyExact(height, qty));
        }
        if (hasBattery(product)) {
            withBattery = true;
        }
        int peso = unitWeightGrams(product, variant);
        String grupo = CustomsDutyLinesService.grupoDe(product);
        String clave = CustomsDutyLinesService.claveDeLineaDeDeclaracion(product.getHsCode(),
                CustomsDutyLinesService.declaredDescriptionOf(product), product.getCountryOfOrigin(), product.getId());
        boolean bateria = hasBattery(product);
        for (int q = 0; q < Math.min(qty, MAX_UNIDADES - unidades.size()); q++) {
            unidades.add(new ParcelSplitter.Unit(0, peso, Math.max(0, unitValueCents), length, width, height, bateria,
                    grupo, clave));
        }
    }

    /**
     * Añade {@code quantity} unidades de una línea cuyo producto no se pudo resolver. Se cuenta con el
     * peso por defecto en vez de ignorarla: dejarla fuera cotizaría el envío casi gratis.
     */
    public void addUnknown(int quantity) {
        weightGrams = Math.addExact(weightGrams, Math.multiplyExact(FALLBACK_WEIGHT_GRAMS, Math.max(1, quantity)));
        for (int q = 0; q < Math.min(Math.max(1, quantity), MAX_UNIDADES - unidades.size()); q++) {
            unidades.add(new ParcelSplitter.Unit(0, FALLBACK_WEIGHT_GRAMS, 0, 0, 0, 0, false));
        }
    }

    /**
     * El carrito repartido en bultos de {@code maxPesoGramos} como máximo (13-dic-2026): cada bulto es una guía
     * y se cotiza por separado. Es el MISMO reparto que hace la aduana y la emisión de guías (ParcelSplitter,
     * respetando el proveedor y juntando partidas). Sin tope, un solo bulto, como {@link #build()}.
     */
    public java.util.List<ParcelSpec> bultos(int maxPesoGramos) {
        return bultos(maxPesoGramos, 0);
    }

    /** Igual, partiendo también por el valor declarado máximo por bulto (0 = sin tope de valor). */
    public java.util.List<ParcelSpec> bultos(int maxPesoGramos, int maxValorCentimos) {
        return bultos(new Topes(maxPesoGramos, maxValorCentimos, 0));
    }

    /**
     * Los topes por bulto con que se reparte para COTIZAR.
     *
     * @param maxPesoGramos       peso máximo por bulto; 0 = sin tope
     * @param maxValorCentimos    valor declarado máximo por bulto; 0 = sin tope
     * @param divisorVolumetrico  divisor del peso volumétrico (mm³/g); 0 = el reparto solo mira el peso real. La
     *                            cotización usa el MÁS restrictivo de las líneas contratadas
     *                            ({@code nexadrop.envio.divisor-volumetrico-por-bulto}, 8000)
     */
    public record Topes(int maxPesoGramos, int maxValorCentimos, int divisorVolumetrico) {

        ParcelSplitter.Limits limites() {
            return new ParcelSplitter.Limits(maxPesoGramos, maxValorCentimos, 0).conDivisor(divisorVolumetrico);
        }
    }

    /** Los bultos de la cotización con esos topes: el reparto JUNTO, sin separar por clase. */
    public java.util.List<ParcelSpec> bultos(Topes topes) {
        int maxPesoGramos = topes.maxPesoGramos();
        if (unidades.isEmpty() || maxPesoGramos <= 0) {
            return java.util.List.of(build());
        }
        java.util.List<ParcelSpec> bultos = new java.util.ArrayList<>(
                ParcelSplitter.split(unidades, topes.limites()).stream().map(ParcelSplitter.Bin::spec).toList());
        // Pasado el tope de artículos expandidos, el peso que queda va en bultos llenos: los bultos tienen que
        // sumar SIEMPRE el peso del carrito, o se cotizaría (y cobraría) menos envío del que se paga.
        int expandido = unidades.stream().mapToInt(ParcelSplitter.Unit::weightGrams).sum();
        // Se para en cuanto se pasa del tope de bultos: por encima la cotización ya no se hace, y un peso
        // disparatado no puede convertirse en cientos de miles de bultos en memoria.
        for (int resto = weightGrams - expandido; resto > 0
                && bultos.size() <= FulfillmentRouter.MAX_BULTOS_POR_PEDIDO; resto -= maxPesoGramos) {
            bultos.add(new ParcelSpec(Math.min(resto, maxPesoGramos), 0, 0, 0, withBattery));
        }
        return bultos;
    }

    /**
     * ¿Mezcla el carrito mercancía con batería y sin ella? Solo entonces cabe un plan DIVIDIDO. Con más
     * artículos de los que se expanden no se ofrece: el reparto por clase trabaja sobre las unidades
     * expandidas y el resto sin expandir no tiene clase conocida.
     */
    public boolean hayMezcla() {
        return unidades.size() < MAX_UNIDADES && RepartoPorClase.hayMezcla(unidades);
    }

    /**
     * ¿Se puede ofrecer el envío DIVIDIDO por clase? Hace falta que el carrito mezcle las dos clases y que el reparto no
     * deje un pedido de almacén {@code mixto} ({@link RepartoPorClase#dejaPedidoMixto}): decisión del titular, 19-dic-2026.
     */
    public boolean admiteDivision(Topes topes) {
        return hayMezcla() && !RepartoPorClase.dejaPedidoMixto(unidades, topes.limites(), topes.limites());
    }

    /** Los bultos del plan dividido, ya separados por clase (la general, primero). */
    public record PorClase(java.util.List<ParcelSpec> generales, java.util.List<ParcelSpec> baterias) {

        /** Reparte una lista de bultos ya formados por clase: con batería o sin ella, conservando el orden. */
        public static PorClase de(java.util.List<ParcelSpec> bultos) {
            java.util.List<ParcelSpec> generales = new java.util.ArrayList<>();
            java.util.List<ParcelSpec> baterias = new java.util.ArrayList<>();
            for (ParcelSpec b : bultos) {
                (b.withBattery() ? baterias : generales).add(b);
            }
            return new PorClase(generales, baterias);
        }

        /** Todos los bultos, en el orden en que se emiten: primero los generales. */
        public java.util.List<ParcelSpec> todos() {
            java.util.List<ParcelSpec> todos = new java.util.ArrayList<>(generales);
            todos.addAll(baterias);
            return todos;
        }
    }

    /**
     * Los bultos del plan DIVIDIDO: cada clase repartida por separado con los mismos topes. Es el reparto
     * ({@link RepartoPorClase}) que usan también la aduana y la emisión.
     */
    public PorClase bultosPorClase(Topes topes) {
        java.util.List<ParcelSpec> generales = new java.util.ArrayList<>();
        java.util.List<ParcelSpec> baterias = new java.util.ArrayList<>();
        for (ParcelSplitter.Bin bin : RepartoPorClase.reparte(unidades, topes.limites(), topes.limites())) {
            (bin.spec().withBattery() ? baterias : generales).add(bin.spec());
        }
        return new PorClase(generales, baterias);
    }

    /** El bulto agregado, listo para {@code FulfillmentProvider.quote}. */
    public ParcelSpec build() {
        return new ParcelSpec(Math.max(1, weightGrams), maxLengthMm, maxWidthMm, totalHeightMm, withBattery);
    }

    /**
     * Peso a facturar por unidad. El orden de preferencia es lo importante y va de lo más concreto a lo
     * más general: peso del PAQUETE de la variante (lo que de verdad se factura), su peso neto, los dos
     * equivalentes del producto y, si nada de eso hay, la variante más pesada del catálogo.
     */
    public static int unitWeightGrams(ProductEntity product, ProductVariantEntity variant) {
        int fromVariant = variant == null
                ? 0
                : firstPositive(variant.getPackageWeightGrams(), variant.getWeightGrams());
        if (fromVariant > 0) {
            return fromVariant;
        }
        int fromProduct = firstPositive(product.getPackageWeightGrams(), product.getWeightGrams());
        if (fromProduct > 0) {
            return fromProduct;
        }
        // El peso del catálogo vive en las VARIANTES (la báscula es por SKU), no a nivel producto. Si aún
        // no hay variante elegida —vista previa del envío antes de escoger color/talla— se toma la más
        // pesada en vez del valor por defecto: es el dato real del producto y no infravalora el flete.
        int heaviestVariant = heaviestVariantGrams(product);
        return heaviestVariant > 0 ? heaviestVariant : FALLBACK_WEIGHT_GRAMS;
    }

    /** Peso de la variante más pesada del producto, o 0 si ninguna lo tiene medido. */
    private static int heaviestVariantGrams(ProductEntity product) {
        if (product.getVariants() == null) {
            return 0;
        }
        int heaviest = 0;
        for (ProductVariantEntity v : product.getVariants()) {
            heaviest = Math.max(heaviest, firstPositive(v.getPackageWeightGrams(), v.getWeightGrams()));
        }
        return heaviest;
    }

    /**
     * El primero de los dos valores que sea estrictamente positivo, o 0 si ninguno lo es. Un 0 o un nulo
     * significan "sin medir": las medidas y pesos del catálogo se siembran a cero cuando faltan.
     */
    private static int firstPositive(Integer preferred, Integer fallback) {
        if (preferred != null && preferred > 0) {
            return preferred;
        }
        return fallback != null && fallback > 0 ? fallback : 0;
    }

    /**
     * ¿Hay que tratar al producto como con batería? Determina el {@code PackageType} de YunExpress
     * (0 普货 / 1 带电) y qué líneas pueden llevarlo.
     *
     * <p>Solo {@code NONE} explícito afirma que NO la lleva. Un tipo nulo o vacío es «desconocido» y se
     * trata como con batería: lo contrario lo ofrecía por las líneas 普货, que no aceptan ninguna, con
     * un producto que quizá sí la llevaba. El transportista lo rechaza en su almacén con el pedido cobrado.
     */
    public static boolean hasBattery(ProductEntity product) {
        String type = product.getBatteryType();
        return type == null || type.isBlank() || !"NONE".equalsIgnoreCase(type.trim());
    }

    /** Medida del embalaje: manda la del producto (es la del paquete) y la variante solo suple. */
    public static int dimension(Integer productValue, Integer variantValue) {
        return firstPositive(productValue, variantValue);
    }
}
