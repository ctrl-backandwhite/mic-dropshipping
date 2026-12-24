package com.nx036.dropshipping.catalog.application.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** La basura que el raspado de 1688 dejaba en la ficha china (89 fichas en PRE, 22-dic-2026). */
@DisplayName("Qué texto vale para la ficha china")
class ChineseProductSheetTextTest {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ",
            "{\"styleType\":\"offer-type-1\",\"items\":\"1044957431501,1044957431502\",\"title\":\"热销推荐\"}",
            "{&quot;styleType&quot;:&quot;offer-type-1&quot;,&quot;items&quot;:&quot;1044957431501&quot;}",
            "var desc=' '; null null null", "null null null", "fghdhd ghfdhfghhd", "Zapatillas de mujer"})
    @DisplayName("sin ideogramas o con el widget de 1688 no vale")
    void garbage(String text) {
        assertThat(ChineseProductSheetText.isUseful(text)).isFalse();
    }

    @Test
    @DisplayName("un texto chino vale, aunque mezcle letras latinas")
    void chinese() {
        assertThat(ChineseProductSheetText.isUseful("T恤男拼接圆领上衣 XL")).isTrue();
    }
}
