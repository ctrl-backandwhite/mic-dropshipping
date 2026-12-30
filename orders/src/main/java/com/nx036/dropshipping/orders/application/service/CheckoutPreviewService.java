package com.nx036.dropshipping.orders.application.service;

import com.nx036.dropshipping.catalog.application.service.ProductWeight;
import com.nx036.dropshipping.catalog.domain.model.PricedAmount;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductPriceTierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductPriceTierRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CustomsDeclarationGroupService;
import com.nx036.dropshipping.orders.application.port.ReferralProgram;
import com.nx036.dropshipping.orders.application.usecase.impl.OrderUseCaseImpl;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.pricing.application.service.ProductSubsidyService;
import com.nx036.dropshipping.pricing.application.service.PromotionService;
import com.nx036.dropshipping.pricing.domain.enums.CouponMessage;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.ParcelSpec;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import com.nx036.dropshipping.shipping.application.service.ParcelAggregator;
import com.nx036.dropshipping.shipping.application.service.ShippingOptionResolver;
import com.nx036.dropshipping.shipping.application.service.ShippingQuoteService;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Vista previa del checkout: lo que verá el comprador antes de pagar (subtotal, descuento de referido,
 * envío, impuesto y total), en su divisa y ya formateado.
 *
 * <p>Estaba dentro del endpoint de cotización. Es el cálculo más delicado de la aplicación —si la
 * previsualización no coincide al céntimo con el cobro, el cliente ve un importe y se le cobra otro— y
 * los redondeos están alineados a propósito con el carrito, el detalle del pedido, la lista y la factura.
 * Por eso vive en un servicio, junto al resto del cálculo de dinero, y no en la capa HTTP.
 */
@Service
@RequiredArgsConstructor
public class CheckoutPreviewService {

    /**
     * Tope de unidades por línea, el MISMO que aplica el checkout al cobrar
     * ({@code OrderUseCaseImpl.MAX_LINE_QUANTITY}). Sin acotar, una cantidad enorme desbordaba el entero
     * y la base del impuesto salía negativa: el preview mostraba 0 de IVA y el cobro real no.
     */
    private static final int MAX_LINE_QUANTITY = 100_000;

    /** Una línea a previsualizar. */
    public record Line(UUID productId, UUID variantId, int quantity) {
    }

    /**
     * Una línea ya cotizada, tal como se enseña en el resumen del checkout.
     *
     * <p>Lleva las DOS cifras a propósito: el unitario, que es el precio que el cliente eligió y
     * reconoce, y el importe de la línea, que es lo que de verdad entra en el subtotal. Desde que el
     * importe se calcula multiplicando en dólares y convirtiendo al final (ver {@link OrderAmounts}), el
     * unitario mostrado por la cantidad ya no tiene por qué dar el importe de la línea: 0,14 € la unidad
     * por 100 unidades no son 14,00 € sino 13,80 €. Publicar sólo el unitario dejaría al cliente con unas
     * cuentas que no le cuadran; publicando los dos, sumar lo que se ve da el total que se paga.
     */
    public record PreviewLine(UUID productId, UUID variantId, int quantity, BigDecimal unitDisplay,
            String unitFormatted, BigDecimal lineSubtotalDisplay, String lineSubtotalFormatted) {
    }

