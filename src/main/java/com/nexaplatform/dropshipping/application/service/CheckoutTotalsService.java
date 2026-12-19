package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.application.service.CustomsValuationService.CustomsValuation;
import com.nexaplatform.dropshipping.domain.enums.TaxMode;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * Desglose monetario del checkout (envío, recargo de despacho, impuesto y total) en un ÚNICO sitio.
 *
 * <p>Existe para que la vista previa del checkout ({@code ShippingQuoteController}) y el cobro real
 * ({@code OrderUseCaseImpl}) usen exactamente el mismo cálculo. Antes cada uno repetía la secuencia y
 * cualquier cambio en uno descuadraba el otro al céntimo.
 *
 * <p><b>Orden del cálculo</b> (importa, y es el que refleja cómo liquida el transportista):
 * <ol>
 *   <li>Impuesto provisional sobre (subtotal − descuento) + envío base. Solo lo usa la valoración
 *       aduanera, para el recargo porcentual del despacho; así no hay circularidad entre un recargo que
 *       depende del impuesto y un impuesto que depende del recargo.</li>
 *   <li>Valoración aduanera del destino: valor declarado, umbral de minimis y recargo del despacho DDP
 *       (arancel de 3 EUR + tasa de gestión de 2 EUR por partida en la UE). El recargo se suma al ENVÍO.</li>
 *   <li>Impuesto final sobre lo que el comprador paga de verdad: (subtotal − descuento) + porte cobrado +
 *       arancel cobrado. Lo que cubren las bolsas de subvención no es contraprestación y no grava.</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CheckoutTotalsService {

    private final CountryTaxService taxService;
    private final CustomsValuationService customsValuationService;
    private final FulfillmentProviderSelector transportistas;
    private final CarrierContractService contrato;
    private final CustomsDutyLinesService customsDutyLines;

    /**
     * Por dónde sale el pedido: quién lo lleva, por qué línea y con qué valor declarado.
     *
     * <p>Las tres cosas deciden el desglose. El transportista, el régimen fiscal; el canal y el valor, si
     * el contrato de ese transportista lo acepta. Van juntas porque separadas es fácil pasar dos y
     * olvidar la tercera, y lo que se olvida aquí no da error: vuelve a leerse del país.
     *
     * @param valorDeclaradoCents el valor de la mercancía que se declara en aduana —la suma de las
     *                            líneas, antes de cupones—, en céntimos de dólar
     * @param plan                el plan DIVIDIDO (un canal por clase de bultos) o {@code null} si el pedido
     *                            viaja junto por {@code canal}. Con plan, {@code canal} es el del grupo general
     */
    public record Envio(String carrier, String canal, int valorDeclaradoCents, PlanDeEnvio plan) {

        /** Envío junto, por una sola línea. */
        public Envio(String carrier, String canal, int valorDeclaradoCents) {
            this(carrier, canal, valorDeclaradoCents, null);
        }

        /** El envío de una opción: junto, o dividido si la opción es la combinación de dos líneas. */
        public static Envio de(ShippingOption opcion, int valorDeclaradoCents) {
            PlanDeEnvio plan = PlanDeEnvio.de(opcion);
            return new Envio(opcion.carrier(), plan != null ? plan.canalGeneral() : opcion.code(), valorDeclaradoCents,
                    plan);
        }
    }

    /**
     * Las opciones de una cotización que el contrato de su transportista no admite por valor.
     *
     * <p>Vive aquí —delegando en {@link CarrierContractService}— para que la vista previa y el cobro
     * pregunten lo mismo al mismo sitio: si cada uno retirase opciones a su manera, el comprador elegiría
     * una línea en el checkout y el cobro le aplicaría otra.
     */
    @Transactional(readOnly = true)
    public List<ShippingOption> opcionesQueNoAdmitenElValor(ShippingQuote quote, String country,
            int valorDeclaradoCents) {
        return contrato.queNoAdmitenElValor(quote, country, valorDeclaradoCents);
    }

    /**
     * Desglose del checkout, todo en céntimos USD.
     *
     * @param shippingBaseCents  tarifa del transportista antes del recargo de despacho
     * @param customsHandlingCents recargo por el despacho DDP (y por despacho formal si supera el umbral)
     * @param shippingCents      envío total que se muestra y se cobra = base + recargo
     * @param taxCents           impuesto sobre (subtotal − descuento) + envío base
     * @param taxRateBps         tasa efectiva en puntos básicos (solo para la etiqueta "X%")
     * @param customs            valoración aduanera aplicada (modo fiscal, umbral, política)
     */
    /**
     * @param shippingBaseCents     el porte del transportista, SIN subvención: lo que cuesta de verdad
     * @param customsHandlingCents  el derecho de aduana ÍNTEGRO — lo que se declara y se liquida. NO baja
     *                              con la subvención: esa abarata lo que paga el cliente, nunca lo que se
     *                              declara, porque declarar de menos es infradeclarar ante 27 aduanas
     * @param shippingCents         lo que se le cobra al cliente por envío y aduana, ya subvencionado
     * @param shippingSubsidyCents  cuánto se ha gastado de la bolsa DEL PORTE. Es lo que pinta el desglose
     *                              como «descuento en el envío»; lo que sobre se queda como ganancia
     * @param customsSubsidyCents   lo mismo para la bolsa DEL ARANCEL. Son dos bolsas independientes:
     *                              ninguna cubre el concepto de la otra
     * @param descuentoCompraCents  lo que SOBRA de la bolsa del arancel tras pagar el arancel real: el
     *                              comprador lo pagó dentro del precio de cada unidad, la aduana cobra por
     *                              partida y bulto, y se le devuelve como descuento antes del IVA
     *                              (19-dic-2026). Ante el comprador es un «descuento por tu compra»
     */
    public record CheckoutTotals(int shippingBaseCents, int customsHandlingCents, int shippingCents, int taxCents,
            int taxRateBps, CustomsValuation customs, int shippingSubsidyCents, int customsSubsidyCents,
            int descuentoCompraCents) {

        /** Sin subvención: el atajo de los llamantes y las pruebas que no la usan. */
        public CheckoutTotals(int shippingBaseCents, int customsHandlingCents, int shippingCents, int taxCents,
                int taxRateBps, CustomsValuation customs) {
            this(shippingBaseCents, customsHandlingCents, shippingCents, taxCents, taxRateBps, customs, 0, 0, 0);
        }

        /** Con subvención pero sin sobrante del arancel que devolver. */
        public CheckoutTotals(int shippingBaseCents, int customsHandlingCents, int shippingCents, int taxCents,
                int taxRateBps, CustomsValuation customs, int shippingSubsidyCents, int customsSubsidyCents) {
            this(shippingBaseCents, customsHandlingCents, shippingCents, taxCents, taxRateBps, customs,
                    shippingSubsidyCents, customsSubsidyCents, 0);
        }

        /** Lo que se gasta de la bolsa en total: porte más arancel. */
        public int subsidyCents() {
            return Math.addExact(shippingSubsidyCents, customsSubsidyCents);
        }

        /**
         * Lo que el cliente paga DE PORTE, ya descontada la bolsa.
         *
         * <p>El resumen enseñaba la tarifa y el descuento por separado y dejaba la resta al comprador:
         * «Envío 13,30 €» y «Subsidio −12,37 €», sin decir en ninguna parte que pagaba 0,93 €. Ese es
         * justo el número que se busca en un resumen, así que se calcula aquí —donde están los dos
         * sumandos— y no en el navegador, que no hace cuentas con dinero.
         */
        public int shippingNetCents() {
            return Math.max(0, shippingBaseCents - shippingSubsidyCents);
        }

        /** Lo que el cliente paga DE ARANCEL. Mismo motivo que {@link #shippingNetCents()}. */
        public int customsNetCents() {
            return Math.max(0, customsHandlingCents - customsSubsidyCents);
        }

        /** Qué parte del PORTE estamos cubriendo (0-100). */
        public int shippingSubsidyPercent() {
            return shippingBaseCents <= 0 ? 0 : (int) Math.round(shippingSubsidyCents * 100.0 / shippingBaseCents);
        }

        /** Qué parte del ARANCEL estamos cubriendo (0-100). */
        public int customsSubsidyPercent() {
            return customsHandlingCents <= 0 ? 0 : (int) Math.round(customsSubsidyCents * 100.0 / customsHandlingCents);
        }

        /** ¿La bolsa cubrió el PORTE entero? Es lo que decide si al cliente se le dice «envío gratis». */
        public boolean freeShipping() {
            return shippingBaseCents > 0 && shippingSubsidyCents >= shippingBaseCents;
        }

        /**
         * Qué porcentaje del envío y la aduana estamos cubriendo (0-100).
         *
         * <p>Se mide sobre lo que el cliente habría pagado <b>sin</b> la bolsa, que es lo que da sentido a
         * «te cubrimos el 43 %». Medirlo sobre lo que queda por pagar daría un número que sube cuanto
         * menos se cubre, y con el envío gratis sería una división por cero.
         */
        public int subsidyPercent() {
            int sinBolsa = Math.addExact(shippingBaseCents, customsHandlingCents);
            return sinBolsa <= 0 ? 0 : (int) Math.round(subsidyCents() * 100.0 / sinBolsa);
        }

        /**
         * Total a cobrar = (subtotal − descuento − descuento por la compra) + envío (con recargo) + impuesto.
         *
         * @param discountedSubtotalCents subtotal menos el descuento de cupón o referido, SIN el descuento por la
         *                                compra: ese lo resta aquí, porque es este cálculo el que lo conoce
         */
        public int totalCents(int discountedSubtotalCents) {
            return Math.addExact(Math.addExact(discountedSubtotalCents - descuentoCompraCents, shippingCents),
                    taxCents);
        }

        /** true si la política del país impide vender este pedido a ese destino. */
        public boolean blocked() {
            return customs.blocked();
        }
    }

    /**
     * Calcula el desglose para un destino.
     *
     * @param country                  país de envío (ISO-2)
     * @param region                   estado/provincia para el impuesto por región (US/CA/BR); puede ser null
     * @param discountedSubtotalCents  subtotal de producto menos descuento — es también el valor intrínseco
     *                                 que se declarará en aduana
     * @param shippingBaseCents        tarifa de envío cotizada por el transportista
     * @param parcels                  bultos a declarar con sus partidas arancelarias: sobre ellos se calcula
     *                                 el derecho fijo de la UE y se mide la franquicia (uno por declaración)
     */
    /**
     * Las dos bolsas de subvención del pedido, en céntimos de dólar.
     *
     * <p>Van en un record y no como dos {@code int} sueltos en la firma a propósito: son dos enteros
     * contiguos del mismo tipo y, sueltos, nada impide intercambiarlos al llamar —y el compilador no
     * diría nada—. Aquí hay que nombrar cada uno.
     */
    public record Subsidy(int shippingCents, int dutyCents) {

        /** Sin subvención: el atajo de los llamantes y las pruebas que no la usan. */
        public static final Subsidy NONE = new Subsidy(0, 0);
    }

    /** Sin subvención. */
    @Transactional(readOnly = true)
    public CheckoutTotals compute(String country, String region, int discountedSubtotalCents, int shippingBaseCents,
            List<CustomsDutyLinesService.DutyParcel> parcels) {
        return compute(country, region, discountedSubtotalCents, shippingBaseCents, parcels, Subsidy.NONE);
    }

    /**
     * El desglose con las dos bolsas de subvención aplicadas.
     *
     * <p><b>Cada bolsa subvenciona una sola cosa.</b> La del porte cubre porte y la del arancel cubre
     * arancel; lo que sobre de una NO pasa a la otra. Hasta el 1-sep-2026 había una bolsa única que se
     * comía primero el porte y después el arancel, y ese reparto en cascada tenía sentido porque la
     * cantidad la calculaba el sistema a partir del margen, sin estar asignada a ningún concepto. Ahora
     * los dos importes los asigna el admin producto a producto: trasvasar el sobrante de uno al otro
     * haría que lo que ve el cliente dejara de deducirse de lo que se teclea.
     *
     * <p>El <b>derecho de aduana</b> NO cambia con la subvención: se declara y se remite íntegro, y
     * declarar menos sería liquidar de menos. El <b>impuesto</b> sí la tiene en cuenta: su base es lo que
     * el comprador paga de verdad —mercancía, porte cobrado y arancel cobrado—, y lo que regalamos no es
     * contraprestación.
     *
     * @param subsidy las dos bolsas (ver {@link ProductSubsidyService}); ninguna se traspasa a la otra. Lo
     *                que sobre de la del porte se queda como ganancia; lo que sobre de la del arancel se
     *                devuelve al comprador como descuento antes del IVA
     */
    @Transactional(readOnly = true)
    public CheckoutTotals compute(String country, String region, int discountedSubtotalCents, int shippingBaseCents,
            List<CustomsDutyLinesService.DutyParcel> parcels, Subsidy subsidy) {
        return compute(country, region, discountedSubtotalCents, shippingBaseCents, parcels, subsidy, (Envio) null);
    }

    /**
     * El desglose sabiendo QUIÉN lleva el paquete, que es quien decide el régimen fiscal.
     *
     * <p><b>Qué se rompía.</b> El régimen se leía del PAÍS. Con un transportista era lo mismo; con dos,
     * no: 4PX confirmó por escrito que no recauda el impuesto y su proveedor declara DDU, pero el
     * checkout seguía cobrando el IVA del país porque su regla dice DDP. Medido en Serbia el
     * 11-nov-2026: 20 % cobrado aquí y el paquete saliendo con el impuesto a cargo del destinatario.
     *
     * <p>Por eso no se cambia la regla del país —otro transportista puede llevar ese mismo destino con
     * el impuesto incluido—, sino que se pregunta al transportista de la opción cotizada. Sin
     * transportista, o con uno que no está registrado, manda la regla del país, como siempre.
     *
     * <p>Y con el canal y el valor declarado se comprueba además el <b>tope de valor del contrato</b> de
     * ese transportista. Es suyo, no del país: Serbia admite 50 EUR por 4PX, y el checkout cotizó y
     * habría cobrado un pedido de 116 USD que el transportista rechaza al recibirlo.
     *
     * @param envio la opción cotizada, o {@code null} si no hay canal (tarifa de tabla de zonas)
     */
    @Transactional(readOnly = true)
    public CheckoutTotals compute(String country, String region, int discountedSubtotalCents, int shippingBaseCents,
            List<CustomsDutyLinesService.DutyParcel> parcels, Subsidy subsidy, Envio envio) {
        String carrier = envio == null ? null : envio.carrier();
        TaxMode regimen = regimenDe(country, carrier);
        // El contrato es POR BULTO y se mide en NETO: los bultos que llegan aquí ya llevan el valor menos el descuento que se
        // está suponiendo (ver CustomsDutyLinesService.parcelsOf). Se comprueban TODOS, como hace la emisión
        // (CanalDelEnvio.verifica): el contrato tiene máximos y también mínimos (4PX: US 1, MA 5, ZA 5), y un bulto pequeño
        // incumple el mínimo aunque el mayor lo cumpla.
        String topeDelTransportista = envio == null ? null : rechazoDeAlgunBulto(envio, country, parcels);
        int base = Math.max(0, shippingBaseCents);
        int intrinsic = Math.max(0, discountedSubtotalCents);
        int taxableBase = Math.addExact(intrinsic, base);

        // DDU significa que el impuesto lo paga el DESTINATARIO en destino. Entonces no se le puede cobrar
        // tambien aqui: seria cobrarle dos veces el mismo impuesto, una de ellas sin que nadie lo liquide.
        //
        // Hasta el 11-nov-2026 este calculo NO miraba el modo: el tipo salia de `country_tax_rate` y se
        // cobraba siempre, mientras `tax_mode` gobernaba solo el arancel y el recargo de despacho. Con los
        // 86 paises en DDP no se notaba. Se vio al abrir destinos sin IOSS ni prepago del transportista
        // (JP, KR, PH, SG, TH, VN, ZA y los que anade 4PX): el checkout cobraba un IVA que ningun numero
        // fiscal liquidaba alli, y el comprador podia pagarlo otra vez en su puerta.
        boolean seCobraAqui = regimen == TaxMode.DDP;
        // El tipo tambien se anula, no solo el importe: con tipo a 20 % e importe a cero el resumen
        // pintaria una linea «IVA (20 %) 0,00», que es justo lo contrario de lo que hay que comunicar.
        int taxRateBps = seCobraAqui ? taxService.rateBpsFor(country, region) : 0;
        int taxCents = seCobraAqui ? taxService.taxCentsFor(country, region, taxableBase) : 0;

        CustomsValuation customs = customsValuationService.valuate(country, intrinsic, taxCents, parcels, regimen,
                topeDelTransportista);
        int handling = customs.handlingFeeCents();
        if (log.isDebugEnabled() && (handling > 0 || customs.deMinimisExceeded())) {
            log.debug("Despacho {}: modo={} declarado={} umbralSuperado={} recargo={}", country, customs.taxMode(),
                    customs.declaredValueCents(), customs.deMinimisExceeded(), handling);
        }
        // Bolsas estancas: cada una cubre SU concepto y como mucho lo que ese concepto cuesta. Sin
        // trasvase. Se llevan por separado además porque el resumen
        // enseña el porcentaje cubierto DE CADA UNO —«envío gratis, subsidio 100 %» y «arancel, subsidio
        // 40 %»—, y con un solo número no se puede.
        Subsidy bolsas = subsidy != null ? subsidy : Subsidy.NONE;
        int subvencionPorte = Math.min(Math.max(0, bolsas.shippingCents()), base);
        int subvencionArancel = Math.min(Math.max(0, bolsas.dutyCents()), handling);
        int porteCobrado = base - subvencionPorte;

        // La base imponible es lo que el comprador PAGA de verdad por la venta (art. 73 y 78 de la Directiva
        // del IVA): mercancía, porte cobrado y el arancel con la tasa de gestión de la UE que se le cobran.
        //
        // - Porte: un descuento concedido en el momento de la operación no forma parte de la base. Si el
        // envío sale gratis no hay envío que gravar; cobrar su IVA sería repercutir el impuesto de un
        // importe que el cliente no paga.
        // - Arancel (3 EUR) y tasa de gestión (2 EUR) por partida: el anexo de la Comisión a las notas
        // explicativas del IVA (revisión del 6-oct-2026) dice que, cuando se le cobran al consumidor en el
        // momento de la venta, forman parte de la contraprestación y por tanto de la base. Hasta el
        // 9-dic-2026 se dejaban fuera: el primer envío real cobró 1,97 $ de IVA donde tocaban 3,11 $. Lo
        // que cubre la bolsa del arancel no lo paga el comprador y, como el porte regalado, no grava.
        //
        // Lo DECLARADO no cambia: el valor intrínseco (umbral de 150 EUR) sigue siendo solo la mercancía.
        // Ver docs/aduana/BASE-IVA-UE-2026-12-09.md.
        int arancelCobrado = handling - subvencionArancel;
        // LO QUE SOBRA DE LA BOLSA DEL ARANCEL VUELVE AL COMPRADOR (19-dic-2026, decisión del titular). El
        // subsidio va dentro del precio de CADA unidad, pero la aduana cobra 5 EUR por partida y bulto: con
        // tres camisetas iguales el comprador pagaba 15 EUR para un arancel de 5, y los 10 se quedaban como
        // ganancia. También sobra entero si el destino no cobra arancel aquí (envío fuera de la UE, o un
        // transportista DDU). Se descuenta ANTES del IVA —es una rebaja del precio, no del impuesto—, así que
        // el IVA baja con él y lo declarado sigue siendo lo que el comprador paga sin impuestos. Nunca pasa
        // de la mercancía: el pedido no puede quedar en negativo.
        int descuentoCompra = Math.min(Math.max(0, bolsas.dutyCents() - subvencionArancel), intrinsic);
        if (descuentoCompra > 0) {
            // El umbral de 150 EUR y el recargo de prepago se miden sobre la mercancía que de verdad se paga y se
            // declara: sin el descuento, un pedido legítimo podía quedar bloqueado por encima del umbral.
            //
            // OJO: aquí NO basta una vuelta. El derecho fijo por partida SÍ depende del valor del bulto (la franquicia
            // por bulto se mide sobre su valor), y los bultos de `parcels` llevan el descuento que se SUPUSO fuera.
            // Si el descuento real difiere del supuesto, quien llama (computeConTope) vuelve a repartir y a contar con
            // el real, y se queda con el estado en que la partida se cuenta si oscila.
            customs = customsValuationService.valuate(country, intrinsic - descuentoCompra, taxCents, parcels, regimen,
                    topeDelTransportista);
            handling = customs.handlingFeeCents();
            subvencionArancel = Math.min(Math.max(0, bolsas.dutyCents()), handling);
            arancelCobrado = handling - subvencionArancel;
            descuentoCompra = Math.min(Math.max(0, bolsas.dutyCents() - subvencionArancel), intrinsic);
        }
        int baseCobrada = Math.addExact(Math.addExact(intrinsic - descuentoCompra, porteCobrado), arancelCobrado);
        int taxCentsFinal = baseCobrada == taxableBase || !seCobraAqui
                ? taxCents
                : taxService.taxCentsFor(country, region, baseCobrada);

        return new CheckoutTotals(base, handling, porteCobrado + (handling - subvencionArancel), taxCentsFinal,
                taxRateBps, customs, subvencionPorte, subvencionArancel, descuentoCompra);
    }

    /**
     * Las opciones de la cotización que el contrato de su transportista NO admite, midiendo cada BULTO en neto (la misma
     * medida que {@code compute} y que la emisión) y no el pedido entero: el tope es por bulto, y un pedido de 60,00 en dos
     * bultos de 30,00 cabe en un tope de 50,00.
     *
     * <p>Es el filtro previo, antes de elegir. Mide con el descuento que se le pase (cupón o referido), SIN restar la bolsa
     * del arancel: el descuento por la compra solo se conoce al calcular los totales, y suponerlo quitaría opciones que sí
     * valen. Puede dejar pasar una cuyo bulto pequeño incumple un mínimo una vez descontada la bolsa, y entonces
     * {@code compute} la rechaza: lo que se cobra lo decide siempre {@code compute}, con el descuento exacto.
     */
    @Transactional(readOnly = true)
    public List<ShippingOption> opcionesQueNoAdmitenElValorPorBulto(ShippingQuote quote, String country,
            List<CustomsDutyLinesService.Line> lineas, int descuentoCents) {
        if (quote == null || quote.options() == null || quote.options().isEmpty()) {
            return List.of();
        }
        List<ShippingOption> rechazadas = new java.util.ArrayList<>();
        for (ShippingOption opcion : quote.options()) {
            PlanDeEnvio plan = PlanDeEnvio.de(opcion);
            String canal = plan != null ? plan.canalGeneral() : opcion.code();
            List<CustomsDutyLinesService.DutyParcel> bultos = customsDutyLines.parcelsOf(lineas, opcion.carrier(),
                    canal, plan, country, Math.max(0, descuentoCents), UnaryOperator.identity());
            Envio envio = new Envio(opcion.carrier(), canal, 0, plan);
            if (bultos.stream().anyMatch(b -> rechazoPorValor(envio, country, b.valueCents()) != null)) {
                rechazadas.add(opcion);
            }
        }
        return rechazadas;
    }

    /** El límite del contrato que incumple ALGÚN bulto; sin bultos, el valor que traía el envío. {@code null} si todos lo cumplen. */
    private String rechazoDeAlgunBulto(Envio envio, String country, List<CustomsDutyLinesService.DutyParcel> parcels) {
        if (parcels == null || parcels.isEmpty()) {
            return rechazoPorValor(envio, country, envio.valorDeclaradoCents());
        }
        for (CustomsDutyLinesService.DutyParcel bulto : parcels) {
            String rechazo = rechazoPorValor(envio, country, bulto.valueCents());
            if (rechazo != null) {
                return rechazo;
            }
        }
        return null;
    }

    /** El límite de valor del contrato que se supera, mirando la línea de cada clase si el plan es dividido. */
    private String rechazoPorValor(Envio envio, String country, int valorCents) {
        if (envio.plan() == null) {
            return contrato.rechazoPorValor(envio.carrier(), envio.canal(), country, valorCents).orElse(null);
        }
        return java.util.stream.Stream.of(envio.plan().canalGeneral(), envio.plan().canalBateria())
                .map(canal -> contrato.rechazoPorValor(envio.carrier(), canal, country, valorCents))
                .flatMap(java.util.Optional::stream).findFirst().orElse(null);
    }

    /** Vueltas máximas del ajuste por tope de valor declarado; en la práctica converge en 1 o 2. */
    private static final int MAX_VUELTAS_TOPE = 8;

    /**
     * El desglose y los bultos con que se cobra, tras aplicar el tope de valor declarado.
     *
     * @param totals     el desglose, contado sobre el reparto FINAL
     * @param opcion     la opción de envío con su tarifa, recotizada si el reparto cambió los bultos; la
     *                   misma que se pasó si no hizo falta
     * @param cotizacion la cotización nueva (con todas las opciones) si hubo que repetirla; nulo si no
     * @param bultos     cuántos bultos salen
     */
    public record ConTope(CheckoutTotals totals, ShippingOption opcion, ShippingQuote cotizacion, int bultos) {
    }

    /**
     * El desglose contando con el MISMO reparto en bultos que hará la emisión de guías, incluido el tope de
     * valor declarado por bulto (19-dic-2026).
     *
     * <p>El valor declarado de un bulto incluye el porte y los derechos que se le cobran al comprador
     * ({@link ValorDeclaradoDelPedido}); en la UE y México un bulto que con eso llega al tope del
     * transportista se PARTE ({@link RepartoPorTopeDeclarado}), y el bulto extra paga su porte y sus
     * derechos. Eso exige recotizar los bultos resultantes y volver a contar las partidas; como los totales
     * a su vez deciden el reparto, se itera hasta que el reparto deja de cambiar (el reparto solo crece: la primera vuelta supone lo declarado por
     * debajo del real, así
     * que acaba; con un tope de vueltas por si acaso).
     *
     * <p>Los totales guardados en el pedido son los de la última vuelta: con ellos
     * {@link RepartoPorTopeDeclarado#aplica} reproduce en la emisión exactamente el reparto cobrado.
     *
     * @param elegida     la opción cotizada; si es nula no hay nada que recotizar y se calcula una vez
     * @param cotizados   los bultos con los que se cotizó {@code elegida}; si el reparto final es otro se recotiza
     * @param recotiza    cotiza esos bultos; nulo = no se recotiza nunca
     * @param lineas      las líneas con peso y medidas REALES
     */
    @Transactional(readOnly = true)
    public ConTope computeConTope(String country, String region, int discountedSubtotalCents, int discountCents,
            ShippingOption elegida, int shippingBaseCents, List<ParcelSpec> cotizados,
            List<CustomsDutyLinesService.Line> lineas, Subsidy subsidy, Envio envio,
            Function<List<ParcelSpec>, ShippingQuote> recotiza) {
        CustomsValuationService.ReglaDeDeclarado regla = customsValuationService.reglaDeDeclarado(country);
        int tope = regla.cobraSobreLoDeclarado() ? regla.topeCents() : 0;
        String carrier = elegida != null ? elegida.carrier() : null;
        // Con plan dividido el pedido lleva DOS canales: el reparto en bultos los pide por clase, no por uno solo.
        PlanDeEnvio plan = envio == null ? null : envio.plan();
        String canal = plan != null ? plan.canalGeneral() : elegida != null ? elegida.code() : null;
        ShippingOption opcion = elegida;
        ShippingQuote cotizacionNueva = null;
        List<ParcelSpec> yaCotizados = cotizados;
        int porteSupuesto = 0;
        int arancelSupuesto = 0;
        // El descuento por la compra también baja lo que se declara: lo que el comprador paga sin impuestos. La primera
        // vuelta supone la bolsa ENTERA como descuento (y porte y arancel a cero): así lo declarado arranca por debajo
        // del real y el reparto solo crece, sin partir en la primera vuelta un bulto que no hace falta partir.
        int descuentoCompraSupuesto = Math.min(Math.max(0, subsidy == null ? 0 : subsidy.dutyCents()),
                Math.max(0, discountedSubtotalCents));
        CheckoutTotals totals = null;
        int bultos = 0;
        // Los estados de ENTRADA ya vistos. Un cambio de reparto con el mismo descuento NO es una oscilación: el porte y los
        // derechos suponen cosas distintas en la vuelta siguiente y el estado de entrada es otro. Solo si la iteración vuelve
        // a un estado de entrada completo (descuento, porte, arancel y bultos cotizados) está dando vueltas en círculo.
        java.util.Set<EstadoDeEntrada> vistos = new java.util.HashSet<>();
        for (int vuelta = 0; vuelta < MAX_VUELTAS_TOPE; vuelta++) {
            if (!vistos
                    .add(new EstadoDeEntrada(descuentoCompraSupuesto, porteSupuesto, arancelSupuesto, yaCotizados))) {
                throw oscilaContraLaFranquicia(country, totals);
            }
            RepartoCapturado capturado = new RepartoCapturado();
            int porte = porteSupuesto;
            int arancel = arancelSupuesto;
            int descuento = discountCents + descuentoCompraSupuesto;
            // Descuento 0 al tope: parcelsOf ya entrega los bultos NETOS del descuento supuesto.
            UnaryOperator<List<ParcelSplitter.Bin>> ajuste = porPeso -> capturado.registra(porPeso,
                    RepartoPorTopeDeclarado.aplica(porPeso, tope, 0, porte, arancel));
            List<CustomsDutyLinesService.DutyParcel> parcels = customsDutyLines.parcelsOf(lineas, carrier, canal, plan,
                    country, descuento, ajuste);
            bultos = capturado.usados == null ? 0 : capturado.usados.size();
            if (opcion != null && recotiza != null && capturado.usados != null) {
                List<ParcelSpec> especificaciones = capturado.usados.stream().map(ParcelSplitter.Bin::spec).toList();
                if (!especificaciones.equals(yaCotizados)) {
                    ShippingQuote nueva = recotiza.apply(especificaciones);
                    yaCotizados = especificaciones;
                    ShippingOption otra = opcionDe(nueva, opcion, country, envio, lineas, discountCents);
                    if (otra == null) {
                        // FALLA CERRADO (revisión de seguridad, 19-dic-2026). El reparto cambió y la opción elegida
                        // ya no se cotiza para él: seguir con su importe cobraría el porte de MENOS bultos y el resto
                        // lo pondría el comercio. Se pide elegir otra opción, como cuando ningún canal la admite.
                        throw new BusinessException(ErrorCode.SHIPPING_NOT_AVAILABLE.name(),
                                "Ningún canal de transporte admite este pedido para el destino indicado.");
                    }
                    cotizacionNueva = nueva;
                    opcion = otra;
                }
            }
            int base = opcion != null ? opcion.amountUsdCents() : shippingBaseCents;
            totals = compute(country, region, discountedSubtotalCents, base, parcels, subsidy, envio);
            boolean repartoCambia = false;
            if (tope > 0 && capturado.porPeso != null) {
                List<ParcelSplitter.Bin> siguientes = RepartoPorTopeDeclarado.aplica(capturado.porPeso, tope, 0,
                        totals.shippingNetCents(), totals.customsNetCents());
                repartoCambia = !siguientes.equals(capturado.usados);
            }
            // Converge cuando ni el reparto ni el descuento por la compra cambian: el descuento real es el supuesto.
            boolean descuentoCambia = totals.descuentoCompraCents() != descuentoCompraSupuesto;
            if (!repartoCambia && !descuentoCambia) {
                break;
            }
            porteSupuesto = totals.shippingNetCents();
            arancelSupuesto = totals.customsNetCents();
            descuentoCompraSupuesto = totals.descuentoCompraCents();
            if (vuelta == MAX_VUELTAS_TOPE - 1) {
                // FALLA CERRADO: lo cobrado tiene que ser un estado convergido (los bultos contados con el mismo descuento
                // que se guarda), o la emisión repartiría distinto de lo que se cobró.
                log.warn("Reparto por tope de valor declarado sin converger en {} vueltas ({}): se rechaza",
                        MAX_VUELTAS_TOPE, country);
                throw new BusinessException(ErrorCode.SHIPPING_NOT_AVAILABLE.name(),
                        "Ningún canal de transporte admite este pedido para el destino indicado.");
            }
        }
        return new ConTope(totals, opcion, cotizacionNueva, bultos);
    }

    /** Lo que decide una vuelta del ajuste: si se repite, la iteración da vueltas en círculo. */
    private record EstadoDeEntrada(int descuentoCompraSupuesto, int porteSupuesto, int arancelSupuesto,
            List<ParcelSpec> cotizados) {
    }

    /**
     * El pedido está en el borde de la franquicia y el descuento por la compra oscila: contar la partida sube el neto por
     * encima de 150 y dejar de contarla lo baja. No se cobra un estado que no converge (los bultos se habrían contado con un
     * descuento y se guardaría otro, y la emisión repartiría distinto). Se rechaza con el MISMO error del bloqueo de aduana
     * ({@code CUSTOMS_THRESHOLD_EXCEEDED}), que es el que le dice al comprador lo que puede hacer —bajar el carrito por debajo
     * del límite— y que ya traduce el escaparate; {@code SHIPPING_NOT_AVAILABLE} le diría que no hay canal, que no es verdad.
     */
    private static RuntimeException oscilaContraLaFranquicia(String country, CheckoutTotals totals) {
        String limite = totals == null ? "" : totals.customs().deMinimisLabel();
        return new BusinessException("CUSTOMS_THRESHOLD_EXCEEDED",
                "El valor de los productos supera el límite de importación de " + country
                        + (limite == null || limite.isBlank() ? "" : " (" + limite + ")")
                        + ", por encima del cual se aplican aranceles de aduana. Reduce el carrito por debajo de ese importe"
                        + " para completar la compra.")
                .withParams(country, limite == null || limite.isBlank() ? "" : " (" + limite + ")");
    }

    /** La misma opción (por código y transportista) en la cotización repetida, o nula si ya no se ofrece. */
    private ShippingOption opcionDe(ShippingQuote nueva, ShippingOption anterior, String country, Envio envio,
            List<CustomsDutyLinesService.Line> lineas, int descuentoCents) {
        if (nueva == null || !nueva.supported() || nueva.options() == null || nueva.options().isEmpty()) {
            return null;
        }
        // Por BULTO y en neto, la misma medida que compute y la emisión.
        ShippingQuote ofrecible = ShippingOptionResolver.sin(nueva,
                opcionesQueNoAdmitenElValorPorBulto(nueva, country, lineas, descuentoCents));
        // EXACTA, nunca «la más barata»: plan, canal, transportista y envío ya están fijados con la opción elegida, y
        // caer a otra cobraría con un plan y guardaría el pedido con otro (revisión de seguridad, 19-dic-2026). En una
        // combinada, además, han de ser los mismos componentes.
        return ofrecible.options().stream().filter(o -> mismaOpcion(o, anterior)).findFirst().orElse(null);
    }

    private static boolean mismaOpcion(ShippingOption o, ShippingOption anterior) {
        if (o.code() == null || anterior.code() == null || !o.code().equalsIgnoreCase(anterior.code())) {
            return false;
        }
        if (o.carrier() == null || anterior.carrier() == null || !o.carrier().equalsIgnoreCase(anterior.carrier())) {
            return false;
        }
        if (o.esMixta() != anterior.esMixta()) {
            return false;
        }
        if (!o.esMixta()) {
            return true;
        }
        for (int i = 0; i < 2; i++) {
            if (!o.componentes().get(i).code().equalsIgnoreCase(anterior.componentes().get(i).code())) {
                return false;
            }
        }
        return true;
    }

    /** Lo que el gancho del reparto vio: los bultos por peso y los que quedaron tras el tope. */
    private static final class RepartoCapturado {
        private List<ParcelSplitter.Bin> porPeso;
        private List<ParcelSplitter.Bin> usados;

        private List<ParcelSplitter.Bin> registra(List<ParcelSplitter.Bin> porPeso, List<ParcelSplitter.Bin> usados) {
            this.porPeso = porPeso;
            this.usados = usados;
            return usados;
        }
    }

    /** El régimen del transportista que lleva el paquete; si no se sabe quién es, el del país. */
    private TaxMode regimenDe(String country, String carrier) {
        TaxMode delPais = customsValuationService.taxModeFor(country);
        return transportistas.llamado(carrier).map(transportista -> transportista.taxModeFor(country))
                // Un proveedor que no sepa contestar no puede dejar el cálculo sin régimen.
                .filter(modo -> modo != null).orElse(delPais);
    }
}
