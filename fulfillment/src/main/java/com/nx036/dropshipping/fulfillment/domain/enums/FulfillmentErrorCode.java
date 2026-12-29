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
            "Er bestaat al een magazijn met de code {0}."),
    JOINT_DISABLED("Juntar pedidos en un solo paquete está desactivado.",
            "Combining orders into one parcel is switched off.", "Juntar encomendas num só pacote está desativado.",
            "合并订单为一个包裹的功能已关闭。", "Le regroupement de commandes en un seul colis est désactivé.",
            "Das Zusammenlegen von Bestellungen in ein Paket ist deaktiviert.",
            "L'unione degli ordini in un solo pacco è disattivata.",
            "Bestellingen samenvoegen in één pakket is uitgeschakeld."),
    JOINT_NOT_POSSIBLE(
            "Estos pedidos ya no se pueden juntar: alguno ha cambiado, ya tiene guía o no caben en un solo paquete. Recarga la página.",
            "These orders can no longer be combined: one has changed, already has a waybill or they do not fit in one parcel. Reload the page.",
            "Estas encomendas já não se podem juntar: alguma mudou, já tem guia ou não cabem num só pacote. Recarregue a página.",
            "这些订单已无法合并：其中有订单已变更、已有运单，或无法装入一个包裹。请刷新页面。",
            "Ces commandes ne peuvent plus être regroupées : l'une a changé, a déjà un bordereau ou elles ne tiennent pas dans un seul colis. Rechargez la page.",
            "Diese Bestellungen lassen sich nicht mehr zusammenlegen: Eine hat sich geändert, hat schon einen Frachtbrief oder sie passen nicht in ein Paket. Lade die Seite neu.",
            "Questi ordini non si possono più unire: uno è cambiato, ha già una lettera di vettura o non stanno in un solo pacco. Ricarica la pagina.",
            "Deze bestellingen kunnen niet meer worden samengevoegd: er is er een gewijzigd, heeft al een vrachtbrief of ze passen niet in één pakket. Laad de pagina opnieuw."),
    JOINT_ALREADY_ISSUED("La guía común ya está emitida: estos pedidos ya no se pueden separar.",
            "The shared waybill has already been issued: these orders can no longer be separated.",
            "A guia comum já foi emitida: estas encomendas já não se podem separar.", "共用运单已开出，这些订单无法再拆分。",
            "Le bordereau commun est déjà émis : ces commandes ne peuvent plus être séparées.",
            "Der gemeinsame Frachtbrief ist bereits ausgestellt: Diese Bestellungen lassen sich nicht mehr trennen.",
            "La lettera di vettura comune è già stata emessa: questi ordini non si possono più separare.",
            "De gezamenlijke vrachtbrief is al uitgegeven: deze bestellingen kunnen niet meer worden gescheiden.");

    private final LocalizedText text;

    FulfillmentErrorCode(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
