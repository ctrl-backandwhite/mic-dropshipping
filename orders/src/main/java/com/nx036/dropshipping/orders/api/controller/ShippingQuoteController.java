package com.nx036.dropshipping.orders.api.controller;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.SaleTaxView;
import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.customs.application.service.CountryTaxService;
import com.nx036.dropshipping.customs.domain.enums.OverThresholdPolicy;
import com.nx036.dropshipping.identity.domain.enums.PostalCodeFormat;
import com.nx036.dropshipping.orders.application.service.CheckoutPreviewService;
import com.nx036.dropshipping.orders.domain.enums.OrderMessage;
import com.nx036.dropshipping.pricing.application.service.PricingService;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.SupportedCountry;
import com.nx036.dropshipping.shipping.application.service.ShippingQuoteService;
import com.nx036.dropshipping.shipping.domain.enums.LineType;
import com.nx036.dropshipping.shipping.domain.enums.NoShippingReason;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Collator;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Cotización de envío + desglose monetario del checkout (envío, IVA y total) en la moneda activa.
 * TODO el cálculo y el formateo se hacen aquí (backend); el frontend solo pinta los strings, igual que
 * con el resto de precios (margen + tasa del día), para que el resumen coincida con lo que se cobra.
 */
@Tag(name = "Storefront · Shipping", description = "Cotización de envío con los transportistas activos + desglose de checkout")
@RestController
@RequestMapping("/api/shipping")
@RequiredArgsConstructor
public class ShippingQuoteController {

    private final CheckoutPreviewService checkoutPreview;
    /** Los usan los endpoints de cobertura y regiones, que son consultas directas sin cálculo. */
    private final ShippingQuoteService shippingQuoteService;
    private final CountryTaxService countryTaxService;
    private final PricingService pricingService;
    private final CurrencyRateService currencyService;

