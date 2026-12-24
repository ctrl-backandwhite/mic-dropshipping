package com.nx036.dropshipping.customs.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Impuestos, partidas y grupos de declaración: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum CustomsErrorCode implements MessageCode {

    TAX_RATE_NOT_FOUND("No hay un tipo de impuesto para {0}.", "There is no tax rate for {0}.",
            "Não existe uma taxa de imposto para {0}.", "没有 {0} 的税率。", "Aucun taux de taxe n'est défini pour {0}.",
            "Für {0} gibt es keinen Steuersatz.", "Non c'è un'aliquota per {0}.",
            "Er is geen belastingtarief voor {0}."),
    TAX_REGION_NOT_FOUND("No se ha encontrado la región {1} de {0}.", "Region {1} of {0} was not found.",
            "Não foi possível encontrar a região {1} de {0}.", "未找到 {0} 的 {1} 地区。",
            "La région {1} de {0} est introuvable.", "Die Region {1} von {0} wurde nicht gefunden.",
            "La regione {1} di {0} non è stata trovata.", "De regio {1} van {0} is niet gevonden."),
    DECLARATION_GROUP_NOT_FOUND("No se ha encontrado el grupo de declaración.", "Declaration group not found.",
            "Não foi possível encontrar o grupo de declaração.", "未找到该申报分组。", "Groupe de déclaration introuvable.",
            "Deklarationsgruppe nicht gefunden.", "Gruppo di dichiarazione non trovato.",
            "Aangiftegroep niet gevonden."),
    DECLARATION_GROUP_WITHOUT_ENGLISH("No se puede aprobar un grupo sin descripción en inglés.",
            "A group without an English description cannot be approved.",
            "Não é possível aprovar um grupo sem descrição em inglês.", "没有英文描述的分组无法批准。",
            "Un groupe sans description en anglais ne peut pas être approuvé.",
            "Eine Gruppe ohne englische Beschreibung kann nicht freigegeben werden.",
            "Non è possibile approvare un gruppo senza descrizione in inglese.",
            "Een groep zonder Engelse omschrijving kan niet worden goedgekeurd.");

    private final LocalizedText text;

    CustomsErrorCode(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
