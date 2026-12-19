package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductTranslationEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * Cuenta las <b>partidas arancelarias</b> de cada bulto — la base sobre la que se cobra el derecho
 * temporal de 3 EUR de la Unión Europea.
 *
 * <p><b>La regla, tal y como está escrita.</b> El Reglamento (UE) 2026/382 fija, del 1 de julio de 2026 al
 * 1 de julio de 2028, un derecho de 3 EUR «per item in a consignment the intrinsic value of which does not
 * exceed a total of EUR 150». Y «item» no significa «unidad» ni «producto»: el artículo 1(61) del Reglamento
 * Delegado (UE) 2015/2446 lo define como <i>«one or more goods in a consignment sharing the same tariff
 * classification, description and, if provided…, origin»</i>. La guía de la Comisión lo remata: el derecho
 * «will automatically apply <b>per declaration line</b> irrespective of the quantity (number of the
 * articles) in that declaration line».
 *
 * <p>De ahí las tres consecuencias que implementa esta clase:
 * <ol>
 *   <li><b>La cantidad no multiplica.</b> Cinco unidades de la misma referencia son UNA línea: 3 EUR.</li>
 *   <li><b>Lo que agrupa es la TERNA completa</b>, no solo la partida: clasificación, descripción y origen.
 *       Dos productos distintos que comparten subpartida <i>y</i> se declaran con la misma descripción son
 *       una sola línea —el ejemplo oficial del anorak, el cortavientos y la cazadora bajo la 6104 19, que
 *       pagan 3 EUR y no 9—; si cada uno viaja con SU descripción, son líneas distintas y pagan una cada
 *       uno, porque así es como se transmiten y así es como las cuenta la aduana.</li>
 *   <li><b>Se cuenta por envío, no por pedido.</b> Un «consignment» es lo que ampara un mismo contrato de
 *       transporte; cada bulto lleva su propia declaración. Por eso se reparte primero la mercancía en
 *       bultos con el MISMO criterio que usará el transportista ({@link ParcelSplitter}) y se cuentan las
 *       líneas dentro de cada uno. El límite de 150 EUR también se mide bulto a bulto.</li>
 * </ol>
 *
 * <p><b>Nivel de la clasificación.</b> Se agrupa por los 6 primeros dígitos (subpartida del Sistema
 * Armonizado), que es lo que se declara en el H7 —la declaración reducida de los envíos de bajo valor con
 * IOSS, que es nuestro caso—. Si algún día se declarase en H1 habría que afinar a 10 dígitos TARIC.
 *
 * <p><b>Por qué la descripción cuenta.</b> Porque la declaración que de verdad se transmite
 * ({@code declaration_info[]} de YunExpress) lleva el título del producto en cada línea: dos artículos de la
 * misma partida con títulos distintos salen como DOS líneas en la guía. Contarlos aquí como una sola dejaba
 * sin cobrar el derecho de la segunda, y esos 3 EUR los ponía el comercio al despachar.
 *
 * <p><b>Sin clasificación no se agrupa.</b> Un producto sin código HS cuenta como línea propia: se cobra de
 * más en el peor caso, nunca de menos. Agruparlo con otros sería atribuirle una clasificación que nadie ha
 * verificado, y responder de ella ante la aduana es del declarante.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomsDutyLinesService {

    /**
     * Tope de unidades que se expanden para repartir en bultos. Muy por encima de cualquier pedido real
     * (el carrito limita la cantidad por línea) y suficientemente bajo para que una cantidad inventada no
     * pueda agotar la memoria del proceso.
     */
    private static final int MAX_UNITS = 10_000;

    /**
     * De dónde sale el peso máximo por bulto: del canal y del país, no de un escalar.
     *
     * <p>Puede llegar nulo en pruebas unitarias que no tocan la tabla —igual que {@code Environment} en
     * {@link com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunExpressFulfillmentService}—,
     * y entonces se usa la configuración global. Es el mismo último recurso que aplica el resolutor, así
     * que el resultado no cambia por prescindir de él.
     */
    private final CarrierChannelLimitService channelLimits;

    /**
     * Una línea del carrito o del pedido, con lo que hace falta para clasificarla y para pesarla.
     *
     * <p>{@code description} y {@code originCountry} no son adorno: son, junto a la partida, lo que
     * distingue una línea de declaración de otra (ver {@link #classificationKey(Line)}). Van aquí y no se
     * deducen dentro del servicio para que quien construye la línea sea quien garantice que coinciden con
     * lo que se le va a transmitir al transportista.
     */
    public record Line(UUID productId, String hsCode, String description, String originCountry, int quantity,
            int unitPriceCents, int unitWeightGrams, int lengthMm, int widthMm, int heightMm, boolean withBattery,
            String grupo) {

        /** Sin grupo: para quien solo valora un producto suelto (la insignia del catálogo, las pruebas). */
        public Line(UUID productId, String hsCode, String description, String originCountry, int quantity,
                int unitPriceCents, int unitWeightGrams, int lengthMm, int widthMm, int heightMm, boolean withBattery) {
            this(productId, hsCode, description, originCountry, quantity, unitPriceCents, unitWeightGrams, lengthMm,
                    widthMm, heightMm, withBattery, null);
        }
    }

    /**
     * El grupo de un producto en el reparto: su PROVEEDOR, que es el paquete con el que la mercancía entra al
     * almacén. El almacén sabe dividir un paquete en varias guías o juntar varios enteros, no mezclarlos.
     */
    public static String grupoDe(ProductEntity product) {
        return product == null || product.getSupplier() == null || product.getSupplier().getId() == null
                ? null
                : product.getSupplier().getId().toString();
    }

    /** Un bulto ya formado: lo que declara y cuántas partidas arancelarias distintas contiene. */
    public record DutyParcel(int valueCents, int tariffLines) {
    }

    @Value("${nexadrop.yunexpress.max-parcel-weight-grams:0}")
    private int maxParcelWeightGrams;
    @Value("${nexadrop.yunexpress.max-parcel-value-cents:0}")
    private int maxParcelValueCents;
    @Value("${nexadrop.yunexpress.max-parcel-units:0}")
    private int maxParcelUnits;

    /**
     * Reparte las líneas en bultos sin saber por qué canal van a viajar: se usa el peso máximo de la
     * configuración global. Solo para llamantes que de verdad no conocen el destino ni el canal.
     */
    public List<DutyParcel> parcelsOf(List<Line> lines) {
        return parcelsOf(lines, null, null, null);
    }

    /**
     * Reparte las líneas en bultos y devuelve, por bulto, su valor y su número de partidas arancelarias.
     *
     * <p>El reparto tiene que ser el MISMO que hará el transportista, porque el derecho fijo de la UE se
     * cobra por línea de declaración <i>dentro de cada bulto</i>: contar con dos bultos lo que va a viajar
     * en tres cobra de menos, y la diferencia la pone el comercio al despachar. Por eso el peso máximo
     * sale de {@code (canal, país)} y no de un escalar: la línea de ropa admite 30 kg a España y 15 kg a
     * Dinamarca, así que el mismo carrito se parte distinto según a dónde vaya.
     *
     * <p>Si no hay nada que declarar devuelve la lista vacía: sin mercancía no hay envío ni derecho.
     *
     * @param carrier transportista dueño del canal; vacío = todavía no se sabe
     * @param channelCode canal del transportista; vacío = todavía no se sabe, se usa la configuración
     * @param countryCode país de destino (ISO-2)
     */
    public List<DutyParcel> parcelsOf(List<Line> lines, String carrier, String channelCode, String countryCode) {
        return parcelsOf(lines, carrier, channelCode, countryCode, UnaryOperator.identity());
    }

    /**
     * Igual, aplicando {@code ajusteDeBultos} al reparto por límites físicos antes de contar las partidas.
     *
     * <p>Es el gancho del tope de valor declarado ({@link RepartoPorTopeDeclarado}): el bulto que con el
     * porte y los derechos añadidos llegaría al tope del transportista se parte, y los derechos por partida
     * se cuentan sobre ESE reparto, que es el que emitirá la guía.
     */
    public List<DutyParcel> parcelsOf(List<Line> lines, String carrier, String channelCode, String countryCode,
            UnaryOperator<List<ParcelSplitter.Bin>> ajusteDeBultos) {
        return parcelsOf(lines, carrier, channelCode, null, countryCode, ajusteDeBultos);
    }

    /**
     * Igual, con el plan de envío del pedido: si es DIVIDIDO, los bultos se reparten por clase
     * ({@link RepartoPorClase}) y cada clase con el peso máximo y el divisor volumétrico de SU canal. Es el
     * mismo reparto que la emisión de guías; con plan nulo, el de siempre por {@code channelCode}.
     */
    public List<DutyParcel> parcelsOf(List<Line> lines, String carrier, String channelCode, PlanDeEnvio plan,
            String countryCode, UnaryOperator<List<ParcelSplitter.Bin>> ajusteDeBultos) {
        return parcelsOf(lines, carrier, channelCode, plan, countryCode, 0, ajusteDeBultos);
    }

    /**
     * Igual, con el descuento TOTAL del pedido (cupón o referido más el descuento por la compra): los bultos llevan el
     * valor NETO, que es el que mide la franquicia de 150 EUR por bulto del derecho fijo.
     */
    public List<DutyParcel> parcelsOf(List<Line> lines, String carrier, String channelCode, String countryCode,
            int descuentoCents) {
        return parcelsOf(lines, carrier, channelCode, null, countryCode, descuentoCents, UnaryOperator.identity());
    }

    /**
     * La versión completa: con plan de envío, descuento total del pedido y gancho del reparto.
     *
     * <p><b>Los valores son NETOS.</b> El derecho fijo de la UE no se aplica a un bulto que supera la franquicia, y esa
     * franquicia se mide sobre lo que el comprador paga por la mercancía: con diez relojes de 15,50 y 5 de subvención
     * cada uno, el bruto (155) pasaba de 150 y la partida no se contaba, cuando el neto (110) no pasa. El descuento se
     * prorratea entre las unidades ({@link ValorDeclaradoDelPedido#unidadesNetas}) ANTES de repartir, así los límites de
     * valor del canal y los topes de {@code RepartoPorTopeDeclarado} también miran el neto. Lo que no se expande por el
     * tope de unidades recibe su parte proporcional del descuento.
     *
     * @param descuentoCents descuento total a prorratear; 0 = precios de lista
     */
    public List<DutyParcel> parcelsOf(List<Line> lines, String carrier, String channelCode, PlanDeEnvio plan,
            String countryCode, int descuentoCents, UnaryOperator<List<ParcelSplitter.Bin>> ajusteDeBultos) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<ParcelSplitter.Unit> units = new ArrayList<>();
        int[] sinExpandir = new int[lines.size()];
        int restantes = MAX_UNITS;
        for (int i = 0; i < lines.size() && restantes > 0; i++) {
            Line l = lines.get(i);
            int weight = l.unitWeightGrams() > 0 ? l.unitWeightGrams() : 500;
            // La cantidad se acota ANTES de expandirla: repartir en bultos exige una unidad en memoria por
            // artículo, así que un "quantity" disparatado (el carrito ya lo rechaza, pero este cálculo no
            // puede ser quien reviente) se convertía en un OutOfMemoryError, es decir, en tirar el checkout
            // entero con una sola petición.
            int cantidad = Math.min(Math.max(1, l.quantity()), restantes);
            sinExpandir[i] = Math.max(1, l.quantity()) - cantidad;
            restantes -= cantidad;
            for (int q = 0; q < cantidad; q++) {
                units.add(new ParcelSplitter.Unit(i, weight, l.unitPriceCents(), l.lengthMm(), l.widthMm(),
                        l.heightMm(), l.withBattery(), l.grupo(), classificationKey(l)));
            }
        }
        // El descuento se reparte entre lo expandido y lo que no se expande en proporción a su valor de lista.
        long brutoExpandido = units.stream().mapToLong(ParcelSplitter.Unit::valueCents).sum();
        long brutoRestante = 0;
        for (int i = 0; i < lines.size(); i++) {
            brutoRestante += (long) sinExpandir[i] * Math.max(0, lines.get(i).unitPriceCents());
        }
        long brutoTotal = brutoExpandido + brutoRestante;
        long descuentoTotal = Math.min(Math.max(0, descuentoCents), brutoTotal);
        long descuentoExpandido = brutoTotal == 0 ? 0 : descuentoTotal * brutoExpandido / brutoTotal;
        long descuentoRestante = descuentoTotal - descuentoExpandido;
        units = ValorDeclaradoDelPedido.unidadesNetas(units, (int) descuentoExpandido);
        ParcelSplitter.Limits limites = limitesDe(carrier, plan != null ? plan.canalGeneral() : channelCode,
                countryCode);
        int maxPeso = limites.maxWeightGrams();
        List<ParcelSplitter.Bin> bins = ajusteDeBultos.apply(plan == null
                ? ParcelSplitter.split(units, limites)
                : RepartoPorClase.reparte(units, limites, limitesDe(carrier, plan.canalBateria(), countryCode)));

        List<DutyParcel> parcels = new ArrayList<>(bins.size());
        for (ParcelSplitter.Bin bin : bins) {
            parcels.add(new DutyParcel(bin.valueCents(), tariffLinesIn(bin, lines)));
        }
        // Lo que no se expandió por el tope sigue pesando: va en bultos llenos de esa línea, cada uno con su
        // partida. Sin esto, un pedido de más de 10.000 unidades declaraba menos bultos de los que viajan y
        // el derecho cobrado se quedaba corto (la cotización ya los cuenta).
        // Se para al pasar el tope de bultos por pedido: por encima la cotización ya no se hace y el pedido no se
        // puede comprar, así que contar más bultos solo serviría para llenar la memoria.
        int tope = FulfillmentRouter.MAX_BULTOS_POR_PEDIDO + 1;
        for (int i = 0; i < lines.size() && maxPeso > 0 && parcels.size() < tope; i++) {
            Line l = lines.get(i);
            int peso = l.unitWeightGrams() > 0 ? l.unitWeightGrams() : 500;
            int porBulto = Math.max(1, maxPeso / peso);
            for (int quedan = sinExpandir[i]; quedan > 0 && parcels.size() < tope; quedan -= porBulto) {
                int enEste = Math.min(quedan, porBulto);
                long bruto = (long) enEste * Math.max(0, l.unitPriceCents());
                long descontado = brutoRestante == 0 ? 0 : descuentoRestante * bruto / brutoRestante;
                parcels.add(new DutyParcel((int) (bruto - descontado), 1));
            }
        }
        if (log.isDebugEnabled()) {
            // Por qué un pedido paga las líneas que paga: es la cuenta que acaba en la factura del
            // cliente, y sin verla desglosada solo se puede especular sobre ella.
            for (int b = 0; b < bins.size(); b++) {
                Set<String> claves = new LinkedHashSet<>();
                for (int i = 0; i < lines.size(); i++) {
                    if (bins.get(b).quantityOfLine(i) > 0) {
                        claves.add(classificationKey(lines.get(i)));
                    }
                }
                log.debug("Bulto {}/{}: {} unidades, {} línea(s) de declaración -> {}", b + 1, bins.size(),
                        bins.get(b).units().size(), claves.size(), claves);
            }
        }
        return parcels;
    }

    /**
     * Los límites de reparto de ese canal en ese destino —peso máximo y divisor volumétrico—, con la
     * configuración global como último recurso (canal sin sembrar, o resolutor ausente en pruebas unitarias).
     *
     * <p>El divisor solo se aplica si el canal está SEMBRADO: el escalar global (6000) es un valor de reserva que
     * no describe a ninguna línea contratada, y partir con él por un canal que nadie ha medido cambiaría los
     * bultos de pedidos que hoy salen bien (el {@code BPA} del sandbox no lo aplica).
     */
    private ParcelSplitter.Limits limitesDe(String carrier, String channelCode, String countryCode) {
        if (channelLimits == null) {
            return new ParcelSplitter.Limits(maxParcelWeightGrams, maxParcelValueCents, maxParcelUnits);
        }
        ChannelLimit limite = channelLimits.resolve(carrier, channelCode, countryCode);
        return new ParcelSplitter.Limits(limite.maxWeightGrams(), maxParcelValueCents, maxParcelUnits)
                .conDivisor(limite.divisorDeReparto());
    }

    /** Partidas distintas dentro de un bulto: las clasificaciones que de verdad viajan en ÉL, no en el pedido. */
    private static int tariffLinesIn(ParcelSplitter.Bin bin, List<Line> lines) {
        Set<String> claves = new LinkedHashSet<>();
        for (int i = 0; i < lines.size(); i++) {
            if (bin.quantityOfLine(i) <= 0) {
                continue;
            }
            claves.add(classificationKey(lines.get(i)));
        }
        return claves.size();
    }

    /**
     * Clave por la que se agrupan dos mercancías en la misma línea de declaración: subpartida del SA +
     * descripción + país de origen, que es <b>exactamente</b> la terna del art. 1(61) del Reglamento
     * Delegado (UE) 2015/2446 y, sobre todo, la terna con la que el transportista arma cada línea de
     * {@code declaration_info[]}.
     *
     * <p>Antes se agrupaba solo por la subpartida. Dos productos con la misma partida y distinta
     * descripción salían como UNA línea aquí y como DOS en la declaración transmitida: el derecho de esa
     * segunda línea no se le cobraba a nadie y lo acababa poniendo el comercio al despachar.
     *
     * <p>Sin código HS la clave es el propio producto (no se agrupa con nadie). Y si NO hay descripción no
     * se separa por ella: sin dato no hay nada que permita afirmar que dos mercancías de la misma partida
     * se declaran por separado, y inventarse la separación cobraría 3 EUR de más al cliente. En el flujo
     * real la descripción siempre existe —el transportista rechaza la guía sin {@code EName}—, así que esa
     * rama solo cubre catálogo incompleto.
     */
    private static String classificationKey(Line line) {
        return claveDeLineaDeDeclaracion(line.hsCode(), line.description(), line.originCountry(), line.productId());
    }

    /**
     * La clave por la que se agrupan dos mercancías en una línea de declaración, para TODO el sistema.
     *
     * <p>Vive aquí, en un solo sitio, porque se usa en los dos extremos del mismo hecho: aquí para CONTAR
     * cuántos derechos se le cobran al cliente, y en el adaptador del transportista para EMITIR las líneas
     * de {@code declaration_info[]}. Estaba escrita dos veces —con el mismo normalizador copiado— y los
     * dos javadoc prometían que era la misma terna. No lo era: sin código HS, el cobro separaba por
     * producto y la guía agrupaba por descripción y origen, así que dos artículos sin partida con la misma
     * descripción se cobraban como dos derechos y se declaraban como uno.
     */
    public static String claveDeLineaDeDeclaracion(String hsCode, String descripcion, String origen, UUID productId) {
        String hs = hsCode == null ? "" : hsCode.replaceAll("[^0-9]", "");
        if (hs.length() < 6) {
            return "SIN-HS:" + productId;
        }
        return hs.substring(0, 6) + "|" + normalize(descripcion) + "|" + normalize(origen);
    }

    /**
     * Deja el texto comparable: sin espacios de sobra y sin distinguir mayúsculas. Un «Cotton T-Shirt» y un
     * «cotton  t-shirt» son la misma mercancía descrita por dos personas distintas, y cobrar dos derechos
     * por una diferencia de tecleo sería cobrar de más.
     */
    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
    }

    /**
     * Descripción con la que el producto viajará en la declaración: su título en inglés, que es el
     * {@code EName} que se le transmite al transportista.
     *
     * <p>Vive aquí, y no en cada llamante, porque la vista previa del checkout, el pedido y el despacho
     * TIENEN que contar las mismas líneas: si uno resolviera el título de otra forma, el cliente vería un
     * importe y se le cobraría otro. Todos leen el mismo producto, así que todos obtienen el mismo texto.
     */
    public static String declaredDescriptionOf(ProductEntity product) {
        if (product == null || product.getTranslations() == null) {
            return null;
        }
        return product.getTranslations().stream().filter(t -> "en".equalsIgnoreCase(t.getLanguage()))
                .map(ProductTranslationEntity::getTitle).filter(t -> t != null && !t.isBlank()).findFirst()
                .orElse(null);
    }
}
