package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.customs.application.service.CountryTaxService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.CustomsValuation;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.DutyCoverage;
import com.nx036.dropshipping.customs.application.service.DutyParcel;
import com.nx036.dropshipping.customs.domain.enums.TaxMode;
import com.nx036.dropshipping.orders.application.port.OrderCarriers;
import com.nx036.dropshipping.pricing.application.service.ProductSubsidyService;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.ParcelSpec;
import com.nx036.dropshipping.shipping.application.service.CarrierContractService;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter;
import com.nx036.dropshipping.shipping.application.service.ShippingOptionResolver;
import com.nx036.dropshipping.shipping.application.service.ShippingPlan;
import com.nx036.dropshipping.shipping.application.service.SplitByDeclaredCap;
import com.nx036.dropshipping.shipping.application.service.ValueLimitedSplit;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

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
    private final OrderCarriers carriers;
    private final CarrierContractService contract;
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
    public record ShippingCharge(String carrier, String channel, int declaredValueCents, ShippingPlan plan) {

        /** Envío junto, por una sola línea. */
        public ShippingCharge(String carrier, String channel, int declaredValueCents) {
            this(carrier, channel, declaredValueCents, null);
        }

        /** El envío de una opción: junto, o dividido si la opción es la combinación de dos líneas. */
        public static ShippingCharge de(ShippingOption option, int declaredValueCents) {
            ShippingPlan plan = ShippingPlan.de(option);
            return new ShippingCharge(option.carrier(), plan != null ? plan.generalChannel() : option.code(),
                    declaredValueCents, plan);
        }
    }

    /**
     * El IVA de ese destino antes de saber con qué transportista va. Lo usan los cupones: su importe fijo y su mínimo
     * están escritos con el IVA dentro, como los precios que ve el comprador.
     */
    @Transactional(readOnly = true)
    public SaleTax saleTaxFor(String country, String region) {
        return regimeOf(country, null).saleTax(taxService.rateBpsFor(country, region));
    }

    /**
     * Las opciones de una cotización que el contrato de su transportista no admite por valor.
     *
     * <p>Vive aquí —delegando en {@link CarrierContractService}— para que la vista previa y el cobro
     * pregunten lo mismo al mismo sitio: si cada uno retirase opciones a su manera, el comprador elegiría
     * una línea en el checkout y el cobro le aplicaría otra.
     */
    @Transactional(readOnly = true)
    public List<ShippingOption> optionsNotAcceptingValue(ShippingQuote quote, String country, int declaredValueCents) {
        return contract.thatRejectValue(quote, country, declaredValueCents);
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
            int purchaseDiscountCents,
            /** El IVA de este pedido con el transportista elegido: dentro de los precios, al recibir o ninguno. */
            SaleTax saleTax) {

        public CheckoutTotals(int shippingBaseCents, int customsHandlingCents, int shippingCents, int taxCents,
                int taxRateBps, CustomsValuation customs, int shippingSubsidyCents, int customsSubsidyCents,
                int purchaseDiscountCents) {
            this(shippingBaseCents, customsHandlingCents, shippingCents, taxCents, taxRateBps, customs,
                    shippingSubsidyCents, customsSubsidyCents, purchaseDiscountCents, SaleTax.includedAt(taxRateBps));
        }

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
            int withoutBag = Math.addExact(shippingBaseCents, customsHandlingCents);
            return withoutBag <= 0 ? 0 : (int) Math.round(subsidyCents() * 100.0 / withoutBag);
        }

        /** El mismo desglose, sin dejar comprar. */
        private CheckoutTotals asBlocked() {
            return new CheckoutTotals(shippingBaseCents, customsHandlingCents, shippingCents, taxCents, taxRateBps,
                    customs.asBlocked(), shippingSubsidyCents, customsSubsidyCents, purchaseDiscountCents, saleTax);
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
    public record Subsidy(int shippingCents, int dutyCents, BigDecimal dutyEur) {

        /** Sin el importe exacto en euros: se resta en céntimos de dólar. */
        public Subsidy(int shippingCents, int dutyCents) {
            this(shippingCents, dutyCents, null);
        }

        public static Subsidy of(ProductSubsidyService.Bags bags) {
            return new Subsidy(bags.shippingCents(), bags.dutyCents(), bags.dutyEur());
        }

        /** Sin subvención: el atajo de los llamantes y las pruebas que no la usan. */
        public static final Subsidy NONE = new Subsidy(0, 0);
    }

    /** Sin subvención. */
    @Transactional(readOnly = true)
    public CheckoutTotals compute(String country, String region, int discountedSubtotalCents, int shippingBaseCents,
            List<DutyParcel> parcels) {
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
            List<DutyParcel> parcels, Subsidy subsidy) {
        return compute(country, region, discountedSubtotalCents, shippingBaseCents, parcels, subsidy,
                (ShippingCharge) null);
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
            List<DutyParcel> parcels, Subsidy subsidy, ShippingCharge shipment) {
        String carrier = shipment == null ? null : shipment.carrier();
        TaxMode regime = regimeOf(country, carrier);
        // El contrato es POR BULTO y se mide en NETO: los bultos que llegan aquí ya llevan el valor menos el descuento que se
        // está suponiendo (ver CustomsDutyLinesService.parcelsOf). Se comprueban TODOS, como hace la emisión
        // (ShipmentChannel.verifica): el contrato tiene máximos y también mínimos (4PX: US 1, MA 5, ZA 5), y un bulto pequeño
        // incumple el mínimo aunque el mayor lo cumpla.
        String carrierCap = shipment == null ? null : rejectionOfAnyParcel(shipment, country, parcels);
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
        boolean chargedHere = regime == TaxMode.DDP;
        // El tipo tambien se anula, no solo el importe: con tipo a 20 % e importe a cero el resumen
        // pintaria una linea «IVA (20 %) 0,00», que es justo lo contrario de lo que hay que comunicar.
        SaleTax saleTax = regime.saleTax(taxService.rateBpsFor(country, region));
        int taxRateBps = saleTax.included() ? saleTax.rateBps() : 0;
        int taxCents = chargedHere ? taxService.taxCentsFor(country, region, taxableBase) : 0;

        CustomsValuation customs = customsValuationService.valuate(country, intrinsic, taxCents, parcels, regime,
                carrierCap);
        int handling = customs.handlingFeeCents();
        if (log.isDebugEnabled() && (handling > 0 || customs.deMinimisExceeded())) {
            log.debug("Despacho {}: modo={} declarado={} umbralSuperado={} recargo={}", country, customs.taxMode(),
                    customs.declaredValueCents(), customs.deMinimisExceeded(), handling);
        }
        // Bolsas estancas: cada una cubre SU concepto y como mucho lo que ese concepto cuesta. Sin
        // trasvase. Se llevan por separado además porque el resumen
        // enseña el porcentaje cubierto DE CADA UNO —«envío gratis, subsidio 100 %» y «arancel, subsidio
        // 40 %»—, y con un solo número no se puede.
        Subsidy bags = subsidy != null ? subsidy : Subsidy.NONE;
        int freightSubsidy = Math.min(Math.max(0, bags.shippingCents()), base);
        DutyCoverage duty = coverageOf(bags, handling);
        int chargedFreight = base - freightSubsidy;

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
        // LO QUE SOBRA DE LA BOLSA DEL ARANCEL VUELVE AL COMPRADOR (19-dic-2026, decisión del titular). El
        // subsidio va dentro del precio de CADA unidad, pero la aduana cobra 5 EUR por partida y bulto: con
        // tres camisetas iguales el comprador pagaba 15 EUR para un arancel de 5, y los 10 se quedaban como
        // ganancia. También sobra entero si el destino no cobra arancel aquí (envío fuera de la UE, o un
        // transportista DDU). Se descuenta ANTES del IVA —es una rebaja del precio, no del impuesto—, así que
        // el IVA baja con él y lo declarado sigue siendo lo que el comprador paga sin impuestos. Nunca pasa
        // de la mercancía: el pedido no puede quedar en negativo.
        int purchaseDiscount = Math.min(duty.leftoverCents(), intrinsic);
        if (purchaseDiscount > 0) {
            // El umbral de 150 EUR y el recargo de prepago se miden sobre la mercancía que de verdad se paga y se
            // declara: sin el descuento, un pedido legítimo podía quedar bloqueado por encima del umbral.
            //
            // OJO: aquí NO basta una vuelta. El derecho fijo por partida SÍ depende del valor del bulto (la franquicia
            // por bulto se mide sobre su valor), y los bultos de `parcels` llevan el descuento que se SUPUSO fuera.
            // Si el descuento real difiere del supuesto, quien llama (computeConTope) vuelve a repartir y a contar con
            // el real, y se queda con el estado en que la partida se cuenta si oscila.
            customs = customsValuationService.valuate(country, intrinsic - purchaseDiscount, taxCents, parcels, regime,
                    carrierCap);
            handling = customs.handlingFeeCents();
            duty = coverageOf(bags, handling);
            purchaseDiscount = Math.min(duty.leftoverCents(), intrinsic);
        }
        int chargedBase = Math.addExact(Math.addExact(intrinsic - purchaseDiscount, chargedFreight),
                duty.chargedCents());
        int taxCentsFinal = chargedBase == taxableBase || !chargedHere
                ? taxCents
                : taxService.taxCentsFor(country, region, chargedBase);

        return new CheckoutTotals(base, handling, chargedFreight + duty.chargedCents(), taxCentsFinal, taxRateBps,
                customs, freightSubsidy, handling - duty.chargedCents(), purchaseDiscount, saleTax);
    }

    /** Lo que falta o sobra del arancel. En euros si se conoce la bolsa exacta. */
    private DutyCoverage coverageOf(Subsidy bags, int handlingCents) {
        if (bags.dutyEur() != null) {
            return customsValuationService.coverage(handlingCents, bags.dutyEur(), ProductSubsidyService.DUTY_CURRENCY);
        }
        int bag = Math.max(0, bags.dutyCents());
        return new DutyCoverage(Math.max(0, handlingCents - bag), Math.max(0, bag - handlingCents));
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
    public List<ShippingOption> optionsNotAcceptingValuePerParcel(ShippingQuote quote, String country,
            List<CustomsDutyLinesService.Line> lines, int discountCents) {
        if (quote == null || quote.options() == null || quote.options().isEmpty()) {
            return List.of();
        }
        List<ShippingOption> rejected = new java.util.ArrayList<>();
        // Con el pedido ya dividido por el tope de valor, como saldrá: medir el reparto por peso quitaría opciones que valen.
        int cap = declaredCapOf(country);
        for (ShippingOption option : quote.options()) {
            ShippingPlan plan = ShippingPlan.de(option);
            String channel = plan != null ? plan.generalChannel() : option.code();
            List<DutyParcel> splitParcels = customsDutyLines.parcelsOf(lines, option.carrier(), channel, plan, country,
                    Math.max(0, discountCents), split -> SplitByDeclaredCap.applies(split, 0, cap, 0, 0).bins());
            ShippingCharge shipment = new ShippingCharge(option.carrier(), channel, 0, plan);
            if (splitParcels.stream().anyMatch(b -> rejectionByValue(shipment, country, b.valueCents()) != null)) {
                rejected.add(option);
            }
        }
        return rejected;
    }

    /** El límite del contrato que incumple ALGÚN bulto; sin bultos, el valor que traía el envío. {@code null} si todos lo cumplen. */
    private String rejectionOfAnyParcel(ShippingCharge shipment, String country, List<DutyParcel> parcels) {
        if (parcels == null || parcels.isEmpty()) {
            return rejectionByValue(shipment, country, shipment.declaredValueCents());
        }
        for (DutyParcel parcel : parcels) {
            String rejection = rejectionByValue(shipment, country, parcel.valueCents());
            if (rejection != null) {
                return rejection;
            }
        }
        return null;
    }

    /** El límite de valor del contrato que se supera, mirando la línea de cada clase si el plan es dividido. */
    private String rejectionByValue(ShippingCharge shipment, String country, int valueCents) {
        if (shipment.plan() == null) {
            return contract.rejectionByValue(shipment.carrier(), shipment.channel(), country, valueCents).orElse(null);
        }
        return java.util.stream.Stream.of(shipment.plan().generalChannel(), shipment.plan().batteryChannel())
                .map(channel -> contract.rejectionByValue(shipment.carrier(), channel, country, valueCents))
                .flatMap(java.util.Optional::stream).findFirst().orElse(null);
    }

    /** Vueltas máximas del ajuste por tope de valor declarado; en la práctica converge en 1 o 2. */
    private static final int MAX_CAP_ROUNDS = 40;

    /** Cuánto se aprieta el límite de mercancía por bulto si las cuentas dan vueltas en círculo: una parte de cada 50. */
    private static final int TIGHTENING_STEP = 50;

    /**
     * El desglose y los bultos con que se cobra, tras aplicar el tope de valor declarado.
     *
     * @param totals              el desglose, contado sobre el reparto FINAL
     * @param option              la opción de envío con su tarifa, recotizada si el reparto cambió los bultos; la
     *                            misma que se pasó si no hizo falta
     * @param quote               la cotización nueva (con todas las opciones) si hubo que repetirla; nulo si no
     * @param parcels             los bultos que salen
     * @param maxParcelValueCents mercancía máxima por bulto con la que se ha repartido; 0 = ninguna. Se guarda en el pedido
     *                            y la emisión de guías reparte con ella
     */
    public record WithLimit(CheckoutTotals totals, ShippingOption option, ShippingQuote quote, List<ParcelSpec> parcels,
            int maxParcelValueCents) {
    }

    /**
     * El desglose contando con el MISMO reparto en bultos que hará la emisión de guías, incluido el tope de
     * valor declarado por bulto (19-dic-2026).
     *
     * <p>El valor declarado de un bulto incluye el porte y los derechos que se le cobran al comprador
     * ({@link OrderDeclaredValue}); en la UE y México, si alguno llega al tope del transportista, el pedido se reparte con
     * menos mercancía por bulto ({@link SplitByDeclaredCap}), y cada bulto paga su porte y sus derechos. Eso exige recotizar
     * y volver a contar las partidas, y los totales a su vez deciden el reparto: se itera hasta que nada cambia. El límite de
     * mercancía solo baja, así que acaba.
     *
     * @param chosen  la opción cotizada; si es nula no hay nada que recotizar y se calcula una vez
     * @param quoted  los bultos con los que se cotizó {@code chosen}; si el reparto final es otro se recotiza
     * @param lines   las líneas con peso y medidas REALES
     * @param requote cotiza esos bultos; nulo = no se recotiza nunca
     */
    @Transactional(readOnly = true)
    public WithLimit computeWithCap(String country, String region, int discountedSubtotalCents, int discountCents,
            ShippingOption chosen, int shippingBaseCents, List<ParcelSpec> quoted,
            List<CustomsDutyLinesService.Line> lines, Subsidy subsidy, ShippingCharge shipment,
            Function<List<ParcelSpec>, ShippingQuote> requote) {
        int cap = declaredCapOf(country);
        String carrier = chosen != null ? chosen.carrier() : null;
        // Con plan dividido el pedido lleva DOS canales: el reparto en bultos los pide por clase, no por uno solo.
        ShippingPlan plan = shipment == null ? null : shipment.plan();
        String channel = plan != null ? plan.generalChannel() : chosen != null ? chosen.code() : null;
        ShippingOption option = chosen;
        ShippingQuote newQuote = null;
        List<ParcelSpec> alreadyQuoted = quoted;
        int maxValue = 0;
        // El descuento por la compra también baja lo que se declara: lo que el comprador paga sin impuestos. La primera
        // vuelta supone la bolsa ENTERA como descuento (y porte y arancel a cero): así lo declarado arranca por debajo
        // del real y no se divide un pedido que no hace falta dividir.
        int assumedPurchaseDiscount = Math.min(Math.max(0, subsidy == null ? 0 : subsidy.dutyCents()),
                Math.max(0, discountedSubtotalCents));
        CheckoutTotals totals = null;
        Set<EntryStatus> seen = new HashSet<>();
        for (int round = 0; round < MAX_CAP_ROUNDS; round++) {
            if (!seen.add(new EntryStatus(assumedPurchaseDiscount, maxValue))) {
                // El arancel decide el descuento y el descuento, los bultos: puede dar vueltas en círculo. Con menos mercancía
                // por bulto acaba parando. Si no se está dividiendo no hay nada que apretar.
                if (maxValue == 0) {
                    throw oscillatesAroundAllowance(country, totals);
                }
                maxValue = Math.max(1, maxValue - Math.max(1, maxValue / TIGHTENING_STEP));
            }
            CapturedSplit captured = new CapturedSplit();
            int startingLimit = maxValue;
            // parcelsOf ya entrega las unidades NETAS del descuento supuesto.
            List<DutyParcel> parcels = customsDutyLines.parcelsOf(lines, carrier, channel, plan, country,
                    discountCents + assumedPurchaseDiscount,
                    split -> captured.register(split, SplitByDeclaredCap.applies(split, startingLimit, cap, 0, 0)));
            if (captured.allocation != null) {
                maxValue = captured.allocation.maxValueCents();
                boolean allUnits = CustomsDutyLinesService.allUnitsAreSplit(lines);
                if (!allUnits && maxValue > 0) {
                    // FALLA CERRADO: los bultos no llevan todas las unidades y el porte de las que faltan lo pondría el
                    // comercio.
                    throw new BusinessException(ErrorCode.SHIPPING_NOT_AVAILABLE);
                }
                // Sin dividir por valor, la primera cotización ya cuenta todas las unidades: se conserva.
                List<ParcelSpec> specifications = allUnits ? captured.specs() : alreadyQuoted;
                if (option != null && requote != null && !specifications.equals(alreadyQuoted)) {
                    ShippingQuote newOne = requote.apply(specifications);
                    ShippingOption other = optionOf(newOne, option, country, shipment, lines, discountCents);
                    if (other == null) {
                        // FALLA CERRADO (revisión de seguridad, 19-dic-2026). El reparto cambió y la opción elegida
                        // ya no se cotiza para él: seguir con su importe cobraría el porte de MENOS bultos y el resto
                        // lo pondría el comercio. Se pide elegir otra opción, como cuando ningún canal la admite.
                        throw new BusinessException(ErrorCode.SHIPPING_NOT_AVAILABLE);
                    }
                    newQuote = newOne;
                    option = other;
                }
                alreadyQuoted = specifications;
            }
            int base = option != null ? option.amountUsdCents() : shippingBaseCents;
            totals = compute(country, region, discountedSubtotalCents, base, parcels, subsidy, shipment);
            if (cap > 0 && !CustomsDutyLinesService.allUnitsAreSplit(lines)
                    && (long) discountedSubtotalCents + totals.shippingNetCents() + totals.customsNetCents() >= cap) {
                // FALLA CERRADO: las unidades que no se reparten no se han comprobado contra el tope. Solo pasa el pedido que
                // entero, con su porte y su arancel, ya queda por debajo.
                throw new BusinessException(ErrorCode.SHIPPING_NOT_AVAILABLE);
            }
            int neededLimit = maxValue;
            if (captured.allocation != null) {
                neededLimit = SplitByDeclaredCap
                        .applies(captured.split, maxValue, cap, totals.shippingNetCents(), totals.customsNetCents())
                        .maxValueCents();
            }
            // Converge cuando ni el límite ni el descuento por la compra cambian: lo supuesto es lo real.
            if (neededLimit == maxValue && totals.purchaseDiscountCents() == assumedPurchaseDiscount) {
                return new WithLimit(blockedIfOneArticleReachesTheCap(totals, country, captured, cap), option, newQuote,
                        captured.specs(), maxValue);
            }
            maxValue = neededLimit;
            assumedPurchaseDiscount = totals.purchaseDiscountCents();
        }
        // FALLA CERRADO: lo cobrado tiene que ser un estado convergido, o la emisión repartiría distinto de lo que se cobró.
        log.warn("Reparto por tope de valor declarado sin converger en {} vueltas ({}): se rechaza", MAX_CAP_ROUNDS,
                country);
        throw new BusinessException(ErrorCode.SHIPPING_NOT_AVAILABLE);
    }

    /** El tope de valor declarado por bulto de ese destino, en céntimos USD; 0 = no tiene. */
    private int declaredCapOf(String country) {
        CustomsValuationService.DeclaredValueRule rule = customsValuationService.declaredValueRule(country);
        return rule.chargesOnDeclared() ? rule.capCents() : 0;
    }

    /**
     * Un artículo que él solo, con su porte y su arancel, llega al tope no se puede dividir: el transportista lo rechazaría
     * con el pedido ya cobrado, así que no se deja comprar.
     */
    private CheckoutTotals blockedIfOneArticleReachesTheCap(CheckoutTotals totals, String country,
            CapturedSplit captured, int cap) {
        if (totals.blocked() || captured.allocation == null || !customsValuationService.splitsOverThreshold(country)
                || !SplitByDeclaredCap.reaches(captured.allocation.bins(), cap, totals.shippingNetCents(),
                        totals.customsNetCents())) {
            return totals;
        }
        return totals.asBlocked();
    }

    /** Lo que decide una vuelta del ajuste: si se repite, la iteración da vueltas en círculo. */
    private record EntryStatus(int assumedPurchaseDiscount, int maxValueCents) {
    }

    /**
     * El pedido está en el borde de la franquicia y el descuento por la compra oscila: contar la partida sube el neto por
     * encima de 150 y dejar de contarla lo baja. No se cobra un estado que no converge. Se rechaza con el MISMO error del
     * bloqueo de aduana ({@code CUSTOMS_THRESHOLD_EXCEEDED}), que es el que le dice al comprador lo que puede hacer —bajar el
     * carrito por debajo del límite— y que ya traduce el escaparate; {@code SHIPPING_NOT_AVAILABLE} le diría que no hay
     * canal, que no es verdad.
     */
    private static RuntimeException oscillatesAroundAllowance(String country, CheckoutTotals totals) {
        String limit = totals == null ? "" : totals.customs().deMinimisLabel();
        return new BusinessException(ErrorCode.CUSTOMS_THRESHOLD_EXCEEDED, country,
                limit == null || limit.isBlank() ? "" : " (" + limit + ")");
    }

    /** La misma opción (por código y transportista) en la cotización repetida, o nula si ya no se ofrece. */
    private ShippingOption optionOf(ShippingQuote newOne, ShippingOption previous, String country,
            ShippingCharge shipment, List<CustomsDutyLinesService.Line> lines, int discountCents) {
        if (newOne == null || !newOne.supported() || newOne.options() == null || newOne.options().isEmpty()) {
            return null;
        }
        // Por BULTO y en neto, la misma medida que compute y la emisión.
        ShippingQuote offerable = ShippingOptionResolver.without(newOne,
                optionsNotAcceptingValuePerParcel(newOne, country, lines, discountCents));
        // EXACTA, nunca «la más barata»: plan, canal, transportista y envío ya están fijados con la opción elegida, y
        // caer a otra cobraría con un plan y guardaría el pedido con otro (revisión de seguridad, 19-dic-2026). En una
        // combinada, además, han de ser los mismos componentes.
        return offerable.options().stream().filter(o -> sameOption(o, previous)).findFirst().orElse(null);
    }

    private static boolean sameOption(ShippingOption o, ShippingOption previous) {
        if (o.code() == null || previous.code() == null || !o.code().equalsIgnoreCase(previous.code())) {
            return false;
        }
        if (o.carrier() == null || previous.carrier() == null || !o.carrier().equalsIgnoreCase(previous.carrier())) {
            return false;
        }
        if (o.isMixed() != previous.isMixed()) {
            return false;
        }
        if (!o.isMixed()) {
            return true;
        }
        for (int i = 0; i < 2; i++) {
            if (!o.components().get(i).code().equalsIgnoreCase(previous.components().get(i).code())) {
                return false;
            }
        }
        return true;
    }

    /** Lo que se vio al repartir: cómo se vuelve a repartir y los bultos que han salido. Vacío si no hay mercancía. */
    private static final class CapturedSplit {
        private ValueLimitedSplit split;
        private SplitByDeclaredCap.Allocation allocation;

        private List<ParcelSplitter.Bin> register(ValueLimitedSplit newSplit, SplitByDeclaredCap.Allocation result) {
            split = newSplit;
            allocation = result;
            return result.bins();
        }

        private List<ParcelSpec> specs() {
            return allocation == null ? List.of() : allocation.bins().stream().map(ParcelSplitter.Bin::spec).toList();
        }
    }

    /** El régimen del transportista que lleva el paquete; si no se sabe quién es, el del país. */
    private TaxMode regimeOf(String country, String carrier) {
        TaxMode ofCountry = customsValuationService.taxModeFor(country);
        return carriers.taxModeOf(carrier, country)
                // Un proveedor que no sepa contestar no puede dejar el cálculo sin régimen.
                .filter(mode -> mode != null).orElse(ofCountry);
    }
}
