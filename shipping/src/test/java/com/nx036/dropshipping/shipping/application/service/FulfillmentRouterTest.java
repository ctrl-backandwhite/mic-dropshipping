package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier;
import com.nx036.dropshipping.shipping.domain.enums.NoShippingReason;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Una sola lista de formas de envío, con los dos transportistas dentro.
 *
 * <p>Decisión del dueño (18-ago-2026): el cliente ve <b>todas las opciones mezcladas y ordenadas por
 * precio</b>, sin saber qué empresa lleva cada una. Es coherente con el selector que ya existe, donde la
 * más barata se llama «económica» y el plazo va escrito debajo.
 *
 * <p>Lo que este enrutador tiene que resolver bien no es fundir dos listas —eso es fácil— sino los tres
 * casos en que fundirlas sale mal:
 *
 * <ul>
 *   <li><b>Que un transportista no pueda llevar la mercancía.</b> La línea de ropa de YunExpress solo
 *       admite textil; ofrecerla para una taza acaba en guía rechazada con el pedido cobrado.</li>
 *   <li><b>Que un transportista falle.</b> Si uno se cae y arrastra al otro, se pierde la venta por un
 *       problema que no era nuestro y que además tenía alternativa.</li>
 *   <li><b>Que la misma línea aparezca dos veces.</b> Un transportista puede revender la línea de otro:
 *       entre sus opciones para España, la más barata se llama «YunExpress Ordinary». Enseñar dos veces
 *       lo mismo a precios distintos parece un error de la tienda.</li>
 * </ul>
 */
class FulfillmentRouterTest {

    private static final String COUNTRY = "ES";

    private final ShippingCarrier yunexpress = mock(ShippingCarrier.class);
    private final ShippingCarrier second = mock(ShippingCarrier.class);
    /** Con canales de relleno admitidos: casi todas las pruebas inventan códigos y no van de la regla. */
    private final CarrierEligibilityService eligibility = new CarrierEligibilityService(
            TestContract.withTheContractedAndUnrestrictedLines("YUNEXPRESS", "SEGUNDO"));

    private FulfillmentRouter router;

    /** Una camiseta: partida 6109, textil, admitida por la línea de ropa. */
    private static ProductEntity tshirt() {
        ProductEntity p = new ProductEntity();
        p.setHsCode("610910");
        return p;
    }

    /** Una taza: partida 6912, cerámica. La línea de ropa no la acepta. */
    private static ProductEntity mug() {
        ProductEntity p = new ProductEntity();
        p.setHsCode("691200");
        return p;
    }

    /** Un producto al que le falta la partida arancelaria. */
    private static ProductEntity withoutTariffLine() {
        return new ProductEntity();
    }

