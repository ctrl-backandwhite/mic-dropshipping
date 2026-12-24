package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Qué línea del transportista puede llevar qué mercancía.
 *
 * <p>La línea {@code FZZXR} de YunExpress es <b>solo textil en bolsa</b>. Ofrecerla para algo que no es
 * ropa termina en una guía rechazada en el almacén con el pedido ya cobrado, y el cliente esperando. Al
 * revés cuesta lo mismo: si un pedido no puede ir por ahí y no se le ofrece ninguna alternativa, no hay
 * venta.
 *
 * <p><b>Lo que admite se decide por la partida arancelaria</b> (decisión del dueño, 18-ago-2026,
 * ampliada el 16-oct-2026 y corregida el 13-dic-2026): capítulos 61 (prendas de punto), 62 (prendas excepto
 * punto) y 65 (sombrerería), y el calzado que el contrato nombra —«织物面料/人造革鞋类», de tela o de piel
 * sintética—: 6401, 6402, 6404 y 640520. Se usa el arancel y no la categoría del catálogo porque ya es obligatorio en cada
 * ficha —un producto sin él no se puede ni activar—, es el mismo criterio que aplica el transportista en
 * aduana, y no añade un dato más que mantener al día.
 *
 * <p>El calzado entró porque costaba dinero no tenerlo: unas zapatillas se iban por {@code THPHR} a
 * 96,14 RMB cuando {@code FZZXR} cotizaba 82,58 para el mismo bulto. 1,81 EUR de más por par, sobre
 * 3.497 referencias.
 *
 * <p><b>Pero no todo el calzado.</b> El 16-oct entró el capítulo 64 entero, cuero natural incluido, y el
 * 13-dic-2026 el almacén de YunExpress interceptó unas botas de piel (640391) por «restricción de canal».
 * La piel auténtica (6403, y 640510) y las piezas (6406) salen por la línea de mercancía general.
 */
class CarrierEligibilityServiceTest {

    private final CarrierEligibilityService service = new CarrierEligibilityService(
            TestContract.withTheContractedLines());

    /** La línea de ropa de YunExpress, sin batería: lo que comprueban casi todas estas pruebas. */
    private boolean acceptedByClothingLine(List<ProductEntity> products) {
        return service.acceptsChannel("YUNEXPRESS", "FZZXR", products, false);
    }

    /** Un producto con la partida indicada. */
    private static ProductEntity with(String hs) {
        ProductEntity p = new ProductEntity();
        p.setHsCode(hs);
        return p;
    }

    // ------------------------------------------------------------------ la línea de ropa

    @ParameterizedTest(name = "partida {0} → {1}")
    @CsvSource({
            // Capítulo 61: prendas de punto. 6109 son camisetas.
            "610910, true", "611020, true",
            // Capítulo 62: prendas excepto las de punto.
            "620342, true", "620423, true",
            // Capítulo 65: sombrerería.
            "650500, true",
            // Calzado de tela o de piel sintética, el único que admite el contrato: 6402 caucho o
            // plástico, 6404 textil y 640520, parte superior textil (las zapatillas que destaparon que faltaba).
            "640411, true", "640520, true", "640299, true", "640192, true",
            // Piel auténtica y piezas: no. Unas botas 640391 las interceptó el almacén el 13-dic-2026.
            "640391, false", "640399, false", "640319, false", "640510, false", "640690, false",
            // Y lo que la línea no admite, por mucho que se le parezca.
            "691200, false", "711719, false", "900410, false", "910211, false", "420222, false",})
    @DisplayName("la línea de ropa admite prendas, sombrerería y calzado de tela o sintético, y nada más")
    void theClothingLineAcceptsOnlyClothing(String hs, boolean accepted) {
        assertThat(acceptedByClothingLine(List.of(with(hs)))).isEqualTo(accepted);
    }

    @Test
    @DisplayName("un pedido que mezcla ropa con otra cosa NO puede ir por la línea de ropa")
    void aMixedOrderIsNotClothing() {
        List<ProductEntity> mixed = List.of(with("610910"), with("691200"));

        assertThat(acceptedByClothingLine(mixed))
                .as("basta una taza en la bolsa para que el transportista rechace la guía entera").isFalse();
    }

    @Test
    @DisplayName("varias prendas distintas siguen siendo ropa")
    void severalGarmentsAreStillClothing() {
        assertThat(acceptedByClothingLine(List.of(with("610910"), with("620342"), with("650500")))).isTrue();
    }

    @Test
    @DisplayName("un pedido de prendas y zapatos va entero por la línea de ropa")
    void clothingAndFootwearTravelTogether() {
        assertThat(acceptedByClothingLine(List.of(with("610910"), with("640520"))))
                .as("la línea acepta las dos cosas, así que la bolsa mixta no obliga a cambiar de canal").isTrue();
    }

