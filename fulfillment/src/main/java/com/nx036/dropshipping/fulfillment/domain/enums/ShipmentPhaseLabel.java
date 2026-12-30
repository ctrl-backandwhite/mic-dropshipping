package com.nx036.dropshipping.fulfillment.domain.enums;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.messaging.domain.enums.OrderEmailLabel.Translations;

/**
 * El nombre corto de cada paso del seguimiento, en los 8 idiomas. Es lo que lee el comprador en lugar de la frase del
 * transportista. Se llama igual que su {@link ShipmentPhase}; {@code EN_ALMACEN} no está porque no se le enseña.
 */
public enum ShipmentPhaseLabel {

    EN_TRANSITO(new Translations("En tránsito", "In transit", "Em trânsito", "运输中", "En transit", "Unterwegs",
            "In transito", "Onderweg")),
    EN_ADUANA(new Translations("En aduana", "In customs", "Na alfândega", "清关中", "En douane", "Beim Zoll", "In dogana",
            "Bij de douane")),
    EN_DESTINO(new Translations("En el país de destino", "In the destination country", "No país de destino", "已到达目的国",
            "Dans le pays de destination", "Im Zielland", "Nel paese di destinazione", "In het land van bestemming")),
    EN_REPARTO(new Translations("En reparto", "Out for delivery", "Em entrega", "派送中", "En cours de livraison",
            "In Zustellung", "In consegna", "Wordt bezorgd")),
    ENTREGADO(new Translations("Entregado", "Delivered", "Entregue", "已签收", "Livré", "Zugestellt", "Consegnato",
            "Bezorgd")),
    INCIDENCIA(new Translations("Incidencia en el envío", "Delivery issue", "Problema na entrega", "运输异常",
            "Incident de livraison", "Problem bei der Zustellung", "Problema con la spedizione",
            "Probleem met de zending")),
    DEVUELTO(new Translations("Devuelto al remitente", "Returned to sender", "Devolvido ao remetente", "已退回发件人",
            "Retourné à l'expéditeur", "An den Absender zurückgesendet", "Restituito al mittente",
            "Teruggestuurd naar de afzender"));

    /** El paso del seguimiento cuando ha llegado una parte del pedido y queda otra en camino. */
    public static final Translations PARTLY_DELIVERED = new Translations(
            "Ya ha llegado parte de tu pedido; el resto está en camino",
            "Part of your order has arrived; the rest is on its way",
            "Já chegou parte da sua encomenda; o resto está a caminho", "部分商品已送达，其余商品仍在途中",
            "Une partie de votre commande est arrivée ; le reste est en route",
            "Ein Teil deiner Bestellung ist angekommen; der Rest ist unterwegs",
            "È arrivata una parte del tuo ordine; il resto è in viaggio",
            "Een deel van je bestelling is aangekomen; de rest is onderweg");

    private final Translations text;

    ShipmentPhaseLabel(Translations text) {
        this.text = text;
    }

    public static String de(ShipmentPhase phase, String lang) {
        return valueOf(phase.name()).text.forLanguage(lang);
    }
}