    /** Desglose ya resuelto, en céntimos USD canónicos y en la divisa que ve el comprador. */
    public record Preview(ShippingQuote quote, int subtotalUsdCents, int discountUsdCents, int shippingUsdCents,
            int taxUsdCents, int taxRateBps, BigDecimal subtotalDisplay, BigDecimal discountDisplay,
            BigDecimal shippingDisplay, BigDecimal taxDisplay, BigDecimal totalDisplay,
            CheckoutTotalsService.CheckoutTotals totals,
            /** Cupón aplicado, o el motivo por el que no vale. Nulo cuando no se ha metido ninguno. */
            String couponCode, String couponError, UUID couponId,
            /** Las líneas con su importe, para que el resumen que se pinta sume el subtotal. */
            List<PreviewLine> lines,
            /**
             * La forma de envío con la que está calculado ESTE desglose: la que eligió el cliente si
             * sigue cotizando, y si no la más barata. Se publica para que el checkout marque la que de
             * verdad se está cobrando en vez de dejar señalada una que ya no vale. Nula cuando la
             * tarifa sale de la tabla de zonas: ahí no hay entre qué elegir.
             */
            ShippingOption shippingOption,
            /**
             * La bolsa de envío ENTERA de la cesta, no lo gastado de ella en la opción aplicada (eso es
             * {@code totals.shippingSubsidyCents()}). Hace falta entera para decir cuánto se pagaría por
             * cada una de las OTRAS opciones: una más cara puede gastar más bolsa que la aplicada.
             */
            int shippingBagUsdCents,
            /**
             * «Descuento por tu compra» en la divisa del comprador: lo que sobró de la subvención del arancel
             * ({@code totals.descuentoCompraCents()}). Va aparte del descuento de cupón o referido
             * ({@code discountDisplay}) y el total ya lo resta.
             */
            BigDecimal purchaseDiscountDisplay,
            /** Lo que se calcula que pagará de IVA al recibir. Fuera del total; cero si va dentro de los precios. */
            BigDecimal estimatedTaxDisplay,
            /** Lo que se cobraría, en céntimos de dólar: el mismo total que tendrá el pedido. */
            int totalUsdCents,
            /** El arancel que paga el comprador, a su importe oficial: su IVA va en las líneas. */
            BigDecimal customsDutyDisplay,
            /** Lo mismo que {@code purchaseDiscountDisplay}, en céntimos de dólar. */
            int purchaseDiscountUsdCents,
            /** Los paquetes en los que viaja, los mismos que se emitirán. Vacío si no se puede enviar. */
            List<ParcelSpec> parcels) {

        /** Sin descuento por la compra. */
        public Preview(ShippingQuote quote, int subtotalUsdCents, int discountUsdCents, int shippingUsdCents,
                int taxUsdCents, int taxRateBps, BigDecimal subtotalDisplay, BigDecimal discountDisplay,
                BigDecimal shippingDisplay, BigDecimal taxDisplay, BigDecimal totalDisplay,
                CheckoutTotalsService.CheckoutTotals totals, String couponCode, String couponError, UUID couponId,
                List<PreviewLine> lines, ShippingOption shippingOption, int shippingBagUsdCents) {
            this(quote, subtotalUsdCents, discountUsdCents, shippingUsdCents, taxUsdCents, taxRateBps, subtotalDisplay,
                    discountDisplay, shippingDisplay, taxDisplay, totalDisplay, totals, couponCode, couponError,
                    couponId, lines, shippingOption, shippingBagUsdCents, BigDecimal.ZERO, BigDecimal.ZERO,
                    Math.addExact(Math.addExact(subtotalUsdCents - discountUsdCents, shippingUsdCents), taxUsdCents),
                    BigDecimal.ZERO, 0, List.of());
        }

        /** Sin cupón: el resto del sistema no tiene por qué pasar tres nulos. */
        public Preview(ShippingQuote quote, int subtotalUsdCents, int discountUsdCents, int shippingUsdCents,
                int taxUsdCents, int taxRateBps, BigDecimal subtotalDisplay, BigDecimal discountDisplay,
                BigDecimal shippingDisplay, BigDecimal taxDisplay, BigDecimal totalDisplay,
                CheckoutTotalsService.CheckoutTotals totals) {
            this(quote, subtotalUsdCents, discountUsdCents, shippingUsdCents, taxUsdCents, taxRateBps, subtotalDisplay,
                    discountDisplay, shippingDisplay, taxDisplay, totalDisplay, totals, null, null, null, List.of(),
                    null, 0);
        }
    }

    private final ShippingQuoteService shippingQuoteService;
    private final CheckoutTotalsService checkoutTotalsService;
    private final ProductSubsidyService productSubsidyService;
    private final PricingService pricingService;
    private final CurrencyRateService currencyService;
    private final ProductRepository productRepository;
    /** Los tramos por cantidad: la vista previa tiene que anunciar el precio que se va a cobrar. */
    private final ProductPriceTierRepository priceTierRepository;
    private final CustomsDutyLinesService customsDutyLinesService;
    private final ReferralProgram referralProgram;
    private final PromotionService promotionService;
    /** La cuenta del pedido: el importe de línea lo decide ELLA, no esta clase (ver {@link OrderAmounts}). */
    private final OrderAmounts orderAmounts;
    /** De dónde sale la descripción con la que se declarará cada línea: el grupo aprobado, o el título. */
    private final CustomsDeclarationGroupService declarationGroups;

    /**
     * Calcula el desglose del checkout para un carrito, destino y comprador dados.
     *
     * @param userId comprador autenticado, o {@code null} si es anónimo (entonces no hay descuento de
     *        referido, igual que en el cobro).
     */
    @Transactional(readOnly = true)
    public Preview compute(String country, String region, List<Line> items, UUID userId) {
        return compute(country, region, items, userId, null);
    }

    /**
     * Vista previa del checkout, con cupón opcional.
     *
     * <p>El cupón NO se suma a la rebaja que ya lleve el producto: se compara con ella y gana el mayor
     * descuento, que es la regla del sistema. Encadenarlos daría un porcentaje que nadie ha decidido.
     */
    public Preview compute(String country, String region, List<Line> items, UUID userId, String couponCode) {
        return compute(country, region, items, userId, couponCode, null, null);
    }