    @Test
    @DisplayName("unas botas de piel en la bolsa la sacan entera de la línea de ropa")
    void leatherFootwearRemovesTheParcelFromTheClothingLine() {
        assertThat(acceptedByClothingLine(List.of(with("610910"), with("640391"))))
                .as("el almacén intercepta la guía entera, no solo las botas").isFalse();
        assertThat(service.acceptsChannel("YUNEXPRESS", "THPHR", List.of(with("640391")), false))
                .as("la mercancía general sí las lleva").isTrue();
    }

    // ------------------------------------------------------------------ datos que faltan o vienen sucios

    @ParameterizedTest(name = "partida {0} sigue siendo ropa")
    @ValueSource(strings = {" 610910", "610910 ", "6109.10", "61 09 10"})
    @DisplayName("la partida se normaliza: espacios y puntos no cambian de qué capítulo es")
    void normalizesTheHsCode(String hs) {
        assertThat(acceptedByClothingLine(List.of(with(hs)))).isTrue();
    }

    @ParameterizedTest(name = "partida ausente: [{0}]")
    @ValueSource(strings = {"", "   ", "6"})
    @DisplayName("sin partida utilizable no se arriesga la guía: la línea de ropa se descarta")
    void withoutHsCodeItIsDiscarded(String hs) {
        assertThat(acceptedByClothingLine(List.of(with(hs))))
                .as("un producto sin partida ya no se puede activar; la regla cubre los pedidos antiguos").isFalse();
    }

    @Test
    @DisplayName("partida nula: se descarta igual, sin reventar")
    void nullHsCode() {
        assertThat(acceptedByClothingLine(List.of(with(null)))).isFalse();
    }

    @Test
    @DisplayName("sin productos no hay nada que decidir: no se ofrece la línea restringida")
    void withoutProducts() {
        assertThat(acceptedByClothingLine(List.of())).isFalse();
        assertThat(acceptedByClothingLine(null)).isFalse();
    }

    // ------------------------------------------------------------------ qué canales quedan

    @Test
    @DisplayName("un canal de mercancía general admite cualquier mercancía; uno sin regla, ninguna")
    void unrestrictedChannelsAcceptEverything() {
        List<ProductEntity> mug = List.of(with("691200"));

        assertThat(service.acceptsChannel("YUNEXPRESS", "THPHR", mug, false)).isTrue();
        assertThat(service.acceptsChannel("YUNEXPRESS", "CANAL_LIBRE", mug, false))
                .as("un canal sin fila en las reglas NO admite todo: lo que no se conoce, no pasa").isFalse();
        assertThat(service.acceptsChannel("YUNEXPRESS", "FZZXR", mug, false))
                .as("la de ropa solo admite su mercancía, y una taza no lo es").isFalse();
    }

    @Test
    @DisplayName("el canal de ropa con variante AMZ arrastra la misma restricción")
    void theAmazonVariantOfTheClothingLineIsAlsoRestricted() {
        List<ProductEntity> mug = List.of(with("691200"));

        assertThat(service.acceptsChannel("YUNEXPRESS", "FZZXR-AMZ", mug, false))
                .as("es la misma línea con otro nombre: admite lo mismo, y una taza no entra").isFalse();
        assertThat(service.acceptsChannel("YUNEXPRESS", "FZZXR-AMZ", List.of(with("610910")), false)).isTrue();
    }

    @Test
    @DisplayName("el nombre del canal se compara sin distinguir mayúsculas")
    void theChannelIsComparedCaseInsensitively() {
        assertThat(service.acceptsChannel("YUNEXPRESS", "fzzxr", List.of(with("691200")), false)).isFalse();
        assertThat(service.acceptsChannel("YUNEXPRESS", "fzzxr", List.of(with("610910")), false)).isTrue();
    }

    // ------------------------------------------------------------------ las líneas de ropa de 4PX

    @ParameterizedTest(name = "{0} · partida {1} → {2}")
    @CsvSource({
            // «只接收普通服装类产品，包括普通衣服、帽子、围巾、袜子、床上四件套等»
            "S1427, 610910, true", "S1427, 620342, true", "S1427, 650500, true", "S1427, 611595, true",
            // Los juegos de cama son la partida 6302; el resto del capítulo 63 (mantas, cortinas) no entra.
            "S1427, 630221, true", "S1427, 630140, false", "S1427, 630392, false",
            // El calzado NO está en su lista, al contrario que en la línea de ropa de YunExpress.
            "S1427, 640411, false", "S1427, 640399, false",
            // Y lo demás, tampoco.
            "S1427, 420222, false", "S1427, 711719, false",
            // Las otras dos líneas de ropa de 4PX llevan la misma cláusula.
            "S5234, 610910, true", "S5234, 640411, false", "S5537, 610910, true", "S5537, 420222, false",})
    @DisplayName("las líneas de ropa de 4PX admiten prendas, sombreros y juegos de cama — no calzado")
    void fourPxClothingLines(String channel, String hs, boolean accepted) {
        // Lo que se rompía: los siete canales de 4PX se ofrecían para cualquier mercancía, y tres son
        // 服装专线. Un bolso por S1427 se cotizaba, se cobraba y se rechazaba en su almacén.
        assertThat(service.acceptsChannel("FOURPX", channel, List.of(with(hs)), false)).isEqualTo(accepted);
    }

