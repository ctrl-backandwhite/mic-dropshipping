package com.nexaplatform.dropshipping.domain.enums;

import com.nexaplatform.dropshipping.domain.enums.OrderEmailLabel.Translations;

/**
 * El nombre corto de cada paso del seguimiento, en los 8 idiomas. Es lo que lee el comprador en lugar de la frase del
 * transportista. Se llama igual que su {@link ShipmentPhase}; {@code EN_ALMACEN} no está porque no se le enseña.
 */
public enum ShipmentPhaseLabel {

    EN_TRANSITO(new Translations("En tránsito", "In transit", "Em trânsito", "运输中", "En transit", "Unterwegs",
            "In transito", "Onderweg")), EN_ADUANA(
                    new Translations("En aduana", "In customs", "Na alfândega", "清关中", "En douane", "Beim Zoll",
                            "In dogana", "Bij de douane")), EN_DESTINO(
                                    new Translations("En el país de destino", "In the destination country",
                                            "No país de destino", "已到达目的国", "Dans le pays de destination",
                                            "Im Zielland", "Nel paese di destinazione",
                                            "In het land van bestemming")), EN_REPARTO(
                                                    new Translations("En reparto", "Out for delivery", "Em entrega",
                                                            "派送中", "En cours de livraison", "In Zustellung",
                                                            "In consegna", "Wordt bezorgd")), ENTREGADO(
                                                                    new Translations("Entregado", "Delivered",
                                                                            "Entregue", "已签收", "Livré", "Zugestellt",
                                                                            "Consegnato", "Bezorgd")), INCIDENCIA(
                                                                                    new Translations(
                                                                                            "Incidencia en el envío",
                                                                                            "Delivery issue",
                                                                                            "Problema na entrega",
                                                                                            "运输异常",
                                                                                            "Incident de livraison",
                                                                                            "Problem bei der Zustellung",
                                                                                            "Problema con la spedizione",
                                                                                            "Probleem met de zending")), DEVUELTO(
                                                                                                    new Translations(
                                                                                                            "Devuelto al remitente",
                                                                                                            "Returned to sender",
                                                                                                            "Devolvido ao remetente",
                                                                                                            "已退回发件人",
                                                                                                            "Retourné à l'expéditeur",
                                                                                                            "An den Absender zurückgesendet",
                                                                                                            "Restituito al mittente",
                                                                                                            "Teruggestuurd naar de afzender"));

    private final Translations texto;

    ShipmentPhaseLabel(Translations texto) {
        this.texto = texto;
    }

    public static String de(ShipmentPhase fase, String lang) {
        return valueOf(fase.name()).texto.forLanguage(lang);
    }
}