    /**
     * Vista previa del checkout con la forma de envío que el cliente ha elegido.
     *
     * <p>El envío entra en la base del impuesto, así que el desglose entero depende de qué canal se
     * aplique: se resuelve aquí y no restando en el navegador. El código llega del cliente y se
     * revalida contra la cotización recién hecha, con el MISMO criterio que el cobro
     * ({@link ShippingOptionResolver}): un canal que ya no cotiza se ignora y se cae a la más barata,
     * en vez de tumbar la compra por algo que cambió mientras el cliente rellenaba la dirección.
     *
     * @param shippingOptionCode canal elegido en el checkout; nulo o desconocido = el más barato
     * @param shippingCarrier    transportista de la opción elegida; nulo = se casa solo por código
     */
    public Preview compute(String country, String region, List<Line> items, UUID userId, String couponCode,
            String shippingOptionCode, String shippingCarrier) {
        List<Line> lines = items == null ? List.of() : items;
        // Las líneas de aduana (con el valor de cada unidad) se calculan ANTES de cotizar: el reparto en
        // bultos parte también por valor (tope del transportista por bulto), y la cotización tiene que
        // repartir igual que la aduana y que la emisión de guías.
        Map<Line, Integer> valuePerLine = new java.util.IdentityHashMap<>();
        List<CustomsDutyLinesService.Line> customsLines = customsLines(lines, country, valuePerLine);
        ShippingQuote quote = shippingQuoteService.quote(country,
                lines.stream().map(i -> new ShippingQuoteService.Line(i.productId(), i.variantId(), i.quantity(),
                        valuePerLine.getOrDefault(i, 0))).toList());

        // Subtotal en CÉNTIMOS USD (canónico, para el descuento y la base del IVA), y subtotal en la
        // MONEDA MOSTRADA como SUMA DE LOS IMPORTES DE LÍNEA, cada uno calculado por OrderAmounts —el
        // mismo servicio que usa el cobro real, el carrito (/cart-quote), la ficha del pedido y la
        // factura—. Con la cuenta escrita en un solo sitio, la vista previa y el cargo no pueden
        // separarse ni un céntimo.
        String displayCode = CurrencyHolder.get();
        int subtotalUsdCents = 0;
        // Subtotal SIN rebajas: la referencia contra la que se mide el cupón.
        int grossSubtotalUsdCents = 0;
        // Gross por producto: base para acotar un cupón PRODUCT/CATEGORY solo a las líneas que alcanza
        // (igual que en el cobro real, para que preview y cargo coincidan).
        Map<UUID, Integer> grossByProduct = new HashMap<>();
        /** Margen de ganancia por producto, en céntimos: el techo de lo que el cupón puede descontar. */
        Map<UUID, Integer> marginByProduct = new HashMap<>();
        // Unidades de cada producto en TODA la compra, para resolver el tramo por cantidad igual que lo
        // resuelven la cesta y el cobro. Contar por línea daría un precio distinto en cada pantalla.
        Map<UUID, Integer> unitsPerProduct = new HashMap<>();
        for (Line it : lines) {
            if (it != null && it.productId() != null) {
                unitsPerProduct.merge(it.productId(), Math.clamp(it.quantity(), 1, MAX_LINE_QUANTITY), Integer::sum);
            }
        }
        // Las escaleras de todos los productos de golpe: una consulta en vez de una por línea.
        Map<UUID, List<ProductPriceTierEntity>> ladders = unitsPerProduct.isEmpty()
                ? Map.of()
                : priceTierRepository.findByProductIdInOrderByMinQtyAsc(unitsPerProduct.keySet()).stream()
                        .collect(Collectors.groupingBy(x -> x.getProduct().getId()));
        // Subtotal que admite descuento: sin las lineas cobradas a precio de mayoreo. Base del descuento
        // de referido, por la misma regla que deja el cupon fuera del mayoreo.
        int discountableSubtotalUsdCents = 0;
        List<Charged> charged = new ArrayList<>();
        for (Line it : lines) {
            Integer unitCents = unitPriceUsdCents(it, unitsPerProduct, ladders);
            if (unitCents == null) {
                continue;
            }
            int qty = Math.clamp(it.quantity(), 1, MAX_LINE_QUANTITY);
            subtotalUsdCents = Math.addExact(subtotalUsdCents, Math.multiplyExact(unitCents, qty));
            Integer originalCents = unitOriginalUsdCents(it, unitsPerProduct, ladders);
            int lineGross = Math.multiplyExact(originalCents != null ? originalCents : unitCents, qty);
            grossSubtotalUsdCents = Math.addExact(grossSubtotalUsdCents, lineGross);
            // REGLA DEL TITULAR (25-sep-2026): los descuentos son del precio unitario. Una linea a
            // precio de mayoreo no entra en el alcance del cupon ni en la base del referido, y se deja
            // FUERA del mapa -no a cero- para que un cupon que solo alcance lineas de mayoreo no
            // descuente nada en vez de descontar sobre las demas. Mismo criterio que el cobro real
            // (OrderUseCaseImpl): si la vista previa y el cargo no contaran igual, se enseñaria un total
            // y se cobraria otro.
            boolean wholesale = it.productId() != null && pricingService.isWholesalePrice(
                    ladders.getOrDefault(it.productId(), List.of()), unitsPerProduct.getOrDefault(it.productId(), qty));
            if (!wholesale) {
                discountableSubtotalUsdCents = Math.addExact(discountableSubtotalUsdCents,
                        Math.multiplyExact(unitCents, qty));
            }
            if (it.productId() != null && !wholesale) {
                grossByProduct.merge(it.productId(), lineGross, Integer::sum);
                marginByProduct.merge(it.productId(), marginUsdCents(it, qty, unitsPerProduct, ladders), Integer::sum);
            }
            // REGLA (14-ago-2026): el importe de la línea se obtiene multiplicando en DÓLARES y
            // convirtiendo al final, no multiplicando el unitario ya redondeado. Antes se hacía al revés
            // —se sumaba displayAmount × cantidad— para que el resumen del checkout cuadrase con lo que
            // el carrito enseñaba unidad a unidad; el problema es que el redondeo del unitario se
            // multiplicaba con él: 0,15 $ al cambio 0,92 son 0,138 €, en pantalla 0,14 €, y por 100
            // unidades salían 14,00 € en vez de los 13,80 € que valen 15,00 $. Un 1,45 % de más, cobrado
            // de verdad por la pasarela.
            //
            // El riesgo que motivaba el diseño anterior sigue siendo real: si el cliente multiplica el
            // unitario que ve, no le da el subtotal. Por eso el importe de línea deja de ser un cálculo
            // implícito y se PUBLICA junto al unitario (PreviewLine): el resumen enseña «0,14 € /ud ·
            // 13,80 €» y sumando lo que se ve se llega exactamente al total que se cobra.
            charged.add(new Charged(it, unitCents, qty, uncoveredDutyCents(it, country)));
        }

        // Descuento de referido del COMPRADOR (10% del subtotal de producto) si tiene atribución de
        // afiliado viva y NO es su propio código. Mismo cálculo que el pedido (ReferralProgram),
        // para que el total mostrado coincida al céntimo con lo que se cobra. Anónimo → sin descuento.
        int discountUsdCents = (int) referralProgram.referralDiscountCents(userId, discountableSubtotalUsdCents);
        // El cupón compite con el descuento de referido y con la rebaja que el producto ya trae: se
        // queda el MAYOR, nunca la suma. El subtotal aquí ya viene con la rebaja automática aplicada,
        // así que el cupón se mide sobre el importe SIN rebajar para que la comparación sea justa.
        String couponError = null;
        UUID couponId = null;
        if (couponCode != null && !couponCode.isBlank()) {
            SaleTax destinationTax = checkoutTotalsService.saleTaxFor(country, region);
            PromotionService.CouponCheck check = promotionService.checkCoupon(couponCode, userId,
                    OrderAmounts.shownGoodsCents(chargedLines(charged), destinationTax));
            if (!check.valid()) {
                couponError = check.reason();
            } else {
                // Lo que la promoción del producto YA está descontando. Sin medirlo, el cupón se
                // aplicaría encima del precio rebajado y los dos se acumularían.
                int alreadyOff = Math.max(0, grossSubtotalUsdCents - subtotalUsdCents);
                // ALCANCE del cupón: solo descuenta sobre las líneas que alcanza (todo si es global).
                int base = promotionService.reachableGrossCents(check.promotion(), grossByProduct);
                // EL TECHO: ni un céntimo más que el margen de las líneas que alcanza (28-sep-2026).
                // Sin él, un cupón de porcentaje alto vendía por debajo del precio base. El MISMO
                // cálculo que hace el cobro en OrderUseCaseImpl: si los dos se separan, se enseña un
                // total y se cobra otro, que es el fallo que esta duplicación existe para evitar.
                int ceiling = promotionService.reachableGrossCents(check.promotion(), marginByProduct);
                int couponCents = OrderUseCaseImpl.couponCappedToMargin(
                        OrderUseCaseImpl.couponDiscountCents(check.promotion(), base, destinationTax), ceiling);
                if (base == 0) {
                    // El cupón no alcanza NADA de este carrito. Hace falta decirlo con estas palabras y
                    // no dejar que caiga al «ya tienes un descuento mejor» de más abajo, que es lo que
                    // pasaba: con todas las líneas a precio de mayoreo el cliente leía que tenía un
                    // descuento mejor aplicado cuando no tenía ninguno, y volvía a intentarlo con otro
                    // código pensando que el suyo estaba caducado.
                    couponError = CouponMessage.COUPON_NOT_ON_WHOLESALE.of(LocaleHolder.get());
                } else if (couponCents > Math.max(alreadyOff, discountUsdCents)) {
                    // El cupón gana: sustituye a la rebaja, no se suma. El descuento que se aplica es
                    // solo la DIFERENCIA, porque la rebaja ya está descontada del precio de línea.
                    discountUsdCents = couponCents - alreadyOff;
                    couponId = check.promotion().getId();
                } else {
                    // El cupón es peor que lo que ya tenía: se avisa en vez de aplicarlo en silencio,
                    // o el cliente cree que no se ha canjeado.
                    couponError = CouponMessage.COUPON_BETTER_DISCOUNT_APPLIED.of(LocaleHolder.get());
                }
            }
        }
        int discountedSubtotalUsdCents = subtotalUsdCents - discountUsdCents;

        // La forma de envío que se está cotizando: la elegida si sigue viva, si no la más barata. Su
        // tarifa manda sobre la de la cotización, que es siempre la de la opción más barata.
        // Antes de elegir se retiran las líneas cuyo transportista no acepta el valor de este pedido: el
        // tope es del contrato de cada uno, así que con dos puede caer una y quedar la otra.
        // El tope del contrato es POR BULTO y del valor que el comprador PAGA: el filtro mide cada bulto en neto de lo que ya
        // se conoce (cupón o referido), sin restar la bolsa del arancel, igual que el cobro.
        ProductSubsidyService.Bags bags = productSubsidyService.bagsFor(unitsOfLines(items));
        int discountedOrderValue = discountedSubtotalUsdCents;
        ShippingQuote offerable = ShippingOptionResolver.without(quote, checkoutTotalsService
                .optionsNotAcceptingValuePerParcel(quote, country, customsLines, discountUsdCents));
        // Una combinada pedida que la cotización no ofrece se rechaza, igual que en el cobro: nunca se cae a otra.
        ShippingOptionResolver.requireRequestedCombination(offerable, shippingOptionCode);
        ShippingOption shippingOption = ShippingOptionResolver.resolve(offerable, shippingOptionCode, shippingCarrier);
        int shippingBaseUsdCents = quote.supported()
                ? (shippingOption != null ? shippingOption.amountUsdCents() : quote.amountUsdCents())
                : 0;
        // Bultos con sus partidas arancelarias: el derecho fijo de la UE se cobra por línea de declaración
        // dentro de cada bulto, no por producto ni por unidad (ver CustomsDutyLinesService).
        // Con el canal que se está cotizando: el peso máximo por bulto lo fija el par (canal, país), así
        // que la vista previa tiene que repartir igual que después el despacho o el derecho por partida
        // mostrado y el liquidado contarían bultos distintos.
        // Y con SU transportista: dos transportistas pueden tener canales con el mismo código y límites
        // distintos, así que el canal suelto no identifica el tope de peso.
        // Impuesto + despacho aduanero por el MISMO servicio que usa el cobro (CheckoutTotalsService), para
        // que el desglose mostrado coincida al céntimo con el pedido. Con el MISMO reparto en bultos que el
        // cobro y la emisión, incluido el tope de valor declarado: si un bulto con su porte y sus derechos
        // llegara al tope del transportista se parte y se recotiza.
        List<ShippingQuoteService.Line> shippingLines = lines.stream()
                .map(i -> new ShippingQuoteService.Line(i.productId(), i.variantId(), i.quantity(),
                        valuePerLine.getOrDefault(i, 0)))
                .toList();
        boolean splitShipping = shippingOption != null && shippingOption.isMixed();
        CheckoutTotalsService.WithLimit withCap = checkoutTotalsService.computeWithCap(country, region,
                discountedSubtotalUsdCents, discountUsdCents, shippingOption, shippingBaseUsdCents,
                shippingQuoteService.parcelsOf(country, shippingLines, splitShipping), customsLines,
                CheckoutTotalsService.Subsidy.of(bags),
                // La opción cotizada: su transportista decide si el impuesto se cobra aquí, y su contrato
                // si acepta este valor declarado.
                shippingOption == null
                        ? null
                        : CheckoutTotalsService.ShippingCharge.de(shippingOption, discountedOrderValue),
                parcels -> splitShipping
                        ? shippingQuoteService.quoteSplitParcels(country, parcels, shippingLines)
                        : shippingQuoteService.quoteParcels(country, parcels, shippingLines));
        CheckoutTotalsService.CheckoutTotals totals = withCap.totals();
        if (withCap.quote() != null) {
            quote = withOtherFamily(withCap.quote(), quote, splitShipping);
        }
        if (withCap.option() != null) {
            shippingOption = withCap.option();
        }

        // Los importes que se enseñan los hace OrderAmounts, la misma cuenta con la que se cobrará el pedido: cada uno
        // lleva el IVA dentro si le toca, y el total es la suma de lo que se ve.
        SaleTax saleTax = totals.saleTax();
        OrderAmounts.Charge charge = new OrderAmounts.Charge(chargedLines(charged), subtotalUsdCents,
                Math.addExact(discountUsdCents, totals.purchaseDiscountCents()), totals.purchaseDiscountCents(),
                totals.shippingCents(), totals.customsNetCents(), totals.taxCents(), saleTax);
        OrderAmounts.Breakdown amounts = orderAmounts.of(charge, displayCode);
        List<PreviewLine> previewLines = charged.stream()
                .map(c -> previewLine(c, saleTax, displayCode, unitsPerProduct, ladders)).toList();

        return new Preview(quote, subtotalUsdCents, discountUsdCents, totals.shippingCents(), totals.taxCents(),
                totals.taxRateBps(), amounts.subtotal(), amounts.discount().subtract(amounts.purchaseDiscount()),
                amounts.shipping().add(amounts.customsDuty()), amounts.tax(), amounts.total(), totals,
                couponId != null ? couponCode.trim().toUpperCase(Locale.ROOT) : null, couponError, couponId,
                previewLines, shippingOption, Math.max(0, bags.shippingCents()), amounts.purchaseDiscount(),
                amounts.estimatedTax(), charge.totalCents(), amounts.customsDuty(),
                amounts.purchaseDiscount().signum() == 0 ? 0 : charge.shownPurchaseDiscountCents(), withCap.parcels());
    }

