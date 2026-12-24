package com.nx036.dropshipping.currency.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Resultado de actualizar los cambios de divisa: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum CurrencyMessage implements MessageCode {

    RATES_UPDATED("Cambios actualizados desde el proveedor.", "Rates updated from the provider.",
            "Taxas atualizadas a partir do fornecedor.", "已从服务商更新汇率。", "Taux mis à jour depuis le fournisseur.",
            "Kurse vom Anbieter aktualisiert.", "Tassi aggiornati dal fornitore.",
            "Koersen bijgewerkt via de aanbieder."),
    RATES_NOT_RECEIVED("No se han actualizado los cambios: falta la clave del proveedor o no ha devuelto datos.",
            "The rates were not updated: the provider key is missing or it returned no data.",
            "As taxas não foram atualizadas: falta a chave do fornecedor ou este não devolveu dados.",
            "汇率未更新：缺少服务商密钥，或服务商未返回数据。",
            "Les taux n'ont pas été mis à jour : la clé du fournisseur manque ou il n'a renvoyé aucune donnée.",
            "Die Kurse wurden nicht aktualisiert: Der Schlüssel des Anbieters fehlt oder er hat keine Daten geliefert.",
            "I tassi non sono stati aggiornati: manca la chiave del fornitore o non ha restituito dati.",
            "De koersen zijn niet bijgewerkt: de sleutel van de aanbieder ontbreekt of er kwamen geen gegevens terug.");

    private final LocalizedText text;

    CurrencyMessage(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
