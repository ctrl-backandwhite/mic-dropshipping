package com.nx036.dropshipping.fulfillment.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Compra al proveedor, almacén, guías e incidencias: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum FulfillmentErrorCode implements MessageCode {

    SHIPMENT_NOT_FOUND("No se ha encontrado el envío.", "Shipment not found.", "Não foi possível encontrar o envio.",
            "未找到该货件。", "Expédition introuvable.", "Sendung nicht gefunden.", "Spedizione non trovata.",
            "Zending niet gevonden."),
    INCIDENT_NOT_FOUND("No se ha encontrado la incidencia.", "Incident not found.",
            "Não foi possível encontrar a ocorrência.", "未找到该异常记录。", "Incident introuvable.", "Vorfall nicht gefunden.",
            "Segnalazione di problema non trovata.", "Incident niet gevonden."),
    PURCHASE_NOT_FOUND(
            "No se ha encontrado la compra. Puede que se haya cancelado desde otra pantalla: recarga la página.",
            "Purchase not found. It may have been cancelled from another screen: reload the page.",
            "Não foi possível encontrar a compra. Pode ter sido cancelada noutro ecrã: recarregue a página.",
            "未找到该采购单。它可能已在其他页面取消：请刷新页面。",
            "Achat introuvable. Il a peut-être été annulé depuis un autre écran : rechargez la page.",
            "Einkauf nicht gefunden. Vielleicht wurde er in einem anderen Fenster storniert: Lade die Seite neu.",
            "Acquisto non trovato. Forse è stato annullato da un'altra schermata: ricarica la pagina.",
            "Inkoop niet gevonden. Misschien is die vanuit een ander scherm geannuleerd: laad de pagina opnieuw."),
    PACK_ORDER_NOT_FOUND("Este pedido no está registrado en el almacén.",
            "This order is not registered at the warehouse.", "Esta encomenda não está registada no armazém.",
            "该订单未在仓库登记。", "Cette commande n'est pas enregistrée à l'entrepôt.",
            "Diese Bestellung ist nicht im Lager registriert.", "Questo ordine non è registrato in magazzino.",
            "Deze bestelling is niet bij het magazijn geregistreerd."),
    CANCEL_REASON_LENGTH("El motivo debe tener entre {0} y {1} caracteres.",
            "The reason must be between {0} and {1} characters long.", "O motivo deve ter entre {0} e {1} caracteres.",
            "原因须为 {0} 到 {1} 个字符。", "Le motif doit contenir entre {0} et {1} caractères.",
            "Der Grund muss zwischen {0} und {1} Zeichen lang sein.", "Il motivo deve avere tra {0} e {1} caratteri.",
            "De reden moet tussen {0} en {1} tekens lang zijn."),
    WAREHOUSE_NOT_FOUND("No se ha encontrado el almacén.", "Warehouse not found.",
            "Não foi possível encontrar o armazém.", "未找到该仓库。", "Entrepôt introuvable.", "Lager nicht gefunden.",
            "Magazzino non trovato.", "Magazijn niet gevonden."),
    WAREHOUSE_CODE_TAKEN("Ya existe un almacén con el código {0}.", "A warehouse with the code {0} already exists.",
            "Já existe um armazém com o código {0}.", "代码为 {0} 的仓库已存在。", "Un entrepôt avec le code {0} existe déjà.",
            "Es gibt bereits ein Lager mit dem Code {0}.", "Esiste già un magazzino con il codice {0}.",
            "Er bestaat al een magazijn met de code {0}.");

    private final LocalizedText text;

    FulfillmentErrorCode(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
