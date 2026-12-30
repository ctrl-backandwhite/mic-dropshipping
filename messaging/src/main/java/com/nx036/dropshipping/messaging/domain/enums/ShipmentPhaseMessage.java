package com.nx036.dropshipping.messaging.domain.enums;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.messaging.domain.enums.OrderEmailLabel.Translations;

/**
 * Textos del aviso al comprador por cada fase del envío, en los 8 idiomas (es, en, pt, zh, fr, de, it, nl).
 *
 * <p>Un aviso por (bulto, fase), con texto PROPIO: el texto que manda el transportista queda como detalle
 * del hito del seguimiento y nunca como asunto del correo (llega en chino o en inglés y sin traducir).
 * Sirve a los tres canales —correo, buzón de la aplicación y push— para que digan lo mismo.
 *
 * <p>Los cuerpos llevan el marcador {@code {order}}. {@link #ddu(String)} es la frase que se añade cuando el
 * destino va en DDU: el impuesto se paga al recibir, y quien no lo sabe rechaza el paquete en la puerta.
 */
public enum ShipmentPhaseMessage {

    SHIPPED(new Translations("Tu pedido va en camino", "Your order is on its way", "A sua encomenda está a caminho",
            "您的订单已发出", "Votre commande est en route", "Deine Bestellung ist unterwegs", "Il tuo ordine è in viaggio",
            "Je bestelling is onderweg"),
            new Translations("Tu pedido {order} ha salido y ya viaja hacia ti.",
                    "Your order {order} has shipped and is on its way to you.",
                    "A sua encomenda {order} foi enviada e já viaja até si.", "您的订单 {order} 已发出，正在送往您的途中。",
                    "Votre commande {order} a été expédiée et voyage vers vous.",
                    "Deine Bestellung {order} wurde versandt und ist auf dem Weg zu dir.",
                    "Il tuo ordine {order} è stato spedito ed è in viaggio verso di te.",
                    "Je bestelling {order} is verzonden en is onderweg naar jou.")),
    OUT_FOR_DELIVERY(
            new Translations("Tu pedido está en reparto", "Your order is out for delivery",
                    "A sua encomenda está em distribuição", "您的订单正在派送", "Votre commande est en cours de livraison",
                    "Deine Bestellung ist in Zustellung", "Il tuo ordine è in consegna",
                    "Je bestelling is onderweg voor bezorging"),
            new Translations(
                    "Tu pedido {order} está en reparto: el repartidor lo lleva hoy o en los próximos días a tu dirección.",
                    "Your order {order} is out for delivery: the courier is bringing it to your address today or in the next few days.",
                    "A sua encomenda {order} está em distribuição: o estafeta leva-a à sua morada hoje ou nos próximos dias.",
                    "您的订单 {order} 正在派送：快递员将在今天或未来几天送到您的地址。",
                    "Votre commande {order} est en cours de livraison : le livreur l'apporte à votre adresse aujourd'hui ou dans les prochains jours.",
                    "Deine Bestellung {order} ist in Zustellung: der Zusteller bringt sie heute oder in den nächsten Tagen zu deiner Adresse.",
                    "Il tuo ordine {order} è in consegna: il corriere lo porta al tuo indirizzo oggi o nei prossimi giorni.",
                    "Je bestelling {order} is onderweg voor bezorging: de bezorger brengt hem vandaag of de komende dagen naar je adres.")),
    DELIVERED(
            new Translations("Tu pedido ha sido entregado", "Your order has been delivered",
                    "A sua encomenda foi entregue", "您的订单已送达", "Votre commande a été livrée",
                    "Deine Bestellung wurde geliefert", "Il tuo ordine è stato consegnato", "Je bestelling is bezorgd"),
            new Translations("Tu pedido {order} ha sido entregado. ¡Esperamos que lo disfrutes!",
                    "Your order {order} has been delivered. We hope you enjoy it!",
                    "A sua encomenda {order} foi entregue. Esperamos que goste!", "您的订单 {order} 已送达。希望您满意！",
                    "Votre commande {order} a été livrée. Nous espérons qu'elle vous plaira !",
                    "Deine Bestellung {order} wurde geliefert. Wir hoffen, sie gefällt dir!",
                    "Il tuo ordine {order} è stato consegnato. Ci auguriamo che ti piaccia!",
                    "Je bestelling {order} is bezorgd. We hopen dat je ervan geniet!")),
    INCIDENT(
            new Translations("Hay una incidencia con tu envío", "There is an issue with your shipment",
                    "Há um problema com o seu envio", "您的包裹出现了问题", "Un problème est survenu avec votre colis",
                    "Es gibt ein Problem mit deiner Sendung", "C'è un problema con la tua spedizione",
                    "Er is een probleem met je zending"),
            new Translations(
                    "Ha surgido una incidencia con el envío de tu pedido {order}. Nuestro equipo ya lo está revisando con el transportista y te avisaremos en cuanto se resuelva.",
                    "An issue has come up with the shipment of your order {order}. Our team is already looking into it with the carrier and we will let you know as soon as it is resolved.",
                    "Surgiu um problema com o envio da sua encomenda {order}. A nossa equipa já está a analisá-lo com a transportadora e avisamos assim que ficar resolvido.",
                    "您的订单 {order} 的包裹出现了问题。我们的团队正在与承运商核实，问题解决后会立即通知您。",
                    "Un problème est survenu avec l'expédition de votre commande {order}. Notre équipe l'examine déjà avec le transporteur et vous préviendra dès sa résolution.",
                    "Bei der Sendung deiner Bestellung {order} ist ein Problem aufgetreten. Unser Team klärt es bereits mit dem Spediteur und meldet sich, sobald es gelöst ist.",
                    "È sorto un problema con la spedizione del tuo ordine {order}. Il nostro team lo sta già verificando con il corriere e ti avviseremo appena risolto.",
                    "Er is een probleem met de verzending van je bestelling {order}. Ons team bekijkt het al met de vervoerder en laat het je weten zodra het is opgelost.")),
    RETURNED(new Translations("Tu paquete vuelve al origen", "Your parcel is being returned",
            "A sua encomenda está a ser devolvida", "您的包裹正在退回", "Votre colis est en retour", "Dein Paket geht zurück",
            "Il tuo pacco sta tornando indietro", "Je pakket gaat terug naar de afzender"),
            new Translations(
                    "El paquete de tu pedido {order} no ha podido entregarse y vuelve al origen. Nos pondremos en contacto contigo para decidir juntos cómo seguir.",
                    "The parcel of your order {order} could not be delivered and is being returned. We will contact you to decide together how to proceed.",
                    "A sua encomenda {order} não pôde ser entregue e está a ser devolvida. Entraremos em contacto consigo para decidirmos como proceder.",
                    "您的订单 {order} 的包裹无法投递，正在退回。我们会与您联系，共同商定后续处理方式。",
                    "Le colis de votre commande {order} n'a pas pu être livré et retourne à l'expéditeur. Nous vous contacterons pour décider ensemble de la suite.",
                    "Das Paket deiner Bestellung {order} konnte nicht zugestellt werden und geht zurück. Wir melden uns bei dir, um gemeinsam das weitere Vorgehen zu klären.",
                    "Il pacco del tuo ordine {order} non ha potuto essere consegnato e sta tornando indietro. Ti contatteremo per decidere insieme come procedere.",
                    "Het pakket van je bestelling {order} kon niet worden bezorgd en gaat terug. We nemen contact met je op om samen te bepalen hoe we verdergaan.")),
    /** Una parte del pedido sale a reparto y queda otra por salir. No se habla de paquetes: es una sola compra. */
    PARTLY_OUT_FOR_DELIVERY(new Translations("Parte de tu pedido está en reparto",
            "Part of your order is out for delivery", "Parte da sua encomenda está em distribuição", "您的部分商品正在派送",
            "Une partie de votre commande est en cours de livraison", "Ein Teil deiner Bestellung ist in Zustellung",
            "Una parte del tuo ordine è in consegna", "Een deel van je bestelling is onderweg voor bezorging"),
            new Translations(
                    "Una parte de tu pedido {order} está en reparto: llegará hoy o en los próximos días a tu dirección. El resto está en camino.",
                    "Part of your order {order} is out for delivery and will reach your address today or in the next few days. The rest is on its way.",
                    "Uma parte da sua encomenda {order} está em distribuição: chega à sua morada hoje ou nos próximos dias. O resto está a caminho.",
                    "您的订单 {order} 有部分商品正在派送，将在今天或未来几天送达您的地址。其余商品仍在途中。",
                    "Une partie de votre commande {order} est en cours de livraison : elle arrivera à votre adresse aujourd'hui ou dans les prochains jours. Le reste est en route.",
                    "Ein Teil deiner Bestellung {order} ist in Zustellung und kommt heute oder in den nächsten Tagen bei dir an. Der Rest ist unterwegs.",
                    "Una parte del tuo ordine {order} è in consegna: arriverà al tuo indirizzo oggi o nei prossimi giorni. Il resto è in viaggio.",
                    "Een deel van je bestelling {order} is onderweg voor bezorging en komt vandaag of de komende dagen bij je aan. De rest is onderweg.")),
    /**
     * Ha llegado parte del pedido y el resto sigue en camino. No sale de una fase (el pedido entero sigue «en camino»):
     * sin él, quien abre la primera caja cree que le falta mercancía.
     */
    PARCEL_DELIVERED(
            new Translations("Ya ha llegado parte de tu pedido", "Part of your order has arrived",
                    "Já chegou parte da sua encomenda", "您的部分商品已送达", "Une partie de votre commande est arrivée",
                    "Ein Teil deiner Bestellung ist angekommen", "È arrivata una parte del tuo ordine",
                    "Een deel van je bestelling is aangekomen"),
            new Translations(
                    "Ya ha llegado parte de tu pedido {order}; el resto está en camino. Te avisaremos cuando llegue.",
                    "Part of your order {order} has arrived; the rest is on its way. We will let you know when it arrives.",
                    "Já chegou parte da sua encomenda {order}; o resto está a caminho. Avisaremos quando chegar.",
                    "您的订单 {order} 已有部分商品送达，其余商品仍在途中，送达时我们会通知您。",
                    "Une partie de votre commande {order} est arrivée ; le reste est en route. Nous vous préviendrons à son arrivée.",
                    "Ein Teil deiner Bestellung {order} ist angekommen; der Rest ist unterwegs. Wir sagen dir Bescheid, wenn er da ist.",
                    "È arrivata una parte del tuo ordine {order}; il resto è in viaggio. Ti avviseremo quando arriva.",
                    "Een deel van je bestelling {order} is aangekomen; de rest is onderweg. We laten het je weten zodra het er is."));