    private static List<OrderAmounts.ChargedLine> chargedLines(List<Charged> charged) {
        return charged.stream().map(Charged::line).toList();
    }

    /** El arancel de cada unidad que su precio no cubre, con el país de ENTREGA: el mismo que guardará el pedido. */
    private int uncoveredDutyCents(Line it, String country) {
        ProductEntity p = productRepository.findById(it.productId()).orElse(null);
        return productSubsidyService.uncoveredDutyCents(p, country, PricingCountryHolder.get());
    }

    /** Una línea ya tarificada: lo pedido, su precio en céntimos de dólar sin IVA y las unidades que se cobran. */
    private record Charged(Line requested, int unitCents, int quantity, int uncoveredDutyCents) {

        OrderAmounts.ChargedLine line() {
            return new OrderAmounts.ChargedLine(unitCents, quantity, uncoveredDutyCents);
        }
    }

    /**
     * La línea tal como se enseña. El importe sale de multiplicar en dólares y convertir al final (ver
     * {@link OrderAmounts}), así que puede no dar el unitario por la cantidad: por eso se publican los dos.
     */
    private PreviewLine previewLine(Charged c, SaleTax saleTax, String currency, Map<UUID, Integer> unitsPerProduct,
            Map<UUID, List<ProductPriceTierEntity>> ladders) {
        BigDecimal unit = unitPriceDisplay(c, saleTax, currency, unitsPerProduct, ladders);
        BigDecimal subtotal = orderAmounts.lineSubtotal(c.line(), saleTax, currency);
        return new PreviewLine(c.requested().productId(), c.requested().variantId(), c.quantity(), unit,
                currencyService.formatDisplay(unit, currency), subtotal,
                currencyService.formatDisplay(subtotal, currency));
    }

