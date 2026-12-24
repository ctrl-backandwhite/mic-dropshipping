package com.nx036.dropshipping.shipping.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Motivos por los que un envío no se cotiza o no se emite: los textos que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum ShippingMessage implements MessageCode {

    CHANNEL_REJECTS_ORDER(
            "{0}: el pedido {1} no se emite. {2}. Corrige el pedido o el contrato del canal y relanza el envío.",
            "{0}: order {1} is not issued. {2}. Correct the order or the channel contract and relaunch the shipment.",
            "{0}: a encomenda {1} não é emitida. {2}. Corrija a encomenda ou o contrato do canal e relance o envio.",
            "{0}：订单 {1} 不予出单。{2}。请更正订单或渠道合同后重新发起发货。",
            "{0} : la commande {1} n'est pas émise. {2}. Corrigez la commande ou le contrat du canal et relancez l'envoi.",
            "{0}: Bestellung {1} wird nicht ausgestellt. {2}. Korrigiere die Bestellung oder den Kanalvertrag und starte den Versand neu.",
            "{0}: l'ordine {1} non viene emesso. {2}. Correggi l'ordine o il contratto del canale e rilancia la spedizione.",
            "{0}: bestelling {1} wordt niet uitgegeven. {2}. Corrigeer de bestelling of het kanaalcontract en start de zending opnieuw."),
    SENDER_INCOMPLETE("{0}: el pedido {1} no se emite porque falta {2}. Configúralo en el servidor y relanza el envío.",
            "{0}: order {1} is not issued because this is missing: {2}. Set it on the server and relaunch the shipment.",
            "{0}: a encomenda {1} não é emitida porque falta {2}. Configure-o no servidor e relance o envio.",
            "{0}：订单 {1} 不予出单，缺少{2}。请在服务器上配置后重新发起发货。",
            "{0} : la commande {1} n'est pas émise car il manque {2}. Configurez-le sur le serveur et relancez l'envoi.",
            "{0}: Bestellung {1} wird nicht ausgestellt, weil Folgendes fehlt: {2}. Trag es auf dem Server ein und starte den Versand neu.",
            "{0}: l'ordine {1} non viene emesso perché manca {2}. Configuralo sul server e rilancia la spedizione.",
            "{0}: bestelling {1} wordt niet uitgegeven omdat dit ontbreekt: {2}. Stel het in op de server en start de zending opnieuw."),
    MINIMUM_VALUE("mín. {0}", "min. {0}", "mín. {0}", "最低 {0}", "min. {0}", "mind. {0}", "min. {0}", "min. {0}"),
    RATES_MEASURED("medido", "measured", "medido", "已测算", "mesuré", "gemessen", "misurato", "gemeten"),
    NO_USABLE_CHANNEL("ningún transportista cotizó un canal utilizable para ese destino",
            "no carrier quoted a usable channel for that destination",
            "nenhuma transportadora cotou um canal utilizável para esse destino", "没有承运商为该目的地报出可用渠道",
            "aucun transporteur n'a proposé de canal utilisable pour cette destination",
            "kein Spediteur hat für dieses Ziel einen nutzbaren Kanal angeboten",
            "nessun corriere ha quotato un canale utilizzabile per quella destinazione",
            "geen vervoerder gaf een bruikbaar kanaal op voor die bestemming");

    private final LocalizedText text;

    ShippingMessage(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