    private static final Translations DDU = new Translations(
            "Recuerda: en tu país los impuestos de importación se pagan al recibir el paquete, y no están incluidos en lo que pagaste.",
            "Remember: in your country import taxes are paid when you receive the parcel and are not included in what you paid.",
            "Lembre-se: no seu país os impostos de importação são pagos ao receber a encomenda e não estão incluídos no que pagou.",
            "请注意：在您所在的国家，进口税费需在收件时支付，不包含在您已支付的金额中。",
            "À noter : dans votre pays, les taxes d'importation se paient à la réception du colis et ne sont pas incluses dans ce que vous avez payé.",
            "Bitte beachte: In deinem Land werden Einfuhrabgaben bei der Zustellung fällig und sind nicht im bezahlten Preis enthalten.",
            "Ricorda: nel tuo paese le imposte di importazione si pagano alla consegna del pacco e non sono incluse in quanto hai pagato.",
            "Let op: in jouw land betaal je invoerbelasting bij ontvangst van het pakket; die is niet inbegrepen in wat je hebt betaald.");

    private final Translations title;
    private final Translations body;

    ShipmentPhaseMessage(Translations title, Translations body) {
        this.title = title;
        this.body = body;
    }

    /** El mensaje de una fase, o {@code null} si esa fase no se avisa por aquí. */
    public static ShipmentPhaseMessage of(ShipmentPhase phase) {
        if (phase == null) {
            return null;
        }
        return switch (phase) {
            case EN_TRANSITO -> SHIPPED;
            case EN_REPARTO -> OUT_FOR_DELIVERY;
            case ENTREGADO -> DELIVERED;
            case INCIDENCIA -> INCIDENT;
            case DEVUELTO -> RETURNED;
            case EN_ALMACEN, EN_ADUANA, EN_DESTINO -> null;
        };
    }