    /**
     * Precio unitario de la línea en céntimos USD, o {@code null} si la línea no es facturable: llegó
     * vacía, el producto ya no existe o no tiene precio de venta. Devolver {@code null} (y no cero) es
     * deliberado: una línea sin precio se OMITE del desglose, mientras que un cero sí sumaría al carrito.
     */
    /**
     * Precio unitario SIN la rebaja automática.
     *
     * <p>Hace falta para saber cuánto está descontando ya la promoción del producto: sin ese dato, un
     * cupón se aplicaría ENCIMA del precio rebajado y los dos descuentos se acumularían, que es justo
     * lo que la regla prohíbe.
     */
    private Integer unitOriginalUsdCents(Line it, Map<UUID, Integer> unitsPerProduct,
            Map<UUID, List<ProductPriceTierEntity>> ladders) {
        if (it == null || it.productId() == null) {
            return null;
        }
        ProductEntity p = productRepository.findById(it.productId()).orElse(null);
        if (p == null) {
            return null;
        }
        ProductVariantEntity v = it.variantId() == null
                ? null
                : p.getVariants().stream().filter(x -> it.variantId().equals(x.getId())).findFirst().orElse(null);
        PricedAmount priced = withTier(p, v, it, unitsPerProduct, ladders);
        BigDecimal original = priced.originalRetailUsd() != null ? priced.originalRetailUsd() : priced.retailUsd();
        return original == null ? null : original.setScale(2, RoundingMode.HALF_UP).movePointRight(2).intValueExact();
    }

