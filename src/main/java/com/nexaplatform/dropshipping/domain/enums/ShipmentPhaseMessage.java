package com.nexaplatform.dropshipping.domain.enums;

import com.nexaplatform.dropshipping.domain.enums.OrderEmailLabel.Translations;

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
                    "Je bestelling {order} is verzonden en is onderweg naar jou.")), IN_CUSTOMS(
                            new Translations("Tu pedido está en la aduana", "Your order is in customs",
                                    "A sua encomenda está na alfândega", "您的订单正在海关清关", "Votre commande est en douane",
                                    "Deine Bestellung ist beim Zoll", "Il tuo ordine è in dogana",
                                    "Je bestelling is bij de douane"),
                            new Translations(
                                    "Tu pedido {order} está pasando los trámites de aduana. Es un paso normal y no tienes que hacer nada.",
                                    "Your order {order} is going through customs clearance. This is a normal step and you do not need to do anything.",
                                    "A sua encomenda {order} está a passar pelos trâmites alfandegários. É um passo normal e não precisa de fazer nada.",
                                    "您的订单 {order} 正在办理海关手续。这是正常环节，您无需做任何操作。",
                                    "Votre commande {order} est en cours de dédouanement. C'est une étape normale, vous n'avez rien à faire.",
                                    "Deine Bestellung {order} durchläuft die Zollabfertigung. Das ist ein normaler Schritt, du musst nichts tun.",
                                    "Il tuo ordine {order} sta passando i controlli doganali. È un passaggio normale e non devi fare nulla.",
                                    "Je bestelling {order} wordt door de douane afgehandeld. Dit is een normale stap en je hoeft niets te doen.")), IN_DESTINATION(
                                            new Translations("Tu pedido ha llegado a tu país",
                                                    "Your order has arrived in your country",
                                                    "A sua encomenda chegou ao seu país", "您的订单已到达您所在的国家",
                                                    "Votre commande est arrivée dans votre pays",
                                                    "Deine Bestellung ist in deinem Land angekommen",
                                                    "Il tuo ordine è arrivato nel tuo paese",
                                                    "Je bestelling is in jouw land aangekomen"),
                                            new Translations(
                                                    "Tu pedido {order} ya está en el país de destino y pronto pasará al reparto local.",
                                                    "Your order {order} is now in the destination country and will soon move on to local delivery.",
                                                    "A sua encomenda {order} já está no país de destino e seguirá em breve para a entrega local.",
                                                    "您的订单 {order} 已到达目的地国家，很快将进入本地派送。",
                                                    "Votre commande {order} est dans le pays de destination et passera bientôt à la livraison locale.",
                                                    "Deine Bestellung {order} ist im Zielland angekommen und geht bald in die lokale Zustellung.",
                                                    "Il tuo ordine {order} è nel paese di destinazione e passerà presto alla consegna locale.",
                                                    "Je bestelling {order} is in het land van bestemming en gaat binnenkort naar de lokale bezorging.")), OUT_FOR_DELIVERY(
                                                            new Translations("Tu pedido está en reparto",
                                                                    "Your order is out for delivery",
                                                                    "A sua encomenda está em distribuição", "您的订单正在派送",
                                                                    "Votre commande est en cours de livraison",
                                                                    "Deine Bestellung ist in Zustellung",
                                                                    "Il tuo ordine è in consegna",
                                                                    "Je bestelling is onderweg voor bezorging"),
                                                            new Translations(
                                                                    "Tu pedido {order} está en reparto: el repartidor lo lleva hoy o en los próximos días a tu dirección.",
                                                                    "Your order {order} is out for delivery: the courier is bringing it to your address today or in the next few days.",
                                                                    "A sua encomenda {order} está em distribuição: o estafeta leva-a à sua morada hoje ou nos próximos dias.",
                                                                    "您的订单 {order} 正在派送：快递员将在今天或未来几天送到您的地址。",
                                                                    "Votre commande {order} est en cours de livraison : le livreur l'apporte à votre adresse aujourd'hui ou dans les prochains jours.",
                                                                    "Deine Bestellung {order} ist in Zustellung: der Zusteller bringt sie heute oder in den nächsten Tagen zu deiner Adresse.",
                                                                    "Il tuo ordine {order} è in consegna: il corriere lo porta al tuo indirizzo oggi o nei prossimi giorni.",
                                                                    "Je bestelling {order} is onderweg voor bezorging: de bezorger brengt hem vandaag of de komende dagen naar je adres.")), DELIVERED(
                                                                            new Translations(
                                                                                    "Tu pedido ha sido entregado",
                                                                                    "Your order has been delivered",
                                                                                    "A sua encomenda foi entregue",
                                                                                    "您的订单已送达",
                                                                                    "Votre commande a été livrée",
                                                                                    "Deine Bestellung wurde geliefert",
                                                                                    "Il tuo ordine è stato consegnato",
                                                                                    "Je bestelling is bezorgd"),
                                                                            new Translations(
                                                                                    "Tu pedido {order} ha sido entregado. ¡Esperamos que lo disfrutes!",
                                                                                    "Your order {order} has been delivered. We hope you enjoy it!",
                                                                                    "A sua encomenda {order} foi entregue. Esperamos que goste!",
                                                                                    "您的订单 {order} 已送达。希望您满意！",
                                                                                    "Votre commande {order} a été livrée. Nous espérons qu'elle vous plaira !",
                                                                                    "Deine Bestellung {order} wurde geliefert. Wir hoffen, sie gefällt dir!",
                                                                                    "Il tuo ordine {order} è stato consegnato. Ci auguriamo che ti piaccia!",
                                                                                    "Je bestelling {order} is bezorgd. We hopen dat je ervan geniet!")), INCIDENT(
                                                                                            new Translations(
                                                                                                    "Hay una incidencia con tu envío",
                                                                                                    "There is an issue with your shipment",
                                                                                                    "Há um problema com o seu envio",
                                                                                                    "您的包裹出现了问题",
                                                                                                    "Un problème est survenu avec votre colis",
                                                                                                    "Es gibt ein Problem mit deiner Sendung",
                                                                                                    "C'è un problema con la tua spedizione",
                                                                                                    "Er is een probleem met je zending"),
                                                                                            new Translations(
                                                                                                    "Ha surgido una incidencia con el envío de tu pedido {order}. Nuestro equipo ya lo está revisando con el transportista y te avisaremos en cuanto se resuelva.",
                                                                                                    "An issue has come up with the shipment of your order {order}. Our team is already looking into it with the carrier and we will let you know as soon as it is resolved.",
                                                                                                    "Surgiu um problema com o envio da sua encomenda {order}. A nossa equipa já está a analisá-lo com a transportadora e avisamos assim que ficar resolvido.",
                                                                                                    "您的订单 {order} 的包裹出现了问题。我们的团队正在与承运商核实，问题解决后会立即通知您。",
                                                                                                    "Un problème est survenu avec l'expédition de votre commande {order}. Notre équipe l'examine déjà avec le transporteur et vous préviendra dès sa résolution.",
                                                                                                    "Bei der Sendung deiner Bestellung {order} ist ein Problem aufgetreten. Unser Team klärt es bereits mit dem Spediteur und meldet sich, sobald es gelöst ist.",
                                                                                                    "È sorto un problema con la spedizione del tuo ordine {order}. Il nostro team lo sta già verificando con il corriere e ti avviseremo appena risolto.",
                                                                                                    "Er is een probleem met de verzending van je bestelling {order}. Ons team bekijkt het al met de vervoerder en laat het je weten zodra het is opgelost.")), RETURNED(
                                                                                                            new Translations(
                                                                                                                    "Tu paquete vuelve al origen",
                                                                                                                    "Your parcel is being returned",
                                                                                                                    "A sua encomenda está a ser devolvida",
                                                                                                                    "您的包裹正在退回",
                                                                                                                    "Votre colis est en retour",
                                                                                                                    "Dein Paket geht zurück",
                                                                                                                    "Il tuo pacco sta tornando indietro",
                                                                                                                    "Je pakket gaat terug naar de afzender"),
                                                                                                            new Translations(
                                                                                                                    "El paquete de tu pedido {order} no ha podido entregarse y vuelve al origen. Nos pondremos en contacto contigo para decidir juntos cómo seguir.",
                                                                                                                    "The parcel of your order {order} could not be delivered and is being returned. We will contact you to decide together how to proceed.",
                                                                                                                    "A sua encomenda {order} não pôde ser entregue e está a ser devolvida. Entraremos em contacto consigo para decidirmos como proceder.",
                                                                                                                    "您的订单 {order} 的包裹无法投递，正在退回。我们会与您联系，共同商定后续处理方式。",
                                                                                                                    "Le colis de votre commande {order} n'a pas pu être livré et retourne à l'expéditeur. Nous vous contacterons pour décider ensemble de la suite.",
                                                                                                                    "Das Paket deiner Bestellung {order} konnte nicht zugestellt werden und geht zurück. Wir melden uns bei dir, um gemeinsam das weitere Vorgehen zu klären.",
                                                                                                                    "Il pacco del tuo ordine {order} non ha potuto essere consegnato e sta tornando indietro. Ti contatteremo per decidere insieme come procedere.",
                                                                                                                    "Het pakket van je bestelling {order} kon niet worden bezorgd en gaat terug. We nemen contact met je op om samen te bepalen hoe we verdergaan.")),
    /**
     * Uno de los bultos de un pedido que viaja en varios ya está en casa. No sale de una fase (el pedido entero
     * sigue «en camino» hasta el último): sin él, quien recibe un paquete de tres cree que le falta el resto.
     */
    PARCEL_DELIVERED(
            new Translations("Ha llegado uno de tus paquetes", "One of your parcels has arrived",
                    "Chegou um dos seus volumes", "您的一个包裹已送达", "Un de vos colis est arrivé",
                    "Eines deiner Pakete ist angekommen", "È arrivato uno dei tuoi pacchi",
                    "Een van je pakketten is aangekomen"),
            new Translations(
                    "Ya tienes una parte de tu pedido {order}. El resto sigue en camino y te avisaremos cuando llegue.",
                    "Part of your order {order} has been delivered. The rest is still on its way and we will let you know when it arrives.",
                    "Já recebeu uma parte da sua encomenda {order}. O resto continua a caminho e avisaremos quando chegar.",
                    "您的订单 {order} 已有部分送达，其余包裹仍在途中，送达时我们会通知您。",
                    "Une partie de votre commande {order} a été livrée. Le reste est encore en route et nous vous préviendrons à son arrivée.",
                    "Ein Teil deiner Bestellung {order} wurde zugestellt. Der Rest ist noch unterwegs, wir sagen dir Bescheid, wenn er ankommt.",
                    "Una parte del tuo ordine {order} è stata consegnata. Il resto è ancora in viaggio e ti avviseremo quando arriva.",
                    "Een deel van je bestelling {order} is bezorgd. De rest is nog onderweg en we laten het je weten zodra het aankomt."));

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
            case EN_ADUANA -> IN_CUSTOMS;
            case EN_DESTINO -> IN_DESTINATION;
            case EN_REPARTO -> OUT_FOR_DELIVERY;
            case ENTREGADO -> DELIVERED;
            case INCIDENCIA -> INCIDENT;
            case DEVUELTO -> RETURNED;
            case EN_ALMACEN -> null;
        };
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
     * ¿Esta fase es de las que recuerdan el impuesto en destino? Las que están en la aduana o en la puerta
     * del comprador: antes no sirve de nada y después ya lo pagó.
     */
    public boolean recuerdaElImpuesto() {
        return this == IN_CUSTOMS || this == IN_DESTINATION || this == OUT_FOR_DELIVERY;
    }

    /** La frase del impuesto en destino. */
    public static String ddu(String lang) {
        return DDU.forLanguage(lang);
    }

    /** «Paquete 1 de 2», cuando el pedido viaja en varios bultos. */
    public static String parcel(String lang, int sequenceNo, int total) {
        String word = switch (Idiomas.corto(lang)) {
            case "en" -> "Parcel %d of %d";
            case "pt" -> "Volume %d de %d";
            case "zh" -> "包裹 %d/%d";
            case "fr" -> "Colis %d sur %d";
            case "de" -> "Paket %d von %d";
            case "it" -> "Pacco %d di %d";
            case "nl" -> "Pakket %d van %d";
            default -> "Paquete %d de %d";
        };
        return String.format(word, sequenceNo, total);
    }
}