    /** UUID del usuario autenticado, o null si el nombre no es un UUID (p. ej. tokens de sistema). */
    private static UUID parseUserId(String name) {
        try {
            return name == null ? null : UUID.fromString(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public record QuoteItem(UUID productId, UUID variantId, int quantity) {
    }

    /** {@code region} = código del estado/provincia (p. ej. "CA", "ON", "SP") para el IVA por región. */
    public record QuoteRequest(String country, String region, List<QuoteItem> items,
            /** Código de cupón que el cliente ha tecleado. Nulo o vacío = sin cupón. */
            String couponCode,
            /**
             * Forma de envío elegida en el selector del checkout. Nulo = la más barata, que es lo que
             * cotiza la primera vez. Se revalida contra la cotización recién hecha: un canal que ya no
             * está no abarata el envío, se cae a la más barata (ver {@code ShippingOptionResolver}).
             */
            String shippingOptionCode,
            /**
             * Transportista de la forma de envío elegida ({@code carrier} de la opción cotizada). Opcional:
             * dos transportistas pueden usar el mismo código de canal, y con él la opción se casa por
             * (transportista, código). Sin él se casa solo por código, como hasta ahora.
             */
            String shippingCarrier) {
    }

    /** Región (estado/provincia) para el dropdown del checkout. */
    public record RegionOut(String code, String name) {
    }

    /**
     * Respuesta del checkout: datos de envío + tasa de IVA (bps, solo para la etiqueta "X%") + los importes
     * de envío, IVA y total YA formateados en la moneda activa. El front no calcula nada.
     *
     * <p>{@code customsThresholdExceeded} avisa de que el valor de los bienes supera el umbral de
     * importación del país (150 EUR en la UE, 135 GBP en UK...): el envío deja de acogerse al régimen
     * simplificado y lleva despacho formal. {@code customsBlocked} indica que ese destino no admite el
     * pedido por encima del umbral, para que el checkout lo impida antes de intentar cobrar. En la UE el pedido que lo
     * supera se divide en paquetes, y solo se bloquea si un artículo no cabe él solo en ninguno.
     */
    public record QuoteResponse(boolean supported, String countryCode, int amountUsdCents, String carrier,
            String serviceName, int etaMinDays, int etaMaxDays, String zone, int taxRateBps, String shippingFormatted,
            String taxFormatted, String totalFormatted, int discountCents, String discountFormatted,
            boolean customsThresholdExceeded, boolean customsBlocked, String taxMode,
            /** Umbral de importación del país en su divisa legal ("150 EUR"); "" si no aplica. */
            String customsLimit,
            /**
             * Cupón: el código aplicado, o el motivo por el que no vale. Se devuelven los dos para que
             * el checkout distinga «canjeado» de «rechazado y por qué» sin adivinarlo del importe.
             */
            String couponCode, String couponError,
            /**
             * Formas de envío entre las que el cliente puede elegir, de más barata a más cara y ya sin
             * las que no pueden cumplir el DDP. Vacía cuando la tarifa sale de la tabla de zonas: ahí no
             * hay entre qué elegir. El precio de cada una ya va en la divisa del comprador.
             */
            List<ShippingOptionOut> options,
            /**
             * La forma de envío con la que está calculado ESTE desglose. No tiene por qué ser la que
             * pidió el cliente: si el canal ya no cotiza se cobra la más barata, y el checkout necesita
             * saberlo para marcar la que de verdad se está pagando. Nulo cuando no hay opciones.
             */
            String selectedShippingOptionCode,
            /** Subtotal de producto (con el margen del país ya aplicado), céntimos USD. */
            int subtotalUsdCents,
            /** Recargo de despacho de aduana incluido en el envío (p. ej. 3 EUR/artículo en la UE), céntimos USD. */
            int customsHandlingUsdCents,
            /** Envío SIN el recargo de aduana, ya formateado (para separarlo de "Aranceles UE" en el checkout). */
            String shippingBaseFormatted,
            /** Recargo de aduana ("Aranceles UE") ya formateado; "" si no aplica. */
            String customsHandlingFormatted,
            /**
             * Subtotal de producto ya formateado en la divisa del comprador.
             *
             * <p>Es la contrapartida imprescindible del redondeo por línea: el importe de cada línea se
             * calcula en dólares y se convierte UNA sola vez, así que ya NO es «unitario × cantidad». Sin
             * publicar el subtotal y el importe de cada línea, el cliente que sume lo que ve en pantalla no
             * llega al total y cree que le están cobrando de más.
             */
            String subtotalFormatted,
            /** Una entrada por línea del carrito, con su unitario y su importe, ya formateados. */
            List<QuoteLine> items,
            /**
             * Descuento en el envío que estamos poniendo nosotros, ya formateado; "" si no hay.
             *
             * <p>Sale de dos sitios: el porte del proveedor que se cobra por cada unidad repetida del
             * mismo producto y no se gasta —el proveedor manda un solo bulto—, y la ganancia del pedido
             * por encima de 5 EUR en la Unión Europea.
             */
            String shippingSubsidyFormatted,
            /**
             * Qué PORCENTAJE del PORTE estamos cubriendo (0-100). 100 = al cliente le sale gratis.
             *
             * <p>Va por concepto y no como un número único porque el resumen enseña el subsidio debajo de
             * cada línea: «Envío 30,00 € / Subsidio 100 %» y «Aranceles 24,00 € / Subsidio 40 %». Con un
             * solo porcentaje no se puede decir cuál de los dos se está cubriendo.
             */
            int shippingSubsidyPercent,
            /** Lo que ponemos del ARANCEL, ya formateado; "" si no hay. */
            String customsSubsidyFormatted,
            /** Qué porcentaje del arancel estamos cubriendo (0-100). */
            int customsSubsidyPercent,
            /**
             * Lo que el cliente PAGA de porte, con la bolsa ya descontada.
             *
             * <p>Va aparte del bruto y del subsidio porque el resumen enseñaba los dos y dejaba la resta al
             * comprador: «Envío 13,30 €» y «Subsidio −12,37 €» sin decir en ninguna línea que pagaba 0,93 €.
             * Se manda calculado desde aquí; el front pinta, no resta.
             */
            String shippingNetFormatted,
            /** Lo que el cliente PAGA de arancel, con la bolsa ya descontada. Mismo motivo que el anterior. */
            String customsNetFormatted,
            /** true cuando la subvención cubre el envío entero y hay que decir «envío gratis». */
            boolean freeShipping,
            /**
             * Total del pedido en céntimos de DÓLAR: producto + envío + impuesto.
             *
             * <p>Va además del total formateado porque el checkout necesita compararlo con el saldo del
             * monedero, que se lleva en céntimos de dólar. Sin este número, la única salida sería que el
             * navegador convirtiera —o interpretara el texto «21,60 €»— para decidir si el saldo llega, y
             * eso es exactamente lo que la norma de precios prohíbe: el front pinta, no calcula.
             *
             * <p>Y es el TOTAL, no el subtotal. Comparar el saldo contra el subtotal deja pasar pedidos
             * que el cobro rechaza después: el cliente confirma, se crea el pedido y el cargo falla con
             * el envío y el impuesto por medio.
             */
            int totalUsdCents,
            /**
             * Transportista de la forma de envío con la que está calculado este desglose: junto con
             * {@code selectedShippingOptionCode} identifica la opción, que por código solo no basta.
             */
            String selectedShippingCarrier,
            /**
             * Por qué no hay ningún canal cuando {@code supported} es falso por culpa de la mercancía
             * ({@code PRODUCTO_SIN_PARTIDA}, {@code SIN_CANAL_ADMISIBLE}); nulo en el resto de casos.
             */
            NoShippingReason shippingBlockedReason,
            /**
             * «Descuento por tu compra» (19-dic-2026): lo que sobró de la subvención del arancel, que el
             * comprador pagó dentro del precio de cada unidad y la aduana no cobra (va por partida y bulto).
             * Se resta antes del IVA y el total ya lo descuenta. Céntimos de dólar; 0 si no hay.
             */
            int purchaseDiscountUsdCents,
            /** El mismo importe en la divisa del comprador; "" si no hay. */
            String purchaseDiscountFormatted,
            /** Qué pasa con el IVA: dentro de los precios, o al recibir con su importe estimado, que no está en el total. */
            SaleTaxView saleTax,
            /** Se bloquea por UN artículo que él solo llega al límite de un paquete: dividir el pedido no lo arregla. */
            boolean customsBlockedByItem) {
    }

    /**
     * Línea del resumen. El importe NO es el unitario multiplicado por la cantidad: sale de convertir el
     * canónico de la línea entera, redondeando una única vez. Por eso viaja calculado desde el servidor.
     */
    /**
     * Una forma de envío ofrecida al cliente. {@code code} es lo que hay que devolver al pagar.
     *
     * <p>El nombre del canal NO se enseña —«云途全球服装专线挂号» no le dice nada a nadie—; el rótulo
     * comercial lo pone el front a partir del precio y el plazo. Lo que sí se enseña es
     * {@code carrierName}: <b>con qué empresa viaja el paquete</b> (decisión del dueño, 19-ago-2026).
     * Lo compone el backend y no el navegador para que se llame igual en todas las pantallas y en los
     * correos.
     */
    public record ShippingOptionOut(String code, int amountUsdCents, String amountFormatted, int etaMinDays,
            int etaMaxDays, String carrierName,
            /** Identificador interno del transportista ({@code YUNEXPRESS}, {@code FOURPX}): la otra mitad de la clave. */
            String carrier,
            /** Qué clase de línea es; el front lo traduce («Línea de ropa · YunExpress»). */
            LineType lineType,
            /**
             * Lo que el comprador PAGA por esta opción: su precio menos la bolsa de envío, sin bajar de
             * cero. Es el precio que enseña el checkout (decisión del titular, 19-nov-2026): la tarjeta de
             * la opción decía «5,61 €» y el resumen «a pagar 2,34 €», dos cifras para el mismo envío.
             */
            int netAmountUsdCents, String netAmountFormatted) {
    }

    /**
     * Cómo se le presenta al cliente cada transportista.
     *
     * <p>En un enum y no en un {@code Map} porque son constantes de negocio con nombre propio, y porque
     * así añadir un transportista obliga a decidir cómo se llama en vez de dejar que se cuele su
     * identificador interno en la pantalla.
     */
    public enum CarrierName {

        /** El transportista histórico, activo desde el principio. */
        YUNEXPRESS("YUNEXPRESS", "YunExpress"),

        /**
         * 4PX (递四方), el de las líneas 联邮通. Entró en noviembre de 2026 al lado del anterior.
         *
         * <p>Sin esta entrada la opción se rotularía «Transporte estándar», indistinguible de la otra
         * en el checkout — y con dos transportistas el comprador tiene que poder ver con cuál va.
         */
        FOURPX("FOURPX", "4PX");

        private final String internal;
        private final String visible;

        CarrierName(String internal, String visible) {
            this.internal = internal;
            this.visible = visible;
        }

        /**
         * El nombre que ve el cliente.
         *
         * <p>Un transportista todavía sin rótulo cae en «Transporte estándar» en vez de dejar el hueco
         * o soltar su identificador interno: la pantalla sigue siendo comprensible el día que se añada
         * uno nuevo y nadie se acuerde de pasar por aquí.
         */
        public static String visibleOf(String internal) {
            if (internal != null) {
                for (CarrierName name : values()) {
                    if (name.internal.equalsIgnoreCase(internal)) {
                        return name.visible;
                    }
                }
            }
            return OrderMessage.STANDARD_SHIPPING.of(LocaleHolder.get());
        }
    }

    public record QuoteLine(UUID productId, UUID variantId, int quantity, String unitFormatted,
            String lineTotalFormatted) {
    }

    @Operation(summary = "Cotizar envío + IVA + total del carrito para un país")
    @PostMapping("/quote")
    @Transactional(readOnly = true)
    public ResponseEntity<QuoteResponse> quote(@RequestBody QuoteRequest req, Authentication auth) {
        List<QuoteItem> items = req.items() == null ? List.of() : req.items();
        UUID userId = auth != null ? parseUserId(auth.getName()) : null;
        CheckoutPreviewService.Preview preview = checkoutPreview.compute(
                req.country(), req.region(), items.stream()
                        .map(i -> new CheckoutPreviewService.Line(i.productId(), i.variantId(), i.quantity())).toList(),
                userId, req.couponCode(), req.shippingOptionCode(), req.shippingCarrier());

        ShippingQuote q = preview.quote();
        String code = pricingService.displayCurrencyCode();
        // El desglose va en tres conceptos independientes —porte, arancel y subvención— y cada uno con su
        // cifra REAL, para que sumar lo que se ve dé el total que se cobra.
        //
        // Antes el porte se deducía restando el arancel al envío mostrado. Dejó de valer en cuanto el
        // envío mostrado pasó a llevar la subvención descontada: el 21-ago-2026 el resumen enseñó un
        // «Envío −2,28 €» (9,87 + 6,00 − 12,15 − 6,00) y el descuento contado dos veces. El total era
        // correcto, así que solo se vio en pantalla. El porte sale ahora de su propio dato.
        // Todo lo que se enseña lleva el IVA dentro si le toca, menos el arancel: va a su importe oficial y su IVA, en las
        // líneas. Los campos en céntimos de dólar van siempre sin él.
        SaleTax saleTax = preview.totals().saleTax();
        int customsCents = preview.totals().customsHandlingCents();
        String customsFmt = subsidizedAmount(customsCents, SaleTax.NONE, code);
        String shippingBaseFmt = exactAmount(preview.totals().shippingBaseCents(), saleTax, code);
        // Las dos subvenciones van por separado porque son dos importes que el admin asigna aparte: una cubre el porte
        // y la otra el arancel. Vacías si no hay, para que el front no pinte la línea.
        String subsidyFmt = subsidizedAmount(preview.totals().shippingSubsidyCents(), saleTax, code);
        String customsSubsidyFmt = subsidizedAmount(preview.totals().customsSubsidyCents(), SaleTax.NONE, code);
        // El porte se saca de la resta: así porte y arancel suman exactamente el envío que entra en el total.
        BigDecimal customsNet = preview.customsDutyDisplay();
        String customsNetFmt = currencyService.formatDisplay(customsNet, code);
        String shippingNetFmt = currencyService.formatDisplay(preview.shippingDisplay().subtract(customsNet), code);

        QuoteResponse body = new QuoteResponse(q.supported(), q.countryCode(), preview.shippingUsdCents(), q.carrier(),
                q.serviceName(), q.etaMinDays(), q.etaMaxDays(), q.zone(),
                // Con el IVA dentro no hay impuesto que sumar: a la app ya publicada se le dice que no pinte esa línea.
                saleTax.included() ? 0 : preview.taxRateBps(),
                currencyService.formatDisplay(preview.shippingDisplay(), code),
                saleTax.included() ? "" : currencyService.formatDisplay(preview.taxDisplay(), code),
                currencyService.formatDisplay(preview.totalDisplay(), code), preview.discountUsdCents(),
                currencyService.formatDisplay(preview.discountDisplay(), code),
                preview.totals().customs().deMinimisExceeded(), preview.totals().blocked(),
                preview.totals().customs().taxMode().name(), preview.totals().customs().deMinimisLabel(),
                preview.couponCode(), preview.couponError(),
                q.options().stream().map(o -> publishedOption(o, preview.shippingBagUsdCents(), saleTax, code))
                        .toList(),
                preview.shippingOption() != null ? preview.shippingOption().code() : null, preview.subtotalUsdCents(),
                preview.totals().customsHandlingCents(), shippingBaseFmt, customsFmt,
                currencyService.formatDisplay(preview.subtotalDisplay(), code),
                preview.lines().stream()
                        .map(l -> new QuoteLine(l.productId(), l.variantId(), l.quantity(), l.unitFormatted(),
                                l.lineSubtotalFormatted()))
                        .toList(),
                subsidyFmt, preview.totals().shippingSubsidyPercent(), customsSubsidyFmt,
                preview.totals().customsSubsidyPercent(), shippingNetFmt, customsNetFmt,
                preview.totals().freeShipping(), preview.totalUsdCents(),
                preview.shippingOption() != null ? preview.shippingOption().carrier() : null, q.blockedReason(),
                preview.purchaseDiscountUsdCents(),
                preview.purchaseDiscountUsdCents() > 0
                        ? currencyService.formatDisplay(preview.purchaseDiscountDisplay(), code)
                        : "",
                SaleTaxView.of(saleTax,
                        saleTax.onDelivery()
                                ? currencyService.formatDisplay(preview.estimatedTaxDisplay(), code)
                                : null),
                preview.totals().blocked() && preview.totals().customs().policy() == OverThresholdPolicy.SPLIT);
        return ResponseEntity.ok(body);
    }

    /**
     * Una opción tal como la ve el checkout: con su precio íntegro y con lo que se paga por ella una vez
     * descontada la bolsa de envío. La resta es la misma que {@code CheckoutTotals.shippingNetCents()},
     * para que el neto de la opción aplicada y la línea «Envío» del resumen sean el mismo importe.
     */
    private ShippingOptionOut publishedOption(ShippingOption o, int shippingBag, SaleTax saleTax, String code) {
        int net = Math.max(0, o.amountUsdCents() - shippingBag);
        return new ShippingOptionOut(o.code(), o.amountUsdCents(), exactAmount(o.amountUsdCents(), saleTax, code),
                o.etaMinDays(), o.etaMaxDays(), CarrierName.visibleOf(o.carrier()), o.carrier(), lineShown(o), net,
                exactAmount(net, saleTax, code));
    }

    /**
     * La clase de línea que ve el comprador. Que un pedido se reparta en dos líneas lo resolvemos nosotros (decisión del
     * titular, 30-dic-2026): se le presenta como el envío con batería que es.
     */
    private static LineType lineShown(ShippingOption o) {
        return o.isMixed() ? LineType.CON_BATERIA : o.lineType();
    }

    /** Un importe formateado en la divisa del comprador, incluido el cero: aquí un 0,00 € es información. */
    private String exactAmount(int cents, SaleTax saleTax, String code) {
        return currencyService.formatDisplay(displayed(cents, saleTax), code);
    }

    private BigDecimal displayed(int cents, SaleTax saleTax) {
        return currencyService.usdToDisplay(BigDecimal.valueOf(saleTax.grossCents(Math.max(0, cents)), 2)).setScale(2,
                RoundingMode.HALF_UP);
    }

    /** Un importe de la bolsa, ya formateado en la divisa del comprador; cadena vacía si no hay nada. */
    private String subsidizedAmount(int cents, SaleTax saleTax, String code) {
        return cents <= 0 ? "" : exactAmount(cents, saleTax, code);
    }

    @Operation(summary = "Países a los que se puede enviar (cobertura real del transportista)")
    @GetMapping("/countries")
    public ResponseEntity<List<SupportedCountry>> supportedCountries() {
        /*
         * El nombre del país, EN EL IDIOMA DE QUIEN PREGUNTA. La tabla de zonas lo guarda en español
         * —«Alemania», «Arabia Saudí»— y se servía así fuera cual fuera el `X-Lang`: la aplicación
         * móvil en inglés enseñaba «Estados Unidos» como país de registro, y el desplegable de la
         * dirección salía entero en español. El código ISO es lo único que hace falta para escribirlo
         * en cualquier idioma; si Java no conoce el país, se deja el nombre guardado.
         */
        Locale language = Locale.forLanguageTag(LocaleHolder.get());
        // Y ordenados por el nombre YA TRADUCIDO: el orden llegaba alfabético en español, así que
        // en inglés «Germany» aparecía la segunda y el desplegable parecía barajado.
        Collator alphabet = Collator.getInstance(language);
        return ResponseEntity.ok(shippingQuoteService.supportedCountries().stream()
                .map(country -> new SupportedCountry(country.countryCode(), nameIn(country, language)))
                .sorted(Comparator.comparing(SupportedCountry::countryName, alphabet)).toList());
    }

    /** El nombre del país en ese idioma, o el que hubiera guardado si Java no lo reconoce. */
    private static String nameIn(SupportedCountry country, Locale language) {
        try {
            String translated = Locale.of("", country.countryCode().toUpperCase(Locale.ROOT))
                    .getDisplayCountry(language);
            boolean util = translated != null && !translated.isBlank()
                    && !translated.equalsIgnoreCase(country.countryCode());
            return util ? translated : country.countryName();
        } catch (RuntimeException e) {
            return country.countryName();
        }
    }

    /**
     * Qué código postal espera un país: la expresión que lo describe y un ejemplo real.
     *
     * <p>{@code pattern} y {@code example} van vacíos, y {@code required} a false, cuando el país no
     * tiene formato conocido —hay países sin código postal— y por tanto no hay nada que exigir.
     */
    public record PostalFormatOut(String countryCode, boolean required, String pattern, String example) {
    }

    /**
     * El formato del código postal del país, para que el formulario avise ANTES de enviar.
     *
     * <p>Se publica desde aquí en vez de copiar la tabla en el navegador: si hubiera dos, una acabaría
     * corregida y la otra no, y el formulario rechazaría direcciones que el servidor acepta —o al revés,
     * que es peor—. La comprobación que manda sigue siendo la del servidor; esto solo es cortesía.
     */
    @Operation(summary = "Formato de código postal esperado por el país (para validar el formulario)")
    @GetMapping("/postal-format")
    public ResponseEntity<PostalFormatOut> postalFormat(@RequestParam(required = false) String country) {
        PostalCodeFormat format = PostalCodeFormat.of(country);
        String code = country == null ? "" : country.trim().toUpperCase(java.util.Locale.ROOT);
        if (format == null) {
            return ResponseEntity.ok(new PostalFormatOut(code, false, "", ""));
        }
        return ResponseEntity.ok(new PostalFormatOut(code, true, format.pattern(), format.example()));
    }

    @Operation(summary = "Regiones (estado/provincia) de un país para el dropdown del checkout")
    @GetMapping("/regions")
    public ResponseEntity<List<RegionOut>> regions(@RequestParam String country) {
        List<RegionOut> out = countryTaxService.regionsFor(country).stream()
                .map(r -> new RegionOut(r.getRegionCode(), r.getRegionName())).toList();
        return ResponseEntity.ok(out);
    }
}