    /**
     * Los productos de las líneas CON SU CANTIDAD: el subsidio va en el precio de cada unidad y la bolsa
     * cuenta el de cada una (13-dic-2026).
     */
    private List<ProductSubsidyService.Units> unitsOfLines(List<Line> items) {
        List<ProductSubsidyService.Units> out = new ArrayList<>();
        for (Line it : items) {
            if (it == null || it.productId() == null) {
                continue;
            }
            ProductEntity p = productRepository.findById(it.productId()).orElse(null);
            if (p != null) {
                // La misma cantidad acotada con la que se suma el subtotal.
                out.add(new ProductSubsidyService.Units(p, Math.clamp(it.quantity(), 1, MAX_LINE_QUANTITY)));
            }
        }
        return out;
    }

    /** Un importe en dólares a céntimos, con el redondeo de siempre. Nulo cuenta como cero. */
    private static int cents(BigDecimal usd) {
        return usd == null ? 0 : usd.setScale(2, RoundingMode.HALF_UP).movePointRight(2).intValueExact();
    }

    /**
     * El MARGEN DE GANANCIA de una línea, en céntimos de dólar: el techo de lo que un cupón puede
     * descontarle sin bajar del precio base (28-sep-2026).
     *
     * <p>Se tarifica por la MISMA puerta que el precio unitario —{@code conTramo}— para que el techo
     * y el importe salgan del mismo cálculo. Si se midieran por vías distintas, bastaría con que una
     * cambiara para que el checkout enseñara un descuento que el cobro no aplica.
     *
     * <p>Sin margen devuelve cero, y entonces el cupón no descuenta nada en esa línea: es la misma
     * regla que ya cumplen las campañas —«si no tiene margen no se puede rebajar»—.
     */
    private int marginUsdCents(Line it, int quantity, Map<UUID, Integer> unitsPerProduct,
            Map<UUID, List<ProductPriceTierEntity>> ladders) {
        if (it == null || it.productId() == null) {
            return 0;
        }
        ProductEntity p = productRepository.findById(it.productId()).orElse(null);
        if (p == null) {
            return 0;
        }
        ProductVariantEntity v = it.variantId() == null
                ? null
                : p.getVariants().stream().filter(x -> it.variantId().equals(x.getId())).findFirst().orElse(null);
        BigDecimal margin = withTier(p, v, it, unitsPerProduct, ladders).profitMarginUsd();
        if (margin == null || margin.signum() <= 0) {
            return 0;
        }
        return margin.multiply(BigDecimal.valueOf(quantity)).movePointRight(2).setScale(0, RoundingMode.DOWN)
                .intValue();
    }