    @BeforeEach
    void twoQuotingCarriers() {
        router = new FulfillmentRouter(List.of(yunexpress, second), eligibility, 5);
        lenient().when(yunexpress.name()).thenReturn("YUNEXPRESS");
        lenient().when(second.name()).thenReturn("SEGUNDO");
        lenient().when(yunexpress.isSupported(anyString())).thenReturn(true);
        lenient().when(second.isSupported(anyString())).thenReturn(true);
        lenient().when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("FZZXR", "Apparel line", 785, 5, 8),
                        new ShippingOption("THPHR", "Global line", 900, 6, 10)));
        lenient().when(second.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("1868922929754472449", "YunExpress Ordinary", 767, 8, 15),
                        new ShippingOption("1564849338719199233", "Segundo Ordinary", 883, 4, 8)));
    }

    private static ShippingQuote quote(ShippingOption... options) {
        return new ShippingQuote(true, COUNTRY, options[0].amountUsdCents(), "Transportista", "Standard",
                options[0].etaMinDays(), options[0].etaMaxDays(), "EU", List.of(options));
    }

    private List<ShippingOption> optionsFor(List<ProductEntity> products) {
        return router.quote(COUNTRY, ShippingCarrier.ParcelSpec.ofWeight(500), products).options();
    }

    // ------------------------------------------------------------------ la lista fundida

    @Test
    @DisplayName("con los dos cotizando, sale una sola lista ordenada de más barata a más cara")
    void mergesBothListsByPrice() {
        List<ShippingOption> options = optionsFor(List.of(tshirt()));

        assertThat(options).extracting(ShippingOption::amountUsdCents).containsExactly(767, 785, 883, 900);
    }

    @Test
    @DisplayName("cada opción lleva escrito su transportista, o no se sabría a quién pedirle la guía")
    void eachOptionKnowsWhoseItIs() {
        List<ShippingOption> options = optionsFor(List.of(tshirt()));

        assertThat(options).extracting(ShippingOption::carrier).containsExactly("SEGUNDO", "YUNEXPRESS", "SEGUNDO",
                "YUNEXPRESS");
    }

    @Test
    @DisplayName("a igual precio se ofrece antes la que llega antes")
    void atEqualPriceTheShorterLeadTimeWins() {
        when(second.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("rapida", "Segundo Fast", 785, 3, 5)));

        List<ShippingOption> options = optionsFor(List.of(tshirt()));

        assertThat(options.get(0).code())
                .as("mismo precio que la línea de ropa (785) pero llega en 5 días en vez de en 8").isEqualTo("rapida");
    }

    // ------------------------------------------------------------------ qué puede llevar cada uno

    @Test
    @DisplayName("si el pedido no es ropa, la línea de ropa no se ofrece; las demás sí")
    void aNonClothingOrderLosesTheClothingLine() {
        List<ShippingOption> options = optionsFor(List.of(mug()));

        assertThat(options).extracting(ShippingOption::code)
                .as("FZZXR solo admite textil: ofrecerla para una taza acaba en guía rechazada").doesNotContain("FZZXR")
                .contains("THPHR", "1564849338719199233");
    }

    @Test
    @DisplayName("un pedido que mezcla ropa y otra cosa tampoco puede ir por la línea de ropa")
    void theMixedOrderLosesTheClothingLine() {
        List<ShippingOption> options = optionsFor(List.of(tshirt(), mug()));

        assertThat(options).extracting(ShippingOption::code).doesNotContain("FZZXR");
    }

    // ------------------------------------------------------------------ cuando algo se cae

    @Test
    @DisplayName("si un transportista falla, se sigue vendiendo con el otro")
    void aDownCarrierDoesNotLoseTheSale() {
        when(second.quote(anyString(), any())).thenThrow(new IllegalStateException("SEGUNDO no responde"));

        List<ShippingOption> options = optionsFor(List.of(tshirt()));

        assertThat(options).extracting(ShippingOption::code)
                .as("quedarse sin opciones porque un proveedor está caído es perder la venta por nada")
                .containsExactly("FZZXR", "THPHR");
    }

    @Test
    @DisplayName("si fallan los dos, el checkout sigue en pie y sin opciones")
    void withBothDownCheckoutDoesNotBreak() {
        when(yunexpress.quote(anyString(), any())).thenThrow(new IllegalStateException("caído"));
        when(second.quote(anyString(), any())).thenThrow(new IllegalStateException("caído"));

        ShippingQuote quote = router.quote(COUNTRY, ShippingCarrier.ParcelSpec.ofWeight(500), List.of(tshirt()));

        assertThat(quote.options()).isEmpty();
    }

    @Test
    @DisplayName("a un transportista que no cubre el destino no se le pregunta")
    void carriersNotServingTheDestinationAreNotAsked() {
        when(second.isSupported(COUNTRY)).thenReturn(false);

        optionsFor(List.of(tshirt()));

        verify(second, never()).quote(anyString(), any());
        verify(yunexpress).quote(anyString(), any());
    }

    // ------------------------------------------------------------------ la línea repetida

    @Test
    @DisplayName("dos opciones con el MISMO plazo se ofrecen una vez, la más barata")
    void theSameLeadTimeIsNotRepeated() {
        // Al cliente le da igual quién lleve el paquete: mira cuánto cuesta y cuándo llega. Si dos
        // opciones prometen lo mismo, la cara no le aporta nada — solo le hace elegir entre dos cosas
        // que para él son idénticas, y deja la tienda con pinta de estar cobrando de más.
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("FZZXR", "Apparel line", 850, 8, 15)));
        when(second.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("1868922929754472449", "YunExpress Ordinary", 767, 8, 15)));

        List<ShippingOption> options = optionsFor(List.of(tshirt()));

        assertThat(options).hasSize(1);
        assertThat(options.get(0).amountUsdCents()).as("mismo plazo, precios distintos: se queda la barata")
                .isEqualTo(767);
        assertThat(options.get(0).carrier()).isEqualTo("SEGUNDO");
    }

    @Test
    @DisplayName("el nombre parecido NO basta para fundir: lo que manda es el plazo")
    void theNameDoesNotDecide() {
        // Medido el 19-ago-2026 con tarifas reales para España: lo que SEGUNDO revende como «YunExpress
        // Ordinary» tarda 8-15 días, mientras que la línea FZZXR contratada directamente tarda 5-8. NO
        // son el mismo servicio: SEGUNDO es más barato porque vende uno más lento. Fundirlas por el nombre
        // —que menciona a YunExpress en las dos— le quitaría al cliente la opción rápida, que además
        // es la más barata de su tramo.
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("FZZXR", "YunExpress Apparel", 1079, 5, 8)));
        when(second.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("1868922929754472449", "YunExpress Ordinary", 960, 8, 15)));

        List<ShippingOption> options = optionsFor(List.of(tshirt()));

        assertThat(options).as("plazos distintos son servicios distintos, aunque el nombre se parezca").hasSize(2);
        assertThat(options.get(0).amountUsdCents()).isEqualTo(960);
    }

    @Test
    @DisplayName("misma línea vendida por los dos al mismo plazo: gana la barata, venga de quien venga")
    void theCheapestWinsWhoeverItBelongsTo() {
        // Y al revés que en el caso anterior: si el directo es el barato, se queda el directo. La regla
        // es el precio, no el transportista.
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("FZZXR", "Apparel line", 700, 5, 8)));
        when(second.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("otra", "Segundo Ordinary", 900, 5, 8)));

        List<ShippingOption> options = optionsFor(List.of(tshirt()));

        assertThat(options).hasSize(1);
        assertThat(options.get(0).carrier()).isEqualTo("YUNEXPRESS");
        assertThat(options.get(0).amountUsdCents()).isEqualTo(700);
    }

    // ------------------------------------------------------------------ cuántas se le enseñan

    /** Ocho canales con plazos distintos —para que la deduplicación por plazo no se lleve ninguno—. */
    private static ShippingQuote eightChannels() {
        return quote(new ShippingOption("c900", "Canal 900", 900, 1, 2),
                new ShippingOption("c800", "Canal 800", 800, 2, 3), new ShippingOption("c700", "Canal 700", 700, 3, 4),
                new ShippingOption("c600", "Canal 600", 600, 4, 5), new ShippingOption("c500", "Canal 500", 500, 5, 6),
                new ShippingOption("c400", "Canal 400", 400, 6, 7), new ShippingOption("c300", "Canal 300", 300, 7, 8),
                new ShippingOption("c200", "Canal 200", 200, 8, 9));
    }

    @Test
    @DisplayName("de una lista larga solo se le ofrecen al cliente las cinco más baratas")
    void onlyTheFiveCheapest() {
        // Con quince opciones —lo que devuelve SEGUNDO para España— la pantalla se vuelve un catálogo y el
        // cliente abandona. Se le enseña un abanico corto, y el criterio del recorte es el precio.
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("cara", "Canal caro", 1500, 10, 12)));
        when(second.quote(anyString(), any())).thenReturn(eightChannels());

        List<ShippingOption> options = optionsFor(List.of(tshirt()));

        assertThat(options).extracting(ShippingOption::amountUsdCents).containsExactly(200, 300, 400, 500, 600);
    }

    @Test
    @DisplayName("el recorte se queda con las baratas, no con las que respondieron primero")
    void trimmingIsByPriceNotByArrivalOrder() {
        // Si el transportista que contesta antes trae las caras, sus opciones NO pueden desplazar a las
        // baratas del otro: el recorte va después de ordenar, nunca sobre la lista sin ordenar.
        when(yunexpress.quote(anyString(), any())).thenReturn(quote(new ShippingOption("y1", "Cara 1", 2000, 1, 3),
                new ShippingOption("y2", "Cara 2", 2100, 2, 4), new ShippingOption("y3", "Cara 3", 2200, 3, 5),
                new ShippingOption("y4", "Cara 4", 2300, 4, 6), new ShippingOption("y5", "Cara 5", 2400, 5, 7)));
        when(second.quote(anyString(), any())).thenReturn(quote(new ShippingOption("barata", "Barata", 300, 9, 14)));

        List<ShippingOption> options = optionsFor(List.of(tshirt()));

        assertThat(options).hasSize(5);
        assertThat(options.get(0).code()).isEqualTo("barata");
        assertThat(options).extracting(ShippingOption::code).doesNotContain("y5");
    }

    @Test
    @DisplayName("con menos opciones que el tope se ofrecen todas")
    void withFewOptionsNothingIsTrimmed() {
        List<ShippingOption> options = optionsFor(List.of(tshirt()));

        assertThat(options).hasSize(4);
    }

    @Test
    @DisplayName("la cotización que se publica sigue siendo la de la opción más barata de todas")
    void theHeadlineRemainsTheCheapest() {
        // El recorte no puede mover el importe que el resto del checkout ya usaba: la más barata
        // sobrevive siempre al recorte, porque el recorte empieza justo por ella.
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("cara", "Canal caro", 1500, 10, 12)));
        when(second.quote(anyString(), any())).thenReturn(eightChannels());

        ShippingQuote quote = router.quote(COUNTRY, ShippingCarrier.ParcelSpec.ofWeight(500), List.of(tshirt()));

        assertThat(quote.options().get(0).amountUsdCents()).isEqualTo(200);
    }

    @Test
    @DisplayName("un tope de cero deja pasar todas: es la vía de escape para depurar")
    void aCapOfZeroDoesNotTrim() {
        FulfillmentRouter uncapped = new FulfillmentRouter(List.of(yunexpress, second), eligibility, 0);
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("cara", "Canal caro", 1500, 10, 12)));
        when(second.quote(anyString(), any())).thenReturn(eightChannels());

        List<ShippingOption> options = uncapped
                .quote(COUNTRY, ShippingCarrier.ParcelSpec.ofWeight(500), List.of(tshirt())).options();

        assertThat(options).hasSize(9);
    }

    // ------------------------------------------------------------------ la batería y la mercancía

    @Test
    @DisplayName("con batería en el bulto desaparecen las líneas 普货 y queda la que la admite")
    void withBatteryOnlyTheLineThatAllowsItRemains() {
        // Lo que se rompía: `THPHR` es 特惠普货 y se ofrecía igual para un reloj con pila. La pareja con
        // batería es `THZXR`. El transportista rechaza el bulto al recibirlo, con el pedido cobrado.
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("THPHR", "Global line", 900, 6, 10),
                        new ShippingOption("THZXR", "Battery", 950, 2, 25)));
        when(second.quote(anyString(), any())).thenReturn(null);

        List<ShippingOption> options = router
                .quote(COUNTRY, new ShippingCarrier.ParcelSpec(500, 0, 0, 0, true), List.of(mug())).options();

        assertThat(options).extracting(ShippingOption::code).containsExactly("THZXR");
    }

    @Test
    @DisplayName("un transportista sin ninguna línea que admita la mercancía no se ofrece, ni su precio")
    void aCarrierWithoutValidLinesDoesNotCount() {
        // 4PX a un destino donde solo tiene líneas 普货, con un bulto con batería. Antes su cotización
        // volvía «soportada» y sin opciones: la cabecera —importe y plazo— seguía viva y el checkout
        // cobraba ese porte sin ningún canal por el que despachar.
        ShippingCarrier fourPx = mock(ShippingCarrier.class);
        when(fourPx.name()).thenReturn("FOURPX");
        when(fourPx.isSupported(anyString())).thenReturn(true);
        when(fourPx.quote(anyString(), any())).thenReturn(quote(new ShippingOption("QC", "Standard", 400, 15, 17)));
        FulfillmentRouter onlyFourPx = new FulfillmentRouter(List.of(fourPx), eligibility, 5);

        ShippingQuote quoted = onlyFourPx.quote(COUNTRY, new ShippingCarrier.ParcelSpec(500, 0, 0, 0, true),
                List.of(mug()));

        assertThat(quoted.supported()).as("nadie puede llevarlo: el destino no se sirve para ESTE pedido").isFalse();
        assertThat(quoted.options()).isEmpty();
        assertThat(quoted.amountUsdCents()).isZero();
    }

    // ------------------------------------------------------------------ lo que no se sabe, no pasa

    @Test
    @DisplayName("un pedido con un producto sin partida no cotiza por ningún canal, y dice por qué")
    void aProductWithoutHsCodeIsNotQuoted() {
        // Lo que se rompía: por una línea general la partida vacía no se miraba, el checkout cobraba y
        // la guía fallaba después en la declaración de aduana, con el dinero ya recibido.
        ShippingQuote quote = router.quote(COUNTRY, ShippingCarrier.ParcelSpec.ofWeight(500),
                List.of(tshirt(), withoutTariffLine()));

        assertThat(quote.supported()).isFalse();
        assertThat(quote.options()).isEmpty();
        assertThat(quote.blockedReason()).isEqualTo(NoShippingReason.PRODUCTO_SIN_PARTIDA);
        verify(yunexpress, never()).quote(anyString(), any());
        verify(second, never()).quote(anyString(), any());
    }

    @Test
    @DisplayName("si ninguna línea admite la mercancía, el motivo es que no hay canal admisible")
    void noAdmissibleChannelIsReportedAsSuch() {
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("FZZXR", "Apparel line", 785, 5, 8)));
        when(second.quote(anyString(), any())).thenReturn(null);

        ShippingQuote quote = router.quote(COUNTRY, ShippingCarrier.ParcelSpec.ofWeight(500), List.of(mug()));

        assertThat(quote.supported()).isFalse();
        assertThat(quote.blockedReason()).isEqualTo(NoShippingReason.SIN_CANAL_ADMISIBLE);
    }

    @Test
    @DisplayName("un canal que el contrato no conoce no se ofrece aunque el transportista lo cotice")
    void aChannelWithoutRuleIsNotOffered() {
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("CANAL_NUEVO", "Sin sembrar", 500, 3, 5),
                        new ShippingOption("THPHR", "Global", 900, 6, 10)));
        when(second.quote(anyString(), any())).thenReturn(null);
        // Aquí el contrato es el estricto: las doce líneas reales y nada más.
        FulfillmentRouter strict = new FulfillmentRouter(List.of(yunexpress, second),
                new CarrierEligibilityService(TestContract.withTheContractedLines()), 5);

        List<ShippingOption> options = strict.quote(COUNTRY, ShippingCarrier.ParcelSpec.ofWeight(500), List.of(mug()))
                .options();

        assertThat(options).extracting(ShippingOption::code).containsExactly("THPHR");
    }

    @Test
    @DisplayName("la cotización de reserva por tabla de zonas no es comprable: no trae opciones ni se ofrece")
    void theFallbackQuoteCannotBeBought() {
        // Lo que se rompía: sin opciones el filtro de mercancía no se aplicaba, y la tarifa de la tabla de
        // zonas llegaba al checkout como si fuera un envío contratable. Con ella se creaba un pedido sin
        // canal que al despachar caía en el transportista por defecto, sin mirar qué llevaba.
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(new ShippingQuote(true, COUNTRY, 1200, "YUNEXPRESS", "YUNEXPRESS", 8, 15, "EU"));
        when(second.quote(anyString(), any())).thenReturn(null);

        ShippingQuote quote = router.quote(COUNTRY, ShippingCarrier.ParcelSpec.ofWeight(500), List.of(tshirt()));

        assertThat(quote.supported()).as("no hay ningún canal por el que despachar").isFalse();
        assertThat(quote.options()).isEmpty();
        assertThat(quote.blockedReason()).isEqualTo(NoShippingReason.SIN_CANAL_ADMISIBLE);
    }

    @Test
    @DisplayName("sin batería en la cesta no se ofrece la línea de batería si hay otra que la lleve")
    void withoutBatteryTheBatteryLineIsNotOffered() {
        // Decisión del titular (19-nov-2026). `THZXR` admite batería pero no la exige, así que para una
        // camiseta era admisible y salía en el checkout rotulada «Mercancía con batería»: una opción más
        // cara que al comprador le hacía dudar de qué estaba comprando.
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("THPHR", "Global line", 900, 6, 10),
                        new ShippingOption("THZXR", "Battery", 950, 2, 25)));
        when(second.quote(anyString(), any())).thenReturn(null);

        assertThat(optionsFor(List.of(mug()))).extracting(ShippingOption::code).containsExactly("THPHR");
    }

    @Test
    @DisplayName("si la línea de batería es la ÚNICA que llega al destino, se ofrece aunque la cesta no la lleve")
    void theBatteryLineIsOfferedIfItIsTheOnlyOne() {
        // Medido en PRE el 19-nov-2026: a Chile y a Malta, `THZXR` es la única línea para mercancía
        // general. Retirarla sin más dejaba a esos dos destinos sin envío, que es perder la venta.
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("THZXR", "Battery", 950, 2, 25)));
        when(second.quote(anyString(), any())).thenReturn(null);

        assertThat(optionsFor(List.of(mug()))).extracting(ShippingOption::code).containsExactly("THZXR");
    }

    @Test
    @DisplayName("la línea de batería de un transportista se retira si OTRO transportista lleva la cesta sin ella")
    void theAlternativeMayBeFromAnotherCarrier() {
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("THZXR", "Battery", 950, 2, 25)));
        when(second.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("1564849338719199233", "Segundo Ordinary", 990, 4, 8)));

        assertThat(optionsFor(List.of(mug()))).extracting(ShippingOption::code).containsExactly("1564849338719199233");
    }

    // ------------------------------------------------------------------ carritos que mezclan batería y no batería (19-dic-2026)

    /**
     * Un enrutador con YunExpress de verdad (sus cuatro líneas contratadas) y nada más: el caso de los bolsos con
     * los relojes con pila. Cotiza lo mismo para cualquier bulto; quien decide qué línea admite cada mercancía es
     * el contrato.
     */
    private FulfillmentRouter onlyYunExpressWithRealLines() {
        CarrierEligibilityService contract = new CarrierEligibilityService(TestContract.withTheContractedLines());
        lenient().when(yunexpress.allowsSplitShipment()).thenReturn(true);
        lenient().when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("THPHR", "Global general", 600, 6, 10),
                        new ShippingOption("ZBZXRPH", "Economy general", 650, 7, 12),
                        new ShippingOption("THZXR", "Global battery", 990, 5, 8)));
        return new FulfillmentRouter(List.of(yunexpress), contract, 5);
    }

    private static ProductEntity bag() {
        ProductEntity p = new ProductEntity();
        p.setHsCode("420222");
        p.setBatteryType("NONE");
        p.setWeightGrams(350);
        p.setLengthMm(280);
        p.setWidthMm(200);
        p.setHeightMm(110);
        return p;
    }

    private static ProductEntity watchWithBattery() {
        ProductEntity p = new ProductEntity();
        p.setHsCode("910211");
        p.setBatteryType("BUTTON_CELL");
        p.setWeightGrams(60);
        p.setLengthMm(120);
        p.setWidthMm(100);
        p.setHeightMm(80);
        return p;
    }

    /** Dos bolsos y cinco relojes: no caben en un bulto, así que juntos o por clase salen los mismos, dos. */
    private static ParcelAggregator cartOfBagsAndWatches(ProductEntity bag, ProductEntity clock) {
        ParcelAggregator parcel = new ParcelAggregator();
        parcel.add(bag, null, 2, 3000);
        parcel.add(clock, null, 5, 1500);
        return parcel;
    }

    private static final ParcelAggregator.Limits CAPS = new ParcelAggregator.Limits(2000, 0, 8000);

    private ShippingQuote quotesMixed(FulfillmentRouter router, ProductEntity bag, ProductEntity clock) {
        ParcelAggregator parcel = cartOfBagsAndWatches(bag, clock);
        return router.quoteMixed(COUNTRY, parcel.parcels(CAPS), parcel.parcelsByClass(CAPS), List.of(bag, clock));
    }

    @Test
    @DisplayName("un carrito con bolsos y relojes con pila ofrece las combinadas Y la línea común")
    void theMixedOrderOffersTheCombinedAndTheCommonOption() {
        ShippingQuote quote = quotesMixed(onlyYunExpressWithRealLines(), bag(), watchWithBattery());

        assertThat(quote.supported()).isTrue();
        assertThat(quote.options()).extracting(ShippingOption::code)
                .as("combinadas por precio (600+990, 650+990) y la común de los dos bultos (2x990)")
                .containsExactly("THPHR+THZXR", "ZBZXRPH+THZXR", "THZXR");
        assertThat(quote.options()).extracting(ShippingOption::amountUsdCents).containsExactly(1590, 1640, 1980);
    }

    @Test
    @DisplayName("si el pedido cabe junto en un bulto, no se ofrece partirlo aunque salga más barato")
    void whatFitsTogetherIsNotSplit() {
        // Unas zapatillas y dos relojes, 932 g (30-dic-2026): la combinada costaba menos y el pedido salía en dos paquetes.
        FulfillmentRouter router = onlyYunExpressWithRealLines();
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("THPHR", "Global general", 300, 6, 10),
                        new ShippingOption("THZXR", "Global battery", 990, 5, 8)));
        ProductEntity bag = bag();
        ProductEntity clock = watchWithBattery();
        ParcelAggregator parcel = new ParcelAggregator();
        parcel.add(bag, null, 1, 3000);
        parcel.add(clock, null, 2, 1500);

        ShippingQuote quote = router.quoteMixed(COUNTRY, parcel.parcels(CAPS), parcel.parcelsByClass(CAPS),
                List.of(bag, clock));

        assertThat(quote.options()).extracting(ShippingOption::code).containsExactly("THZXR");
    }

    @Test
    @DisplayName("si ninguna línea admite el pedido junto, se ofrece por clase aunque salgan más bultos")
    void withoutAJointLineItIsSplitByClass() {
        FulfillmentRouter router = onlyYunExpressWithRealLines();
        // La línea con batería solo cotiza el bulto pequeño: junto no hay quien lo lleve.
        when(yunexpress.quote(anyString(), any())).thenAnswer(i -> {
            ShippingCarrier.ParcelSpec parcel = i.getArgument(1);
            return parcel.weightGrams() > 200
                    ? quote(new ShippingOption("THPHR", "Global general", 600, 6, 10))
                    : quote(new ShippingOption("THZXR", "Global battery", 990, 5, 8));
        });
        ProductEntity bag = bag();
        ProductEntity clock = watchWithBattery();
        ParcelAggregator parcel = new ParcelAggregator();
        parcel.add(bag, null, 1, 3000);
        parcel.add(clock, null, 2, 1500);

        ShippingQuote quote = router.quoteMixed(COUNTRY, parcel.parcels(CAPS), parcel.parcelsByClass(CAPS),
                List.of(bag, clock));

        assertThat(quote.options()).extracting(ShippingOption::code).containsExactly("THPHR+THZXR");
    }

    @Test
    @DisplayName("la combinada suma los importes, toma el plazo del bulto más lento y lleva sus dos componentes")
    void theCombinedOptionSumsAndTakesTheSlowestLeadTime() {
        ShippingOption combined = quotesMixed(onlyYunExpressWithRealLines(), bag(), watchWithBattery()).options()
                .getFirst();

        assertThat(combined.lineType()).isEqualTo(com.nx036.dropshipping.shipping.domain.enums.LineType.MIXTA);
        assertThat(combined.isMixed()).isTrue();
        assertThat(combined.carrier()).isEqualTo("YUNEXPRESS");
        assertThat(combined.amountUsdCents()).isEqualTo(600 + 990);
        assertThat(combined.etaMinDays()).isEqualTo(6);
        assertThat(combined.etaMaxDays()).isEqualTo(10);
        assertThat(combined.components()).extracting(ShippingOption::code).containsExactly("THPHR", "THZXR");
    }

    @Test
    @DisplayName("la combinada sobrevive al filtro por plazo aunque otra línea común prometa lo mismo")
    void theLeadTimeFilterDoesNotRemoveTheCombinedOption() {
        // THZXR común (5-8 d) y la combinada THPHR+THZXR (6-10 d) no comparten plazo; pero si la común cae en el
        // mismo plazo que la combinada, la combinada tiene que seguir ofrecida: es otra cosa (dos guías).
        FulfillmentRouter router = onlyYunExpressWithRealLines();
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("THPHR", "Global general", 600, 5, 8),
                        new ShippingOption("THZXR", "Global battery", 400, 5, 8)));

        ShippingQuote quote = quotesMixed(router, bag(), watchWithBattery());

        assertThat(quote.options()).extracting(ShippingOption::code).contains("THPHR+THZXR", "THZXR");
    }

    @Test
    @DisplayName("con el recorte de opciones se queda al menos una combinada y una común")
    void trimmingKeepsOneOfEachFamily() {
        CarrierEligibilityService contract = new CarrierEligibilityService(TestContract.withTheContractedLines());
        lenient().when(yunexpress.allowsSplitShipment()).thenReturn(true);
        lenient().when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("THPHR", "Global general", 600, 6, 10),
                        new ShippingOption("ZBZXRPH", "Economy general", 650, 7, 12),
                        new ShippingOption("DHZXRPH", "Express general", 700, 4, 6),
                        new ShippingOption("THZXR", "Global battery", 990, 5, 8)));
        // Solo caben 2: por precio saldrían las dos combinadas más baratas (1590, 1640) y la común (1980) quedaría
        // fuera; el recorte tiene que dejarla.
        FulfillmentRouter router = new FulfillmentRouter(List.of(yunexpress), contract, 2);

        ShippingQuote quote = quotesMixed(router, bag(), watchWithBattery());

        assertThat(quote.options()).hasSize(2);
        assertThat(quote.options()).anyMatch(ShippingOption::isMixed).anyMatch(o -> !o.isMixed());
    }

    @Test
    @DisplayName("no combina dos transportistas distintos: el régimen fiscal es del transportista")
    void doesNotCombineDifferentCarriers() {
        // YunExpress solo lleva la pila; el segundo solo lleva lo general. Sin una línea de cada clase del MISMO
        // transportista no hay combinada: mezclar dos no tendría un régimen fiscal único.
        CarrierEligibilityService contract = new CarrierEligibilityService(
                TestContract.withTheContractedAndUnrestrictedLines("SEGUNDO"));
        lenient().when(yunexpress.allowsSplitShipment()).thenReturn(true);
        lenient().when(second.allowsSplitShipment()).thenReturn(true);
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("THZXR", "Global battery", 990, 5, 8)));
        when(second.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("G2", "Segundo general", 300, 4, 8)));
        FulfillmentRouter router = new FulfillmentRouter(List.of(yunexpress, second), contract, 5);

        ShippingQuote quote = quotesMixed(router, bag(), watchWithBattery());

        assertThat(quote.options()).noneMatch(ShippingOption::isMixed);
    }

    @Test
    @DisplayName("un transportista que no emite pedidos divididos no recibe combinadas")
    void withoutSplitShipmentSupportThereAreNoCombinedOptions() {
        FulfillmentRouter router = onlyYunExpressWithRealLines();
        when(yunexpress.allowsSplitShipment()).thenReturn(false);

        ShippingQuote quote = quotesMixed(router, bag(), watchWithBattery());

        assertThat(quote.options()).noneMatch(ShippingOption::isMixed);
        assertThat(quote.options()).extracting(ShippingOption::code).containsExactly("THZXR");
    }

    @Test
    @DisplayName("una combinada nunca une una línea consigo misma: eso ya es el envío junto")
    void doesNotCombineALineWithItself() {
        FulfillmentRouter router = onlyYunExpressWithRealLines();
        when(yunexpress.quote(anyString(), any()))
                .thenReturn(quote(new ShippingOption("THZXR", "Global battery", 990, 5, 8)));

        ShippingQuote quote = quotesMixed(router, bag(), watchWithBattery());

        assertThat(quote.options()).extracting(ShippingOption::code).containsExactly("THZXR");
    }

    @Test
    @DisplayName("sin partida arancelaria en algún producto no se cotiza, como siempre")
    void withoutHsCodeThereIsNoQuote() {
        FulfillmentRouter router = onlyYunExpressWithRealLines();
        ProductEntity withoutHs = bag();
        withoutHs.setHsCode(null);

        ShippingQuote quote = quotesMixed(router, withoutHs, watchWithBattery());

        assertThat(quote.supported()).isFalse();
        assertThat(quote.blockedReason()).isEqualTo(NoShippingReason.PRODUCTO_SIN_PARTIDA);
    }

    // ------------------------------------------------------------------ peso facturable

    @Test
    @DisplayName("el peso facturable lo dice el transportista de la línea, y sin él vale lo que pesa el bulto")
    void theChargeableWeightIsTheCarriers() {
        ShippingCarrier.ParcelSpec parcel = ShippingCarrier.ParcelSpec.ofWeight(500);
        when(yunexpress.billableWeight(parcel, "THPHR", COUNTRY)).thenReturn(1900);

        assertThat(router.billableWeight("yunexpress", "THPHR", COUNTRY, parcel)).isEqualTo(1900);
        assertThat(router.billableWeight("OTRO", "THPHR", COUNTRY, parcel)).isEqualTo(500);
        assertThat(router.billableWeight(null, "THPHR", COUNTRY, parcel)).isEqualTo(500);
    }
}