    @Test
    @DisplayName("las líneas generales de 4PX admiten cualquier mercancía sin batería")
    void fourPxGeneralLines() {
        List<ProductEntity> bag = List.of(with("420222"));

        for (String channel : List.of("QC", "O5", "S5058", "S5554")) {
            assertThat(service.acceptsChannel("FOURPX", channel, bag, false)).as(channel).isTrue();
        }
    }

    // ------------------------------------------------------------------ la batería

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({"FOURPX, QC", "FOURPX, O5", "FOURPX, S5058", "FOURPX, S5554", "FOURPX, S1427", "FOURPX, S5234",
            "FOURPX, S5537", "YUNEXPRESS, THPHR", "YUNEXPRESS, FZZXR", "YUNEXPRESS, ZBZXRPH", "YUNEXPRESS, DHZXRPH",})
    @DisplayName("ninguna línea 普货 acepta un bulto con batería")
    void linesWithoutBatteryRejectBatteries(String carrier, String channel) {
        // «本渠道只接收普货，不接收任何带电包裹». Un reloj con pila por una línea 普货 se cotizaba igual.
        List<ProductEntity> garment = List.of(with("610910"));

        assertThat(service.acceptsChannel(carrier, channel, garment, true))
                .as("la mercancía entra, pero el bulto lleva batería y esta línea no la acepta").isFalse();
    }

    @Test
    @DisplayName("la línea 带电 de YunExpress sí acepta batería, y también lo que no la lleva")
    void theBatteryLine() {
        List<ProductEntity> clock = List.of(with("910211"));

        assertThat(service.acceptsChannel("YUNEXPRESS", "THZXR", clock, true)).isTrue();
        assertThat(service.acceptsChannel("YUNEXPRESS", "THZXR", clock, false)).isTrue();
    }

    @Test
    @DisplayName("la regla es de UN transportista: el mismo código en otro no la hereda ni se da por bueno")
    void theRestrictionIsTheCarriers() {
        // Un canal `FZZXR` de 4PX no es la línea de ropa de YunExpress, y tampoco tiene regla propia: al
        // no estar sembrado es desconocido y no se admite. Antes «sin regla» valía «admite todo» y esta
        // pareja se ofrecía para cualquier mercancía.
        assertThat(service.acceptsChannel("FOURPX", "FZZXR", List.of(with("691200")), false)).isFalse();
        assertThat(service.acceptsChannel("YUNEXPRESS", "S1427", List.of(with("610910")), false)).isFalse();
        assertThat(service.acceptsChannel("YUNEXPRESS", "FZZXR", List.of(with("610910")), false)).isTrue();
    }

    // ------------------------------------------------------------------ lo que no se sabe, no pasa

    @Test
    @DisplayName("un producto sin partida no sale por NINGÚN canal, tampoco por los de mercancía general")
    void withoutHsCodeItDoesNotShipEvenViaTheGeneralLine() {
        // Lo que se rompía: por una línea general la partida vacía no se miraba, el pedido se cobraba y
        // la guía fallaba después en `requireCompleteCustoms` con el dinero ya recibido.
        assertThat(service.acceptsChannel("YUNEXPRESS", "THPHR", List.of(with(null)), false)).isFalse();
        assertThat(service.acceptsChannel("FOURPX", "QC", List.of(with("  ")), false)).isFalse();
        assertThat(service.acceptsChannel("FOURPX", "QC", List.of(with("691200"), with("")), false))
                .as("basta un producto sin partida en el pedido").isFalse();
    }

    @Test
    @DisplayName("se puede preguntar cuáles son los productos sin partida, para decírselo al comprador")
    void productsWithoutHsCodeAreFlagged() {
        ProductEntity without = with(null);

        assertThat(service.withoutTariffLine(List.of(with("691200"), without))).containsExactly(without);
        assertThat(service.withoutTariffLine(List.of(with("691200")))).isEmpty();
        assertThat(service.withoutTariffLine(null)).isEmpty();
    }

    @Test
    @DisplayName("un canal sin regla no admite nada, ni siquiera sin batería y con partida")
    void aChannelWithoutRuleAcceptsNothing() {
        assertThat(service.acceptsChannel("FOURPX", "NUEVO", List.of(with("691200")), false)).isFalse();
    }
}
