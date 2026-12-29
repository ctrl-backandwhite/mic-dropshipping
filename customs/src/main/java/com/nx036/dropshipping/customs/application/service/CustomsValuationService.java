package com.nx036.dropshipping.customs.application.service;

import com.nx036.dropshipping.common.infrastructure.cache.CacheNames;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.domain.enums.OverThresholdPolicy;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.customs.infrastructure.persistence.entity.CountryCustomsRuleEntity;
import com.nx036.dropshipping.customs.infrastructure.persistence.repository.CountryCustomsRuleRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;

/**
 * Valoración aduanera del pedido según la regla del país de destino ({@code country_customs_rule}).
 *
 * <p>Resuelve las tres cosas que hacen que un envío DDP cuadre entre lo que se cobra al cliente y lo que
 * el transportista repercute después:
 *
 * <ol>
 *   <li><b>Valor declarado</b> = valor INTRÍNSECO de los bienes, es decir lo que el cliente paga por el
 *       producto (subtotal − descuento), NO el coste de compra al proveedor. Declarar el coste haría que el
 *       transportista liquidara menos impuesto del cobrado (diferencia retenida que no corresponde) además
 *       de ser infradeclaración en aduana.</li>
 *   <li><b>Umbral de minimis</b> por país (150 EUR en la UE vía IOSS, 135 GBP en UK, 3.000 NOK en Noruega,
 *       1.000 AUD en Australia...). Por encima, el régimen simplificado no aplica: despacho formal y
 *       aranceles. La política por país decide si se recarga, se absorbe o se bloquea el pedido.</li>
 *   <li><b>Handling fee del DDP</b>: el recargo del transportista por adelantar el impuesto (fijo por
 *       paquete + porcentaje sobre el impuesto). Sin esto en el precio, cada pedido come margen en
 *       silencio hasta que se concilia la factura mensual.</li>
 * </ol>
 *
 * <p><b>Base imponible:</b> el handling fee NO entra en la base del IVA. El impuesto se calcula sobre
 * (subtotal − descuento + envío) y el recargo se suma después al envío; así se evita la circularidad
 * (recargo que depende del impuesto que dependería del recargo) y se refleja que el transportista liquida
 * el impuesto sobre el valor declarado, no sobre su propia comisión.
 *
 * <p>Sin fila para el país el resultado es neutro: DDP, sin umbral evaluado y sin recargos. Es decir, el
 * comportamiento previo a esta funcionalidad — nunca encarece un destino por falta de configuración.
 *
 * <h2>Qué se está cobrando de verdad hoy (medido el 19-ago-2026)</h2>
 *
 * <p>El código de esta clase cubre los tres cargos, pero <b>los datos de la tabla no los activan todos</b>.
 * Esto es el estado real, no el diseño, y conviene leerlo antes de tocar cualquier tarifa. Son 86 países
 * activos, todos en {@link TaxMode#DDP}, repartidos en dos grupos que se comportan de forma distinta:
 *
 * <ul>
 *   <li><b>52 con franquicia real y política {@code BLOCK}</b> — la UE-27, GB, CH, NO, CA, AU, NZ, MX, BR,
 *       AR, CL, CO, PE, UY, EC, DO, IL, TR y el Golfo. Por encima de su umbral <b>no se vende</b>, y hay
 *       tres motivos que apuntan al mismo sitio: por encima de 150 EUR la UE exige despacho formal con
 *       arancel; el canal contratado a YunExpress no acepta bultos de 150 EUR / 155 USD o más (así está
 *       cargado en {@code carrier_max_amount} en esos 27 países), de modo que por encima no se podría
 *       prepagar el IVA y el envío dejaría de ser DDP. Por debajo del umbral sí se cobra el derecho por
 *       partida de la UE (3 EUR por línea de
 *       declaración y bulto).</li>
 *   <li><b>2 sin franquicia y política {@code BLOCK}</b> — US y PR. Estados Unidos suspendió la suya de
 *       800 USD (indefinida y para todos los orígenes desde el 24-jun-2026; de ley el 1-jul-2027), y Puerto
 *       Rico es su mismo territorio aduanero. Van marcados con {@code de_minimis_applies = false}, así que
 *       cualquier importe cuenta como superado y el pedido se rechaza antes de cobrar (v153).</li>
 *   <li><b>32 con franquicia 0 y política {@code SURCHARGE}</b> — AD AL BA BB BO BS BZ CR FJ GT GY HN HT
 *       IS JM LB MD ME MK NI OM PA PG PY RS SM SR SV TT UA VE XK. Aquí sigue el hueco: ver abajo.</li>
 * </ul>
 *
 * <p><b>Hueco 1: el arancel <i>ad valorem</i> no se cobra en ningún destino.</b> No es que falte el
 * cálculo —está en {@code valuate}, {@code percentOf(intrinsic, dutyRateBps)}—, es que ninguna combinación
 * de datos llega a ejecutarlo. En los 52 de {@code BLOCK} porque el pedido se rechaza antes de superar la
 * franquicia; en los 32 de {@code SURCHARGE} porque {@link #exceedsDeMinimis} exige un umbral mayor que
 * cero y el suyo es cero, así que nunca se consideran «por encima». Y aunque se ejecutara, cobraría cero:
 * {@code duty_rate_bps} está a 0 en los 86 países. El destino más expuesto <b>era EE. UU.</b> (con Puerto
 * Rico): franquicia 0, {@code SURCHARGE} y {@code carrier_prepays_vat = false}, es decir, ni arancel ni IVA
 * prepagado, justo donde se había eliminado la franquicia. Cerrado en la v153 pasándolos a {@code BLOCK}.
 *
 * <p><b>Hueco 2: la comisión del transportista por prepagar el IVA se absorbe en el margen.</b>
 * {@code vat_prepay_percent_bps} está a 0 en los 86 países, y es el campo que la repercutiría. YunExpress
 * cobra el <b>2 % del valor declarado</b> por prepagar el IVA. Decisión del dueño el 19-ago-2026:
 * <b>se absorbe a sabiendas</b>, igual que se hizo con el 2 % de YunExpress. Queda escrito aquí para que no aparezca como una sorpresa al conciliar la factura: no
 * es un olvido, es una decisión, y el campo está listo para el día en que se quiera repercutir.
 *
 * <p><b>El transportista cotiza solo transporte.</b> Su cotización devuelve el impuesto y el arancel a
 * nulo, y sigue igual aunque se le pase un número de IOSS. El impuesto y el arancel del destino los
 * pone esta clase; el porte, el transportista. Si algún día
 * eso cambia, se cobraría dos veces.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomsValuationService {

    private final CountryCustomsRuleRepository repository;
    private final CurrencyRateService currencyService;

    /**
     * Resultado de valorar un pedido para su despacho en aduana.
     *
     * @param countryCode         país de destino (ISO-2)
     * @param taxMode             DDP (impuestos incluidos) o DDU (los paga el destinatario)
     * @param intrinsicValueCents valor de los bienes que paga el cliente, céntimos USD — lo que se declara
     * @param deMinimisExceeded   true si supera el umbral del régimen simplificado del país
     * @param policy              qué hacer al superar el umbral
     * @param handlingFeeCents    recargo total del despacho a sumar al envío, céntimos USD
     * @param blocked             true si la política del país impide vender ese pedido a ese destino
     * @param deMinimisLabel      el límite que bloquea, ya formateado ("150 EUR"); "" si no hay
     * @param carrierPrepaysVat   true si el transportista liquida el IVA del destino con SU número fiscal
     * @param vatPrepayServiceCode servicio adicional que hay que pedirle para ello, o {@code null} si el
     *                             canal ya va DDP por contrato y no hay que pedirle nada
     */
    public record CustomsValuation(String countryCode, TaxMode taxMode, int intrinsicValueCents,
            boolean deMinimisExceeded, OverThresholdPolicy policy, int handlingFeeCents, boolean blocked,
            String deMinimisLabel, boolean carrierPrepaysVat, String vatPrepayServiceCode) {

        /**
         * Valoración sin servicio de prepago que pedir.
         *
         * <p>Es lo que corresponde a la inmensa mayoría de los destinos —los que no tienen prepago— y a
         * los que lo tienen por contrato del canal, donde el transportista liquida sin que haya que
         * pedirle nada. Mantiene además funcionando lo escrito cuando el código del servicio salía de la
         * configuración global y no de la fila del país.
         */
        public CustomsValuation(String countryCode, TaxMode taxMode, int intrinsicValueCents, boolean deMinimisExceeded,
                OverThresholdPolicy policy, int handlingFeeCents, boolean blocked, String deMinimisLabel,
                boolean carrierPrepaysVat) {
            this(countryCode, taxMode, intrinsicValueCents, deMinimisExceeded, policy, handlingFeeCents, blocked,
                    deMinimisLabel, carrierPrepaysVat, null);
        }

        /** La misma valoración, sin dejar comprar. */
        public CustomsValuation asBlocked() {
            return new CustomsValuation(countryCode, taxMode, intrinsicValueCents, deMinimisExceeded, policy,
                    handlingFeeCents, true, deMinimisLabel, carrierPrepaysVat, vatPrepayServiceCode);
        }

        /** Valor a declarar en aduana (céntimos USD). Hoy coincide con el valor intrínseco de los bienes. */
        public int declaredValueCents() {
            return intrinsicValueCents;
        }
    }

    /** Valoración neutra: sin regla configurada para el país no se altera nada del cálculo actual. */
    private static CustomsValuation neutral(String countryCode, int intrinsicValueCents, TaxMode effectiveRegime,
            String carrierCap) {
        // Sin regla el modo era siempre DDP. Sigue siéndolo salvo que el transportista imponga el suyo:
        // un destino sin regla que sale por quien no recauda es DDU, y decir DDP sería mentirle al comprador.
        TaxMode mode = effectiveRegime != null ? effectiveRegime : TaxMode.DDP;
        // Un país sin regla de aduana puede tener igualmente un tope del transportista: Sudáfrica o Rusia
        // por 4PX. Sin esto, «sin regla» significaba «sin límite».
        boolean rejected = carrierCap != null;
        return new CustomsValuation(countryCode, mode, intrinsicValueCents, false, OverThresholdPolicy.SURCHARGE, 0,
                rejected, rejected ? carrierCap : "", false, null);
    }

    /**
     * Valora el pedido para el país de destino.
     *
     * @param countryCode         país de destino (ISO-2)
     * @param intrinsicValueCents valor de los bienes que paga el cliente (subtotal − descuento), céntimos USD
     * @param taxCents            impuesto ya calculado sobre la base imponible, céntimos USD
     * @param parcels             los bultos que se van a declarar, con sus partidas arancelarias. Cada bulto
     *                            es un envío a efectos de aduana: el derecho se cobra por sus líneas y el
     *                            umbral de franquicia se mide sobre SU valor, no sobre el del pedido entero
     *                            (ver {@link CustomsDutyLinesService})
     */
    @Transactional(readOnly = true)
    /**
     * Solo el derecho temporal por línea de declaración de esos bultos, sin impuestos ni recargos.
     *
     * <p>Lo usa el catálogo para responder «¿cuánto sube el arancel si añado este producto?»: el
     * distintivo compara el derecho del carrito con y sin el producto, así que necesita ESTE importe
     * aislado. Sumarle el recargo de gestión o la comisión de prepago del IVA —que sí dependen del valor—
     * daría un incremento en un producto que NO abre línea nueva, y el «sin arancel adicional» sería
     * mentira.
     *
     * <p>Comparte implementación con {@link #valuate}, que es el que cobra: si el catálogo prometiera con
     * una regla y el checkout cobrara con otra, la diferencia la pondría el comercio.
     */
    public int perLineDutyUsdCents(String countryCode, List<DutyParcel> parcels) {
        Optional<CountryCustomsRuleEntity> found = activeRule(countryCode);
        if (found.isEmpty()) {
            return 0;
        }
        CountryCustomsRuleEntity r = found.get();
        // Solo en DDP: en DDU el derecho lo paga el destinatario en destino, no se le cobra aquí.
        if (TaxMode.from(r.getTaxMode()) != TaxMode.DDP) {
            return 0;
        }
        return perLineDuty(r, parcels == null ? List.of() : parcels);
    }

    /**
     * Derecho temporal de la UE: tarifa × nº de LÍNEAS DE DECLARACIÓN (partidas arancelarias distintas),
     * contadas dentro de cada bulto y solo en los bultos que no superan la franquicia —por encima de ella
     * no se aplica el importe fijo, sino el arancel normal del TARIC—.
     *
     * <p><b>Se multiplica en la moneda de la regla y se convierte UNA vez</b> (13-dic-2026). Convertir una
     * partida, redondearla a céntimos de dólar y multiplicar después arrastraba el redondeo: tres partidas
     * de 5 EUR salían 14,99 EUR. El cargo es fijo en euros y así tiene que verse: 15,00.
     */
    private int perLineDuty(CountryCustomsRuleEntity r, List<DutyParcel> splitParcels) {
        BigDecimal byLine = r.getPerArticleFeeAmount();
        if (byLine == null || byLine.signum() <= 0) {
            return 0;
        }
        int lines = 0;
        for (DutyParcel parcel : splitParcels) {
            if (!exceedsDeMinimis(r, parcel.valueCents())) {
                lines = Math.addExact(lines, parcel.tariffLines());
            }
        }
        return lines <= 0 ? 0 : toUsdCents(byLine.multiply(BigDecimal.valueOf(lines)), r.getPerArticleFeeCurrency());
    }

    public CustomsValuation valuate(String countryCode, int intrinsicValueCents, int taxCents,
            List<DutyParcel> parcels) {
        return valuate(countryCode, intrinsicValueCents, taxCents, parcels, null);
    }

    /**
     * La valoración, con el régimen fiscal que impone QUIEN LLEVA el paquete.
     *
     * <p>La regla del país dice cómo se despacha allí «por defecto», y con un solo transportista eso
     * bastaba. Con dos ya no: el mismo destino puede salir DDP por uno —que liquida el impuesto— y DDU
     * por otro —que no lo recauda—. Si el recargo de despacho y el modo que se le enseña al comprador
     * siguieran saliendo del país, dirían DDP mientras el impuesto se calcula como DDU.
     *
     * @param regimenEfectivo el del transportista de la opción cotizada; {@code null} = el del país
     */
    public CustomsValuation valuate(String countryCode, int intrinsicValueCents, int taxCents, List<DutyParcel> parcels,
            TaxMode effectiveRegime) {
        return valuate(countryCode, intrinsicValueCents, taxCents, parcels, effectiveRegime, null);
    }

    /**
     * La valoración sabiendo además si el TRANSPORTISTA de la opción cotizada rechaza ese valor.
     *
     * @param topeDelTransportista el límite que lo impide, ya escrito para el comprador («50 EUR»), o
     *                             {@code null} si lo acepta. Lo resuelve {@link CarrierContractService}
     *                             con el contrato de ese transportista: es SUYO, no del país.
     */
    public CustomsValuation valuate(String countryCode, int intrinsicValueCents, int taxCents, List<DutyParcel> parcels,
            TaxMode effectiveRegime, String carrierCap) {
        boolean carrierRejectsIt = carrierCap != null && !carrierCap.isBlank();
        int intrinsic = Math.max(0, intrinsicValueCents);
        List<DutyParcel> splitParcels = parcels == null ? List.of() : parcels;
        Optional<CountryCustomsRuleEntity> found = activeRule(countryCode);
        if (found.isEmpty()) {
            return neutral(countryCode, intrinsic, effectiveRegime, carrierRejectsIt ? carrierCap : null);
        }
        CountryCustomsRuleEntity r = found.get();
        TaxMode mode = effectiveRegime != null ? effectiveRegime : TaxMode.from(r.getTaxMode());
        OverThresholdPolicy policy = OverThresholdPolicy.from(r.getOverThresholdPolicy());
        // La franquicia se mide sobre el valor intrínseco del PEDIDO COMPLETO, nunca bulto a bulto: un pedido repartido por
        // peso no deja de superarla. La excepción es SPLIT, que divide a propósito y despacha cada paquete por su cuenta:
        // ahí se mide cada uno, y solo falla el que lleva un artículo que él solo la pasa.
        //
        // El DERECHO por partida (más abajo) sí se cuenta siempre por bulto: es por declaración.
        int measured = policy == OverThresholdPolicy.SPLIT ? largestParcel(splitParcels, intrinsic) : intrinsic;
        boolean exceeded = exceedsDeMinimis(r, measured);
        // Dos motivos independientes para no dejar comprar: que la política del país lo prohíba por
        // encima de la franquicia, o que el TRANSPORTISTA no acepte ese valor. El segundo es más
        // estricto —rechaza «igual o mayor», no «mayor»—, así que un pedido en el borde exacto de la
        // franquicia está dentro del régimen fiscal y fuera de lo que el carrier transporta.
        boolean forbidden = policy == OverThresholdPolicy.BLOCK || policy == OverThresholdPolicy.SPLIT;
        boolean blocked = (exceeded && forbidden) || carrierRejects(r, measured) || carrierRejectsIt;

        // El recargo solo existe en DDP: en DDU el impuesto y su gestión los asume el destinatario.
        int handling = 0;
        if (mode == TaxMode.DDP) {
            handling = r.getHandlingFeeCents() + percentOf(Math.max(0, taxCents), r.getHandlingPercentBps());
            // Comisión del prepago de IVA (sin IOSS): % sobre el VALOR DECLARADO, además del IVA.
            handling += percentOf(intrinsic, r.getVatPrepayPercentBps());
            // Derecho temporal de la UE: tarifa × nº de LÍNEAS DE DECLARACIÓN (partidas arancelarias
            // distintas), contadas dentro de cada bulto y solo en los bultos que no superan la franquicia
            // —por encima de ella no se aplica el importe fijo, sino el arancel normal del TARIC—.
            handling += perLineDuty(r, splitParcels);
            // El arancel ad valorem del destino. Es la ÚNICA línea que lo cobra, y hoy no se ejecuta en
            // ningún país: los 52 con franquicia real están en BLOCK —el pedido se rechaza antes de
            // superarla— y los 32 de SURCHARGE la tienen a 0, con lo que `exceeded` nunca es true (ver
            // exceedsDeMinimis). Aunque se ejecutara, sumaría cero: `duty_rate_bps` está a 0 en los 86
            // países. Es decir, el arancel está implementado y sin cobrar, y hacen falta las dos cosas
            // —activar la rama y cargar las tasas— para que empiece a cobrarse. Medido el 19-ago-2026.
            if (exceeded && policy == OverThresholdPolicy.SURCHARGE) {
                handling += r.getOverThresholdSurchargeCents() + percentOf(intrinsic, r.getDutyRateBps());
            }
        }
        return new CustomsValuation(countryCode, mode, intrinsic, exceeded, policy, Math.max(0, handling), blocked,
                // Si quien rechaza es el transportista de ESTA opción, el límite que hay que enseñar es
                // el suyo: es el más bajo de los que están en juego y el único que el comprador puede cumplir.
                carrierRejectsIt ? carrierCap : blockingLimitLabel(r, measured), r.isCarrierPrepaysVat(),
                r.getVatPrepayServiceCode());
    }

    /** El valor del bulto que más vale; sin bultos, el del pedido. */
    private static int largestParcel(List<DutyParcel> parcels, int orderCents) {
        return parcels.stream().mapToInt(DutyParcel::valueCents).max().orElse(orderCents);
    }

    /** ¿Se divide en paquetes el pedido que supera el umbral de ese destino? */
    @Transactional(readOnly = true)
    public boolean splitsOverThreshold(String countryCode) {
        return activeRule(countryCode).map(r -> OverThresholdPolicy.from(r.getOverThresholdPolicy()))
                .filter(OverThresholdPolicy.SPLIT::equals).isPresent();
    }

    /** El reparto del derecho entre lo que ya va en los precios y lo que falta o sobra, en céntimos USD. */
    public record DutyCoverage(int chargedCents, int leftoverCents) {
    }

    /**
     * Cuánto del derecho queda por cobrar y cuánto sobra, restando en la moneda del derecho y convirtiendo UNA vez. Restar
     * dos importes ya convertidos dejaba el arancel en 5,01 o 3,99 EUR.
     *
     * @param dutyCents derecho del pedido
     * @param covered   lo que los precios ya llevan para él, en {@code currency}
     */
    public DutyCoverage coverage(int dutyCents, BigDecimal covered, String currency) {
        BigDecimal duty = currencyService.usdTo(BigDecimal.valueOf(Math.max(0, dutyCents), 2), currency).setScale(2,
                RoundingMode.HALF_UP);
        BigDecimal missing = duty.subtract(covered);
        int cents = toUsdCents(missing.abs(), currency);
        // Sin nada cubierto se cobra el derecho tal cual, sin ida y vuelta por la otra moneda.
        int charged = covered.signum() <= 0 ? Math.max(0, dutyCents) : missing.signum() > 0 ? cents : 0;
        return new DutyCoverage(Math.min(charged, Math.max(0, dutyCents)), missing.signum() < 0 ? cents : 0);
    }

    /**
     * El umbral del país en DÓLARES, para quien necesite compararlo con un importe y no solo enseñarlo.
     *
     * <p>Lo usa la guía de bienvenida: su simulador tiene que avisar cuando la mercancía de ejemplo pasa
     * de lo que el destino admite, y para eso necesita el número, no la etiqueta. Devuelve 0 donde no hay
     * franquicia configurada, que es lo mismo que decir «aquí no hay tope que enseñar».
     */
    @Transactional(readOnly = true)
    public int deMinimisUsdCentsFor(String countryCode) {
        return activeRule(countryCode).filter(CountryCustomsRuleEntity::isDeMinimisApplies)
                .map(r -> toUsdCents(r.getDeMinimisAmount(), r.getDeMinimisCurrency())).filter(c -> c > 0).orElse(0);
    }

    /**
     * El umbral del país en su divisa legal, formateado para el mensaje al cliente ("150 EUR"). Vacío si
     * el país no tiene franquicia configurada. Se muestra en su divisa LEGAL (la ley lo fija así: 150 € en
     * la UE), no en la divisa activa del comprador.
     */
    private static String thresholdLabel(CountryCustomsRuleEntity rule) {
        return amountLabel(rule.getDeMinimisAmount(), rule.getDeMinimisCurrency());
    }

    /**
     * Etiqueta del límite que hay que enseñarle al cliente cuando NO puede comprar.
     *
     * <p>No siempre es la franquicia aduanera: si quien rechaza es el transportista, el importe que
     * bloquea es el suyo, y es MENOR o igual. Enseñar el fiscal en ese caso escribiría un mensaje que se
     * contradice solo —«tu pedido supera el límite de 150 EUR» sobre un pedido de exactamente 150 EUR—,
     * así que se muestra el tope que de verdad lo ha impedido.
     */
    private String blockingLimitLabel(CountryCustomsRuleEntity rule, int intrinsicValueCents) {
        if (!carrierRejects(rule, intrinsicValueCents)) {
            return thresholdLabel(rule);
        }
        int primary = toUsdCents(rule.getCarrierMaxAmount(), rule.getCarrierMaxCurrency());
        int alternate = toUsdCents(rule.getCarrierMaxAltAmount(), rule.getCarrierMaxAltCurrency());
        boolean alternativePrevails = alternate > 0 && (primary <= 0 || alternate < primary);
        return alternativePrevails
                ? amountLabel(rule.getCarrierMaxAltAmount(), rule.getCarrierMaxAltCurrency())
                : amountLabel(rule.getCarrierMaxAmount(), rule.getCarrierMaxCurrency());
    }

    /** "150 EUR" a partir de importe y divisa; vacío si no hay importe. */
    private static String amountLabel(BigDecimal amount, String currency) {
        if (amount == null || amount.signum() <= 0) {
            return "";
        }
        return amount.stripTrailingZeros().toPlainString() + " " + (currency != null ? currency : "EUR");
    }

    /**
     * Arancel por artículo del país en céntimos USD (0 si no aplica). Para el desglose admin de la ficha.
     *
     * <p>Es también la puerta que decide si al comprador se le cobra el subsidio de arancel: donde el
     * destino no cobra derecho por artículo —Latinoamérica, Estados Unidos y los otros cincuenta y nueve
     * países con el importe a cero— no hay arancel del que descontarlo, así que cobrarlo sería cobrar de
     * más. Los veintisiete de la Unión Europea sí lo llevan (3 EUR por línea de declaración).
     *
     * <p><b>Cacheado a propósito.</b> Esto lo pregunta el precio UNA VEZ POR PRODUCTO, así que sin caché
     * pintar un listado de veinticuatro fichas son veinticuatro consultas — la misma forma que llevó un
     * listado a 78 segundos. La regla cambia casi nunca y el panel invalida la caché al editarla.
     */
    @Cacheable(cacheNames = CacheNames.CACHE_CUSTOMS_RULE, key = "'perArticle:' + #countryCode")
    @Transactional(readOnly = true)
    public int perArticleFeeUsdCents(String countryCode) {
        return activeRule(countryCode).map(r -> toUsdCents(r.getPerArticleFeeAmount(), r.getPerArticleFeeCurrency()))
                .orElse(0);
    }

    /** Tope de valor declarado por paquete en México: 300 USD (contrato de THPHR citado en schema-v149). */
    static final int MEXICO_CAP_USD_CENTS = 30_000;

    /**
     * Cómo se declara un pedido a ese destino: si el transportista cobra su impuesto sobre el valor declarado
     * (y entonces se declara lo que paga el comprador sin su impuesto, ver {@link OrderDeclaredValue}) y
     * cuál es el tope de valor declarado por bulto.
     *
     * @param cobraSobreLoDeclarado {@code true} en la UE con el prepago V1 (IOSS) y en México (33,5 %)
     * @param capCents             a partir de este valor declarado (>=) el transportista rechaza el bulto, en
     *                              céntimos USD; 0 = sin tope
     */
    public record DeclaredValueRule(boolean chargesOnDeclared, int capCents) {

        /** Destino donde se declara solo la mercancía neta de descuento. */
        public static final DeclaredValueRule GOODS_ONLY = new DeclaredValueRule(false, 0);
    }

    /**
     * La regla de declaración del destino.
     *
     * <p>Solo la UE (servicio {@code V1}) y México cobran sobre lo declarado: el contrato de THPHR dice, de
     * México, «依据客户申报的产品价值收取33.5%的税金». Emiratos (5 %), Arabia Saudí (15 % + 34 RMB) y Canadá
     * (18 %) también prepagan, pero nada de lo escrito en el repositorio dice que su base sea el valor
     * declarado ni da su tope por paquete, y declarar de más donde no hace falta sobrepaga impuesto: se
     * quedan como mercancía neta hasta que el contrato lo confirme (ver docs/valor-declarado.md).
     */
    @Transactional(readOnly = true)
    public DeclaredValueRule declaredValueRule(String countryCode) {
        Optional<CountryCustomsRuleEntity> found = activeRule(countryCode);
        if (found.isEmpty()) {
            return DeclaredValueRule.GOODS_ONLY;
        }
        CountryCustomsRuleEntity r = found.get();
        boolean ddp = TaxMode.from(r.getTaxMode()) == TaxMode.DDP;
        boolean ue = "V1"
                .equalsIgnoreCase(r.getVatPrepayServiceCode() == null ? "" : r.getVatPrepayServiceCode().trim());
        boolean mexico = "MX".equalsIgnoreCase(countryCode == null ? "" : countryCode.trim());
        if (!ddp || !r.isCarrierPrepaysVat() || !(ue || mexico)) {
            return DeclaredValueRule.GOODS_ONLY;
        }
        int cap = carrierLimitCents(r);
        if (cap <= 0 && mexico) {
            cap = MEXICO_CAP_USD_CENTS;
        }
        return new DeclaredValueRule(true, Math.max(0, cap));
    }

    /** Modo de despacho fiscal configurado para el país (DDP si no hay regla). */
    @Transactional(readOnly = true)
    public TaxMode taxModeFor(String countryCode) {
        return activeRule(countryCode).map(r -> TaxMode.from(r.getTaxMode())).orElse(TaxMode.DDP);
    }

    /**
     * ¿El transportista liquida el IVA de este destino con su propio número fiscal? Lo consulta la
     * cotización para descartar los canales que no pueden cumplir esa promesa —los postales y los de
     * Amazon—, que además suelen ser los más baratos.
     */
    @Transactional(readOnly = true)
    public boolean carrierPrepaysVatFor(String countryCode) {
        return activeRule(countryCode).map(CountryCustomsRuleEntity::isCarrierPrepaysVat).orElse(false);
    }

    /**
     * ¿Se agrupan en este destino los productos de la misma terna en UNA sola línea de declaración?
     *
     * <p>Falso si el país no está configurado: sin regla no se sabe qué cuenta esa aduana, y suponer que
     * agrupa cobraría de menos con la diferencia a cargo del comercio.
     */
    @Transactional(readOnly = true)
    public boolean groupsDeclarationLinesFor(String countryCode) {
        return activeRule(countryCode).map(CountryCustomsRuleEntity::isGroupDeclarationLines).orElse(false);
    }

    /** Regla activa del país, o vacío si no está configurado o está desactivado. */
    @Transactional(readOnly = true)
    public Optional<CountryCustomsRuleEntity> rule(String countryCode) {
        return activeRule(countryCode);
    }

    /**
     * Igual que {@link #rule(String)} pero sin anotar: es la que usan {@code valuate} y {@code taxModeFor}.
     * Llamar al método público desde dentro se salta el proxy de Spring, así que su {@code @Transactional}
     * no llegaría a aplicarse (java:S6809); la anotación queda solo en el punto de entrada.
     */
    private Optional<CountryCustomsRuleEntity> activeRule(String countryCode) {
        if (countryCode == null || countryCode.isBlank()) {
            return Optional.empty();
        }
        return repository.findByCountryCodeIgnoreCase(countryCode.trim()).filter(CountryCustomsRuleEntity::isActive);
    }

    /**
     * ¿El valor intrínseco supera el umbral del régimen simplificado del país?
     *
     * <p>Un umbral de 0 significa "no configurado": no se evalúa y devuelve false, para no encarecer todos
     * los pedidos de un destino por falta de dato.
     *
     * <p><b>Ese cero desactiva el arancel en 32 países.</b> Es prudente como respaldo —más
     * vale no cobrar de más por un dato que nadie cargó—, pero mezcla dos situaciones que no son la misma:
     * «aquí no hay franquicia, todo tributa desde el primer céntimo», que es el caso de EE. UU. desde que
     * eliminó la suya para los envíos procedentes de China, y «todavía no sabemos cuál es», que es el caso
     * de los Balcanes y el Caribe de esa misma lista. Las dos se escriben 0 y las dos se comportan como la
     * segunda, así que en EE. UU. no se cobra arancel y nadie lo ve.
     *
     * <p><b>Resuelto para Estados Unidos y Puerto Rico (v153).</b> Las dos situaciones ya no se escriben
     * igual: {@code de_minimis_applies = false} dice «este destino no tiene franquicia» y hace que
     * cualquier importe cuente como superado, mientras que el cero sigue significando «sin dato» y sin
     * evaluarse. Se marcó así a los dos destinos estadounidenses y se les puso {@code BLOCK}, porque el
     * arancel real depende del HTSUS de cada producto —que este catálogo no tiene, trabaja con HS de 6— y
     * porque está sin confirmar que la línea contratada pueda despachar allí bajo el régimen nuevo.
     *
     * <p><b>Sigue abierto para los otros 33.</b> AD AL BA BB BO BS BZ CR FJ GT GY HN HT IS JM LB MD ME MK
     * NI OM PA PG PY RS SM SR SV TT UA VE XK conservan su cero, que en su caso sí es «no lo averiguamos».
     * Mientras siga así, subir {@code duty_rate_bps} en ellos no cambia lo que se cobra: el porcentaje solo
     * se calcula cuando {@code exceeded} es true. Cerrarlo es trabajo de investigación regulatoria país por
     * país, no de código: el mecanismo ya está.
     */
    private boolean exceedsDeMinimis(CountryCustomsRuleEntity rule, int intrinsicValueCents) {
        // Sin franquicia no hay nada que superar: todo tributa desde el primer céntimo. Va antes de leer el
        // importe porque el umbral de estos destinos es 0, y el 0 significa lo contrario («sin dato»).
        if (!rule.isDeMinimisApplies()) {
            return true;
        }
        int thresholdCents = toUsdCents(rule.getDeMinimisAmount(), rule.getDeMinimisCurrency());
        return thresholdCents > 0 && intrinsicValueCents > thresholdCents;
    }

    /**
     * ¿El transportista rechaza un envío de ese valor?
     *
     * <p>Nada que ver con la franquicia aduanera. El contrato de YunExpress no acepta paquetes
     * «iguales o mayores» a sus topes —hoy 150 EUR y 155 USD a la vez en la UE—, así que la comparación
     * es {@code >=} y gana el más restrictivo de los dos. Sin topes configurados no bloquea nada: 0
     * significa «no configurado», igual que en el resto de la tabla, y no se inventa un límite que nadie
     * ha facilitado.
     */
    private boolean carrierRejects(CountryCustomsRuleEntity rule, int intrinsicValueCents) {
        int limit = carrierLimitCents(rule);
        return limit > 0 && intrinsicValueCents >= limit;
    }

    /** El menor de los dos topes del transportista en céntimos USD; 0 = sin tope configurado. */
    private int carrierLimitCents(CountryCustomsRuleEntity rule) {
        int primary = toUsdCents(rule.getCarrierMaxAmount(), rule.getCarrierMaxCurrency());
        int alternate = toUsdCents(rule.getCarrierMaxAltAmount(), rule.getCarrierMaxAltCurrency());
        int limit = Math.min(primary > 0 ? primary : Integer.MAX_VALUE, alternate > 0 ? alternate : Integer.MAX_VALUE);
        return limit == Integer.MAX_VALUE ? 0 : limit;
    }

    /**
     * Importe legal (en su divisa) → céntimos USD, con la tasa del día. Si la divisa no está en
     * {@code currency_rate} el importe se toma tal cual como USD (los importes sembrados para esas divisas
     * ya van en su equivalente USD) y se deja traza para poder corregir la configuración. Lo usan tanto el
     * umbral de minimis como el arancel por artículo.
     */
    private int toUsdCents(BigDecimal amount, String currency) {
        if (amount == null || amount.signum() <= 0) {
            return 0;
        }
        if (currency == null || currency.isBlank() || "USD".equalsIgnoreCase(currency)) {
            return toCents(amount);
        }
        if (currencyService.find(currency).isEmpty()) {
            log.warn("Umbral de minimis en divisa no disponible ({}): se interpreta como USD", currency);
            return toCents(amount);
        }
        return toCents(currencyService.toUsd(amount, currency));
    }

    private static int toCents(BigDecimal amount) {
        return amount.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).intValue();
    }

    /** {@code base × bps / 10000} redondeado HALF_UP; 0 si alguno no es positivo. */
    private static int percentOf(int baseCents, int bps) {
        if (baseCents <= 0 || bps <= 0) {
            return 0;
        }
        return BigDecimal.valueOf((long) baseCents * bps).divide(BigDecimal.valueOf(10000), 0, RoundingMode.HALF_UP)
                .intValue();
    }

    /* ============ Admin ============ */

    @Transactional(readOnly = true)
    public List<CountryCustomsRuleEntity> listAll() {
        return repository.findAllByOrderByCountryCodeAsc();
    }

    /**
     * Crea o actualiza la regla aduanera de un país. Los cuatro últimos parámetros (comisión de prepago de
     * IVA, arancel por artículo y existencia de franquicia) son OPCIONALES: {@code null} = conservar el
     * valor actual, para no pisar los sembrados de la UE desde un formulario que aún no los incluya.
     *
     * <p>{@code deMinimisApplies} va como {@link Boolean} y no como primitivo a propósito: si un formulario
     * que no lo conoce mandara {@code false} por omisión, dejaría al país sin franquicia y lo bloquearía
     * entero. Con el envoltorio, «no lo envío» y «lo pongo a false» son cosas distintas.
     */
    /**
     * Se vacía la caché de reglas ENTERA, no solo la del país tocado: el arancel por artículo decide si al
     * comprador se le cobra el subsidio de arancel, así que una regla rancia son precios mal cobrados
     * durante media hora. Son ochenta y seis filas que se editan a mano muy de vez en cuando; releerlas
     * todas no cuesta nada y quita de en medio una clase entera de error.
     */
    @CacheEvict(cacheNames = CacheNames.CACHE_CUSTOMS_RULE, allEntries = true)
    @Transactional
    public CountryCustomsRuleEntity upsert(CountryCustomsRuleEntity input, Integer vatPrepayPercentBps,
            BigDecimal perArticleFeeAmount, String perArticleFeeCurrency, Boolean deMinimisApplies) {
        String code = input.getCountryCode().trim().toUpperCase();
        CountryCustomsRuleEntity e = repository.findByCountryCodeIgnoreCase(code)
                .orElseGet(() -> CountryCustomsRuleEntity.builder().countryCode(code).build());
        e.setCountryCode(code);
        e.setTaxMode(TaxMode.from(input.getTaxMode()).name());
        e.setDeMinimisAmount(
                input.getDeMinimisAmount() == null ? BigDecimal.ZERO : input.getDeMinimisAmount().max(BigDecimal.ZERO));
        e.setDeMinimisCurrency(input.getDeMinimisCurrency() == null || input.getDeMinimisCurrency().isBlank()
                ? "EUR"
                : input.getDeMinimisCurrency().trim().toUpperCase());
        e.setOverThresholdPolicy(OverThresholdPolicy.from(input.getOverThresholdPolicy()).name());
        e.setHandlingFeeCents(Math.max(0, input.getHandlingFeeCents()));
        e.setHandlingPercentBps(Math.max(0, input.getHandlingPercentBps()));
        e.setOverThresholdSurchargeCents(Math.max(0, input.getOverThresholdSurchargeCents()));
        e.setDutyRateBps(Math.max(0, input.getDutyRateBps()));
        // Opcionales: null = conservar lo que ya tiene la fila (recién creada trae 0/EUR por defecto).
        if (deMinimisApplies != null) {
            e.setDeMinimisApplies(deMinimisApplies);
        }
        if (vatPrepayPercentBps != null) {
            e.setVatPrepayPercentBps(Math.max(0, vatPrepayPercentBps));
        }
        if (perArticleFeeAmount != null) {
            e.setPerArticleFeeAmount(perArticleFeeAmount.max(BigDecimal.ZERO));
        }
        if (perArticleFeeCurrency != null && !perArticleFeeCurrency.isBlank()) {
            e.setPerArticleFeeCurrency(perArticleFeeCurrency.trim().toUpperCase());
        }
        // Garantiza los NOT NULL para una regla nueva que no traiga estos campos.
        if (e.getPerArticleFeeAmount() == null) {
            e.setPerArticleFeeAmount(BigDecimal.ZERO);
        }
        if (e.getPerArticleFeeCurrency() == null || e.getPerArticleFeeCurrency().isBlank()) {
            e.setPerArticleFeeCurrency("EUR");
        }
        // Y los del límite de aceptación del transportista, por el mismo motivo: la columna tiene valor
        // por defecto en la BASE, pero el ORM nombra todas las columnas en el INSERT, así que el defecto
        // nunca llega a aplicarse y una regla nueva viajaba con nulos. Daba 409 al dar de alta un país —
        // editar uno existente funcionaba, y por eso pasó inadvertido—. CERO significa «sin límite»: un
        // país nuevo no hereda el tope de la UE, que quizá su línea no tiene.
        if (e.getCarrierMaxAmount() == null) {
            e.setCarrierMaxAmount(BigDecimal.ZERO);
        }
        if (e.getCarrierMaxCurrency() == null || e.getCarrierMaxCurrency().isBlank()) {
            e.setCarrierMaxCurrency("USD");
        }
        if (e.getCarrierMaxAltAmount() == null) {
            e.setCarrierMaxAltAmount(BigDecimal.ZERO);
        }
        if (e.getCarrierMaxAltCurrency() == null || e.getCarrierMaxAltCurrency().isBlank()) {
            e.setCarrierMaxAltCurrency("USD");
        }
        e.setActive(input.isActive());
        return repository.save(e);
    }
}
