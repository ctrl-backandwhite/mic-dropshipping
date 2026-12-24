package com.nx036.dropshipping.shipping.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Transportistas, cobertura y etiquetas: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum ShippingErrorCode implements MessageCode {

    CARRIER_NOT_FOUND("El transportista {0} no existe. Los que hay: {1}.",
            "The carrier {0} does not exist. Available carriers: {1}.",
            "A transportadora {0} não existe. Disponíveis: {1}.", "承运商 {0} 不存在。可用承运商：{1}。",
            "Le transporteur {0} n'existe pas. Transporteurs disponibles : {1}.",
            "Den Versanddienst {0} gibt es nicht. Verfügbar: {1}.", "Il corriere {0} non esiste. Disponibili: {1}.",
            "De vervoerder {0} bestaat niet. Beschikbaar: {1}."),
    CARRIER_UNAVAILABLE("El transportista de este pedido no está disponible.",
            "The carrier for this order is not available.", "A transportadora desta encomenda não está disponível.",
            "该订单的承运商不可用。", "Le transporteur de cette commande n'est pas disponible.",
            "Der Versanddienst dieser Bestellung ist nicht verfügbar.",
            "Il corriere di questo ordine non è disponibile.",
            "De vervoerder van deze bestelling is niet beschikbaar."),
    LABEL_UNAVAILABLE("El transportista {0} no da la etiqueta de este bulto.",
            "The carrier {0} does not provide a label for this parcel.",
            "A transportadora {0} não fornece a etiqueta deste volume.", "承运商 {0} 未提供该包裹的面单。",
            "Le transporteur {0} ne fournit pas l'étiquette de ce colis.",
            "Der Versanddienst {0} liefert kein Etikett für dieses Paket.",
            "Il corriere {0} non fornisce l'etichetta di questo collo.",
            "De vervoerder {0} levert geen label voor dit pakket."),
    LABEL_NOT_CANCELLED(
            "El transportista no ha podido anular la guía del bulto {0}. Probablemente el paquete ya salió de su almacén.",
            "The carrier could not cancel the label for parcel {0}. The parcel has probably already left its warehouse.",
            "A transportadora não conseguiu anular a guia do volume {0}. Provavelmente já saiu do armazém.",
            "承运商无法取消包裹 {0} 的运单，包裹可能已离开其仓库。",
            "Le transporteur n'a pas pu annuler le bordereau du colis {0}. Le colis a probablement déjà quitté son entrepôt.",
            "Der Versanddienst konnte den Versandschein für Paket {0} nicht stornieren. Wahrscheinlich hat es das Lager schon verlassen.",
            "Il corriere non è riuscito ad annullare la lettera di vettura del collo {0}. Probabilmente è già uscito dal magazzino.",
            "De vervoerder kon het verzendlabel van pakket {0} niet annuleren. Waarschijnlijk heeft het pakket het magazijn al verlaten."),
    DELIVERY_DAYS_INVALID("El plazo mínimo ({0}) no puede ser mayor que el máximo ({1}).",
            "The minimum delivery time ({0}) cannot be longer than the maximum ({1}).",
            "O prazo mínimo ({0}) não pode ser superior ao máximo ({1}).", "最短时效（{0}）不能大于最长时效（{1}）。",
            "Le délai minimum ({0}) ne peut pas dépasser le délai maximum ({1}).",
            "Die Mindestlieferzeit ({0}) darf nicht länger als die Höchstlieferzeit ({1}) sein.",
            "Il tempo minimo ({0}) non può superare il massimo ({1}).",
            "De minimale levertijd ({0}) mag niet langer zijn dan de maximale ({1})."),
    COVERAGE_WILDCARD_NOT_ALLOWED("La cobertura se indica país a país: aquí no vale el comodín *.",
            "Coverage is set country by country: the * wildcard is not allowed here.",
            "A cobertura é indicada país a país: aqui não é aceite o caráter *.", "覆盖范围需按国家逐一设置：此处不能使用通配符 *。",
            "La couverture se définit pays par pays : le caractère * n'est pas accepté ici.",
            "Die Abdeckung wird pro Land angegeben: Der Platzhalter * ist hier nicht erlaubt.",
            "La copertura si indica paese per paese: qui il carattere * non è ammesso.",
            "De dekking wordt per land ingesteld: het jokerteken * mag hier niet."),
    COUNTRY_CODE_INVALID("{0} no es un código de país de dos letras.", "{0} is not a two-letter country code.",
            "{0} não é um código de país de duas letras.", "{0} 不是两位字母的国家代码。",
            "{0} n'est pas un code pays à deux lettres.", "{0} ist kein Ländercode mit zwei Buchstaben.",
            "{0} non è un codice paese di due lettere.", "{0} is geen landcode van twee letters."),
    DESTINATION_NOT_SERVED("No enviamos a este destino ({0}). Elige otro país.",
            "We do not ship to this destination ({0}). Choose another country.",
            "Não enviamos para este destino ({0}). Escolha outro país.", "我们不配送至该目的地（{0}）。请选择其他国家。",
            "Nous ne livrons pas cette destination ({0}). Choisissez un autre pays.",
            "Wir liefern nicht an dieses Ziel ({0}). Wähle ein anderes Land.",
            "Non spediamo a questa destinazione ({0}). Scegli un altro paese.",
            "We verzenden niet naar deze bestemming ({0}). Kies een ander land.");

    private final LocalizedText text;

    ShippingErrorCode(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
