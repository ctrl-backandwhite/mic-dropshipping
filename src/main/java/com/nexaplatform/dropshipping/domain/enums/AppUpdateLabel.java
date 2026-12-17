package com.nexaplatform.dropshipping.domain.enums;

import com.nexaplatform.dropshipping.domain.enums.OrderEmailLabel.Translations;

/**
 * Texto del push «Nueva versión disponible», en los 8 idiomas (es, en, pt, zh, fr, de, it, nl). Va en el
 * idioma de cada dispositivo; un idioma no soportado cae al español.
 */
public enum AppUpdateLabel {

    TITLE(new Translations("Nueva versión disponible", "New version available", "Nova versão disponível", "有新版本可用",
            "Nouvelle version disponible", "Neue Version verfügbar", "Nuova versione disponibile",
            "Nieuwe versie beschikbaar")), BODY(
                    new Translations("Actualiza NX036 para disfrutar de las últimas mejoras.",
                            "Update NX036 to enjoy the latest improvements.",
                            "Atualize a NX036 para aproveitar as últimas melhorias.", "请更新 NX036 以体验最新改进。",
                            "Mettez NX036 à jour pour profiter des dernières améliorations.",
                            "Aktualisiere NX036, um die neuesten Verbesserungen zu nutzen.",
                            "Aggiorna NX036 per usufruire degli ultimi miglioramenti.",
                            "Werk NX036 bij om van de nieuwste verbeteringen te genieten."));

    private final Translations texts;

    AppUpdateLabel(Translations texts) {
        this.texts = texts;
    }

    /** Texto en el idioma pedido (2 letras); español si no se reconoce. */
    public String of(String lang) {
        return texts.forLanguage(lang);
    }
}
