package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment.YunExpressFulfillmentService.ParcelDeclaration;
import com.nx036.dropshipping.orders.application.service.OrderDeclaration;
import com.nx036.dropshipping.shipping.application.service.CustomsDutyLinesService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Declaración aduanera que viaja en {@code declaration_info[]} al crear el envío.
 *
 * <p>El caso que protege este test se descubrió despachando un pedido real contra el sandbox: YunExpress
 * rechazó la guía con {@code CName : 必填，且不得为纯数字或纯字母}. El nombre chino no es opcional y no
 * vale con texto latino — y en el catálogo actual la columna {@code product.title_zh} está poblada con el
 * título en español, así que un CName "presente pero sin ideogramas" es exactamente el error a detectar.
 */
class YunExpressCustomsDeclarationTest {

    private final YunExpressFulfillmentService service = new YunExpressFulfillmentService(null, null, null,
            new CustomsDutyLinesService(null), null, null, null, null, null,
            new OrderDeclaration(null, new CustomsDutyLinesService(null)), null);

    private static ParcelDeclaration line(String eName, String cName) {
        return new ParcelDeclaration(eName, cName, "6109100000", "none", "CN", 1, 12.5, "USD", 0.3, "Cotton",
                "Daily wear", "https://example.com/p/1", "SKU-1", null, null, null);
    }

    @Test
    void detectsAMissingOrLatinScriptChineseName() {
        List<ParcelDeclaration> parcels = List.of(line("Men's quartz watch", "Reloj de pulsera para hombre"), // el bug real: español en CName
                line("Mesh office chair", null), line("Cotton T-shirt", "1234"));

        List<String> gaps = service.customsGaps(parcels);

        assertThat(gaps).hasSize(3).allMatch(g -> g.startsWith("sin nombre en chino (CName)"));
    }

    @Test
    void aCompleteDeclarationHasNoGaps() {
        assertThat(service.customsGaps(List.of(line("Men's quartz watch", "男士石英手表长方形表壳不锈钢表带")))).isEmpty();
    }

    @Test
    void recognizesIdeogramsAndRejectsLatinOrNumericText() {
        assertThat(YunExpressFulfillmentService.hasChinese("男士石英手表")).isTrue();
        // Mezcla habitual en los títulos de 1688: ideogramas + cifras/letras.
        assertThat(YunExpressFulfillmentService.hasChinese("2024新款 T恤")).isTrue();
        assertThat(YunExpressFulfillmentService.hasChinese("Reloj de pulsera")).isFalse();
        assertThat(YunExpressFulfillmentService.hasChinese("123456")).isFalse();
        assertThat(YunExpressFulfillmentService.hasChinese("")).isFalse();
        assertThat(YunExpressFulfillmentService.hasChinese(null)).isFalse();
    }

    @Test
    void stillDetectsTheOtherCustomsGaps() {
        ParcelDeclaration withoutHsCode = new ParcelDeclaration("Watch", "手表", null, "none", "CN", 1, 12.5, "USD", 0.3,
                null, null, null, "SKU-2", null, null, null);
        ParcelDeclaration withoutWeightOrValue = new ParcelDeclaration("Watch", "手表", "9102190000", "none", "CN", 1,
                0.0, "USD", 0.0, null, null, null, "SKU-3", null, null, null);

        assertThat(service.customsGaps(List.of(withoutHsCode))).anyMatch(g -> g.startsWith("sin partida arancelaria"));
        assertThat(service.customsGaps(List.of(withoutWeightOrValue))).anyMatch(g -> g.startsWith("sin peso unitario"))
                .anyMatch(g -> g.startsWith("sin valor declarado"));
    }
}