    /** El mensaje de una fase a la que solo ha llegado una parte del pedido. */
    public static ShipmentPhaseMessage of(ShipmentPhase phase, boolean partial) {
        return partial && phase == ShipmentPhase.EN_REPARTO ? PARTLY_OUT_FOR_DELIVERY : of(phase);
    }

    public String title(String lang) {
        return title.forLanguage(lang);
    }

    /** Cuerpo con el número de pedido en claro (buzón y push). */
    public String body(String lang, String order) {
        return body.forLanguage(lang).replace("{order}", order != null ? order : "");
    }

    /** Cuerpo con el número de pedido resaltado (correo, que es HTML). */
    public String bodyHtml(String lang, String order) {
        return body.forLanguage(lang).replace("{order}", "<strong>" + (order != null ? order : "") + "</strong>");
    }

    /**
     * ¿Este aviso recuerda el impuesto en destino? Al salir, para que el comprador lo sepa con tiempo, y en el
     * reparto, que es cuando se lo piden. Después ya lo pagó.
     */
    public boolean rememberTax() {
        return this == SHIPPED || this == OUT_FOR_DELIVERY || this == PARTLY_OUT_FOR_DELIVERY;
    }

    /** La frase del impuesto en destino. */
    public static String ddu(String lang) {
        return DDU.forLanguage(lang);
    }
}
