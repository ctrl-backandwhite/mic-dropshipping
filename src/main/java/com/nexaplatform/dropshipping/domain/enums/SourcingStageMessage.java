package com.nexaplatform.dropshipping.domain.enums;

import com.nexaplatform.dropshipping.domain.enums.OrderEmailLabel.Translations;

/**
 * Textos del aviso al comprador por cada etapa del camino al almacén, en los 8 idiomas (es, en, pt, zh, fr,
 * de, it, nl). Sirven a los tres canales —correo, buzón y push— para que digan lo mismo. Los cuerpos llevan
 * el marcador {@code {order}}. No nombran al proveedor ni su país: no se anuncia al cliente.
 */
public enum SourcingStageMessage {

    TO_WAREHOUSE(new Translations("Tu pedido va camino de nuestro almacén", "Your order is on its way to our warehouse",
            "A sua encomenda está a caminho do nosso armazém", "您的订单正在送往我们的仓库",
            "Votre commande est en route vers notre entrepôt", "Deine Bestellung ist auf dem Weg zu unserem Lager",
            "Il tuo ordine è in viaggio verso il nostro magazzino", "Je bestelling is onderweg naar ons magazijn"),
            new Translations(
                    "El proveedor ya ha enviado los artículos del pedido {order} a nuestro almacén. Cuando lleguen, lo preparamos para el envío internacional.",
                    "The supplier has already sent the items of your order {order} to our warehouse. Once they arrive, we will prepare it for international shipping.",
                    "O fornecedor já enviou os artigos da encomenda {order} para o nosso armazém. Quando chegarem, preparamo-la para o envio internacional.",
                    "供应商已将订单 {order} 的商品发往我们的仓库。商品到达后，我们会为国际运输做好准备。",
                    "Le fournisseur a déjà expédié les articles de la commande {order} à notre entrepôt. Dès leur arrivée, nous la préparerons pour l'expédition internationale.",
                    "Der Lieferant hat die Artikel der Bestellung {order} bereits an unser Lager geschickt. Sobald sie eintreffen, bereiten wir sie für den internationalen Versand vor.",
                    "Il fornitore ha già spedito gli articoli dell'ordine {order} al nostro magazzino. Appena arriveranno, lo prepareremo per la spedizione internazionale.",
                    "De leverancier heeft de artikelen van bestelling {order} al naar ons magazijn gestuurd. Zodra ze aankomen, maken we de bestelling klaar voor internationale verzending.")), AT_WAREHOUSE(
                            new Translations("Tu pedido ha llegado a nuestro almacén",
                                    "Your order has arrived at our warehouse",
                                    "A sua encomenda chegou ao nosso armazém", "您的订单已到达我们的仓库",
                                    "Votre commande est arrivée dans notre entrepôt",
                                    "Deine Bestellung ist in unserem Lager angekommen",
                                    "Il tuo ordine è arrivato nel nostro magazzino",
                                    "Je bestelling is in ons magazijn aangekomen"),
                            new Translations(
                                    "Los artículos del pedido {order} ya están en nuestro almacén y se preparan para el envío internacional. Te avisaremos cuando salgan hacia ti.",
                                    "The items of your order {order} are now at our warehouse and are being prepared for international shipping. We will let you know when they are on their way to you.",
                                    "Os artigos da encomenda {order} já estão no nosso armazém e estão a ser preparados para o envio internacional. Avisamos quando seguirem para si.",
                                    "订单 {order} 的商品已到达我们的仓库，正在为国际运输做准备。商品发出后我们会通知您。",
                                    "Les articles de la commande {order} sont arrivés dans notre entrepôt et sont en cours de préparation pour l'expédition internationale. Nous vous préviendrons dès leur départ vers vous.",
                                    "Die Artikel der Bestellung {order} sind in unserem Lager angekommen und werden für den internationalen Versand vorbereitet. Wir melden uns, sobald sie zu dir unterwegs sind.",
                                    "Gli articoli dell'ordine {order} sono arrivati nel nostro magazzino e vengono preparati per la spedizione internazionale. Ti avviseremo quando partiranno verso di te.",
                                    "De artikelen van bestelling {order} zijn in ons magazijn aangekomen en worden klaargemaakt voor internationale verzending. We laten het je weten zodra ze naar jou onderweg zijn."));

    private final Translations title;
    private final Translations body;

    SourcingStageMessage(Translations title, Translations body) {
        this.title = title;
        this.body = body;
    }

    /** El mensaje de una etapa, o {@code null} si esa etapa no se avisa. */
    public static SourcingStageMessage of(SourcingStage stage) {
        if (stage == null) {
            return null;
        }
        return switch (stage) {
            case TO_WAREHOUSE -> TO_WAREHOUSE;
            case AT_WAREHOUSE -> AT_WAREHOUSE;
            case PENDING, PURCHASED -> null;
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
}