    private Integer unitPriceUsdCents(Line it, Map<UUID, Integer> unitsPerProduct,
            Map<UUID, List<ProductPriceTierEntity>> ladders) {
        if (it == null || it.productId() == null) {
            return null;
        }
        ProductEntity p = productRepository.findById(it.productId()).orElse(null);
        if (p == null) {
            return null;
        }
        ProductVariantEntity v = it.variantId() == null
                ? null
                : p.getVariants().stream().filter(x -> it.variantId().equals(x.getId())).findFirst().orElse(null);
        BigDecimal retail = withTier(p, v, it, unitsPerProduct, ladders).retailUsd();
        if (retail == null) {
            return null;
        }
        // HALF_UP (céntimo más cercano) — el MISMO redondeo que el catálogo y que el pedido
        // (OrderUseCaseImpl), para que catálogo == carrito == preview == cobro, sin descuadre de 1 cént.
        return retail.setScale(2, RoundingMode.HALF_UP).movePointRight(2).intValueExact();
    }

    /**
     * Precio unitario EN LA MONEDA DEL CLIENTE. Es el de la ficha, salvo que el IVA del destino no sea el mismo con el
     * que se enseñó: quien mira desde España y envía a Colombia tiene que ver el precio sin él.
     */
    private BigDecimal unitPriceDisplay(Charged c, SaleTax saleTax, String currency, Map<UUID, Integer> unitsPerProduct,
            Map<UUID, List<ProductPriceTierEntity>> ladders) {
        Line it = c.requested();
        ProductEntity p = productRepository.findById(it.productId()).orElseThrow();
        ProductVariantEntity v = it.variantId() == null
                ? null
                : p.getVariants().stream().filter(x -> it.variantId().equals(x.getId())).findFirst().orElse(null);
        PricedAmount priced = withTier(p, v, it, unitsPerProduct, ladders);
        boolean sameAsSheet = !saleTax.included() && !priced.saleTax().included();
        return sameAsSheet
                ? priced.displayAmount()
                : orderAmounts.unitPrice(c.unitCents(), c.uncoveredDutyCents(), saleTax, currency);
    }

    /**
     * El precio con el tramo por cantidad que le toca a este producto en esta compra.
     *
     * <p>Los tres ayudantes de arriba lo piden por aquí para que la vista previa tarifique EXACTAMENTE
     * igual que la cesta y que el cobro. Cuando cada pantalla resolvía el tramo por su cuenta —o no lo
     * resolvía— el resumen del checkout anunciaba un total y la pasarela cobraba otro.
     */
    private PricedAmount withTier(ProductEntity p, ProductVariantEntity v, Line it, Map<UUID, Integer> unitsPerProduct,
            Map<UUID, List<ProductPriceTierEntity>> ladders) {
        int units = unitsPerProduct.getOrDefault(p.getId(), Math.clamp(it.quantity(), 1, MAX_LINE_QUANTITY));
        return pricingService.priceFor(p, v, units, ladders.getOrDefault(p.getId(), List.of()));
    }

