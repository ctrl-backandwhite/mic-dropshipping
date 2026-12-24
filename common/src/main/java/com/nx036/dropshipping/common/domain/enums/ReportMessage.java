package com.nx036.dropshipping.common.domain.enums;

/** Informes de cargas masivas: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum ReportMessage implements MessageCode {

    ROW_FAILED("Fila {0}: {1}", "Row {0}: {1}", "Linha {0}: {1}", "第 {0} 行：{1}", "Ligne {0} : {1}", "Zeile {0}: {1}",
            "Riga {0}: {1}", "Rij {0}: {1}");

    private final LocalizedText text;

    ReportMessage(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
