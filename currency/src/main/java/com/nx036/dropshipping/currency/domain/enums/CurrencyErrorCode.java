package com.nx036.dropshipping.currency.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Divisas, impuestos y regiones de cada país: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum CurrencyErrorCode implements MessageCode {

    CURRENCY_NOT_FOUND("No trabajamos con la moneda {0}.", "We do not support the currency {0}.",
            "Não trabalhamos com a moeda {0}.", "暂不支持货币 {0}。", "Nous ne prenons pas en charge la devise {0}.",
            "Die Währung {0} wird nicht unterstützt.", "Non supportiamo la valuta {0}.",
            "We ondersteunen de valuta {0} niet.");

    private final LocalizedText text;

    CurrencyErrorCode(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