    /**
     * Traduce las líneas del carrito a lo que necesita el cálculo aduanero: clasificación arancelaria para
     * agrupar, y peso/medidas para repartir la mercancía en bultos igual que hará el transportista.
     */
    List<CustomsDutyLinesService.Line> customsLines(List<Line> items, String country) {
        return customsLines(items, country, new java.util.IdentityHashMap<>());
    }

    /** Igual, apuntando además en {@code valorPorLinea} el valor unitario (céntimos USD) de cada línea. */
    List<CustomsDutyLinesService.Line> customsLines(List<Line> items, String country, Map<Line, Integer> valuePerLine) {
        List<CustomsDutyLinesService.Line> out = new ArrayList<>();
        // El valor que se DECLARA en aduana es el que se cobra, así que lleva el tramo por cantidad
        // igual que el resto: declarar el precio de una unidad en un pedido de mil sobrevalora la
        // mercancía y hace pagar de más en el derecho de aduana.
        Map<UUID, Integer> unitsPerProduct = new HashMap<>();
        for (Line it : items) {
            if (it != null && it.productId() != null) {
                unitsPerProduct.merge(it.productId(), Math.clamp(it.quantity(), 1, MAX_LINE_QUANTITY), Integer::sum);
            }
        }
        for (Line it : items) {
            if (it == null || it.productId() == null) {
                continue;
            }
            ProductEntity p = productRepository.findById(it.productId()).orElse(null);
            if (p == null) {
                continue;
            }
            ProductVariantEntity v = it.variantId() == null
                    ? null
                    : p.getVariants().stream().filter(x -> it.variantId().equals(x.getId())).findFirst().orElse(null);
            Integer unit = unitPriceUsdCents(it, unitsPerProduct,
                    unitsPerProduct.isEmpty()
                            ? Map.of()
                            : priceTierRepository.findByProductIdInOrderByMinQtyAsc(unitsPerProduct.keySet()).stream()
                                    .collect(Collectors.groupingBy(x -> x.getProduct().getId())));
            valuePerLine.put(it, unit == null ? 0 : unit);
            out.add(new CustomsDutyLinesService.Line(p.getId(), p.getHsCode(),
                    declarationGroups.describeFor(p, country), p.getCountryOfOrigin(), Math.max(1, it.quantity()),
                    unit == null ? 0 : unit, ProductWeight.unitGrams(p, v), dimension(p, v, 0), dimension(p, v, 1),
                    dimension(p, v, 2), ParcelAggregator.hasBattery(p), CustomsDutyLinesService.groupOf(p)));
        }
        return out;
    }

    /** Medida del bulto (0=largo, 1=ancho, 2=alto): manda el producto y, si no la tiene, la variante. */
    private static int dimension(ProductEntity p, ProductVariantEntity v, int which) {
        Integer fromProduct = switch (which) {
            case 0 -> p.getLengthMm();
            case 1 -> p.getWidthMm();
            default -> p.getHeightMm();
        };
        if (fromProduct != null && fromProduct > 0) {
            return fromProduct;
        }
        Integer fromVariant = v == null ? null : switch (which) {
            case 0 -> v.getLengthMm();
            case 1 -> v.getWidthMm();
            default -> v.getHeightMm();
        };
        return fromVariant != null && fromVariant > 0 ? fromVariant : 0;
    }

    /**
     * La cotización recotizada, sin perder la otra familia de opciones (combinadas o envío junto) de la original: la
     * recotización de una combinada solo trae combinadas, y la de un envío junto solo trae comunes, y la lista del
     * checkout perdía la mitad de lo que se ofrecía. Las opciones de la familia elegida son las recotizadas; las de la
     * otra, las de la cotización original.
     */
    static ShippingQuote withOtherFamily(ShippingQuote newOne, ShippingQuote original, boolean choseMixed) {
        if (original == null || original.options() == null || newOne == null || newOne.options() == null) {
            return newOne;
        }
        List<ShippingOption> ofOtherFamily = original.options().stream().filter(o -> o.isMixed() != choseMixed)
                .toList();
        if (ofOtherFamily.isEmpty()) {
            return newOne;
        }
        List<ShippingOption> joined = new java.util.ArrayList<>(newOne.options());
        joined.addAll(ofOtherFamily);
        joined.sort(java.util.Comparator.comparingInt(ShippingOption::amountUsdCents)
                .thenComparingInt(ShippingOption::etaMaxDays).thenComparingInt(ShippingOption::etaMinDays));
        return new ShippingQuote(newOne.supported(), newOne.countryCode(), newOne.amountUsdCents(), newOne.carrier(),
                newOne.serviceName(), newOne.etaMinDays(), newOne.etaMaxDays(), newOne.zone(), joined,
                newOne.blockedReason());
    }
}
