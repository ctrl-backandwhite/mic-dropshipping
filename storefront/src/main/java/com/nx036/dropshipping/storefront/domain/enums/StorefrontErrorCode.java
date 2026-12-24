package com.nx036.dropshipping.storefront.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Ficha pública, buscador y reseñas: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum StorefrontErrorCode implements MessageCode {

    REVIEW_NOT_FOUND("No se ha encontrado la reseña.", "Review not found.", "Não foi possível encontrar a avaliação.",
            "未找到该评价。", "Avis introuvable.", "Bewertung nicht gefunden.", "Recensione non trovata.",
            "Beoordeling niet gevonden."),
    REVIEW_IMAGE_NOT_FOUND("No se ha encontrado la foto de la reseña.", "Review photo not found.",
            "Não foi possível encontrar a fotografia da avaliação.", "未找到该评价图片。", "Photo de l'avis introuvable.",
            "Foto der Bewertung nicht gefunden.", "Foto della recensione non trovata.",
            "Foto bij de beoordeling niet gevonden."),
    REVIEW_REPORT_NOT_FOUND("No se ha encontrado la denuncia.", "Report not found.",
            "Não foi possível encontrar a denúncia.", "未找到该举报。", "Signalement introuvable.", "Meldung nicht gefunden.",
            "Segnalazione non trovata.", "Melding niet gevonden."),
    REVIEW_REPORT_STATUS_INVALID("El estado de la denuncia debe ser OPEN, DISMISSED o ACTIONED.",
            "The report status must be OPEN, DISMISSED or ACTIONED.",
            "O estado da denúncia deve ser OPEN, DISMISSED ou ACTIONED.", "举报状态必须是 OPEN、DISMISSED 或 ACTIONED。",
            "Le statut du signalement doit être OPEN, DISMISSED ou ACTIONED.",
            "Der Status der Meldung muss OPEN, DISMISSED oder ACTIONED sein.",
            "Lo stato della segnalazione deve essere OPEN, DISMISSED o ACTIONED.",
            "De status van de melding moet OPEN, DISMISSED of ACTIONED zijn."),
    URL_REQUIRED("Indica una dirección web.", "Please provide a web address.", "Indique um endereço web.", "请填写网址。",
            "Indiquez une adresse web.", "Gib eine Webadresse an.", "Indica un indirizzo web.",
            "Geef een webadres op."),
    QUOTE_TOO_MANY_ITEMS("El carrito tiene demasiados artículos para calcular el envío.",
            "The cart has too many items to calculate shipping.",
            "O carrinho tem demasiados artigos para calcular o envio.", "购物车商品过多，无法计算运费。",
            "Le panier contient trop d'articles pour calculer la livraison.",
            "Der Warenkorb enthält zu viele Artikel, um den Versand zu berechnen.",
            "Il carrello ha troppi articoli per calcolare la spedizione.",
            "De winkelwagen bevat te veel artikelen om de verzending te berekenen.");

    private final LocalizedText text;

    StorefrontErrorCode(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
