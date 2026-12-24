package com.nx036.dropshipping.catalog.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Nombres y motivos del catálogo: los textos que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum CatalogMessage implements MessageCode {

    FIELD_ENGLISH_NAME("nombre en inglés (EName)", "English name (EName)", "nome em inglês (EName)", "英文品名（EName）",
            "nom en anglais (EName)", "englischer Name (EName)", "nome in inglese (EName)", "Engelse naam (EName)"),
    FIELD_CHINESE_NAME("nombre en chino (CName)", "Chinese name (CName)", "nome em chinês (CName)", "中文品名（CName）",
            "nom en chinois (CName)", "chinesischer Name (CName)", "nome in cinese (CName)", "Chinese naam (CName)"),
    FIELD_HS_CODE("partida arancelaria (HSCode)", "tariff code (HSCode)", "posição pautal (HSCode)", "税号（HSCode）",
            "position tarifaire (HSCode)", "Zolltarifnummer (HSCode)", "voce doganale (HSCode)", "tariefcode (HSCode)"),
    FIELD_UNIT_WEIGHT("peso unitario (UnitWeight)", "unit weight (UnitWeight)", "peso unitário (UnitWeight)",
            "单件重量（UnitWeight）", "poids unitaire (UnitWeight)", "Stückgewicht (UnitWeight)",
            "peso unitario del pezzo (UnitWeight)", "stuksgewicht (UnitWeight)"),
    FIELD_DECLARED_VALUE("valor declarado (UnitPrice)", "declared value (UnitPrice)",
            "valor declarado por unidade (UnitPrice)", "申报价值（UnitPrice）", "valeur déclarée (UnitPrice)",
            "deklarierter Wert (UnitPrice)", "valore dichiarato (UnitPrice)", "aangegeven waarde (UnitPrice)"),
    FIELD_ORIGIN_COUNTRY("país de origen (CountryOfOrigin)", "country of origin (CountryOfOrigin)",
            "país de origem (CountryOfOrigin)", "原产国（CountryOfOrigin）", "pays d'origine (CountryOfOrigin)",
            "Ursprungsland (CountryOfOrigin)", "paese di origine (CountryOfOrigin)",
            "land van oorsprong (CountryOfOrigin)"),
    MISSING_DATA("{0}: falta {1}", "{0}: missing {1}", "{0}: está em falta {1}", "{0}：缺少 {1}", "{0} : il manque {1}",
            "{0}: Es fehlt {1}", "{0}: manca {1}", "{0}: {1} ontbreekt"),
    WITHOUT_FIELD("sin {0}: {1}", "no {0}: {1}", "sem {0}: {1}", "缺少{0}：{1}", "sans {0} : {1}", "ohne {0}: {1}",
            "senza {0}: {1}", "zonder {0}: {1}");

    private final LocalizedText text;

    CatalogMessage(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
