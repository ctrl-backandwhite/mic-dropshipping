package com.nx036.dropshipping.pricing.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Por qué no se puede usar un cupón: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum CouponMessage implements MessageCode {

    COUPON_NOT_FOUND("Ese código no existe.", "That code does not exist.", "Esse código não existe.", "该优惠码不存在。",
            "Ce code n'existe pas.", "Diesen Code gibt es nicht.", "Questo codice non esiste.",
            "Deze code bestaat niet."),
    COUPON_UNAVAILABLE("Ese cupón ya no está disponible.", "That coupon is no longer available.",
            "Esse cupão já não está disponível.", "该优惠券已不可用。", "Ce code promo n'est plus disponible.",
            "Dieser Gutschein ist nicht mehr verfügbar.", "Questo coupon non è più disponibile.",
            "Deze coupon is niet meer beschikbaar."),
    COUPON_NOT_STARTED("Ese cupón todavía no ha empezado.", "That coupon is not active yet.",
            "Esse cupão ainda não está ativo.", "该优惠券尚未生效。", "Ce code promo n'est pas encore actif.",
            "Dieser Gutschein gilt noch nicht.", "Questo coupon non è ancora attivo.",
            "Deze coupon is nog niet actief."),
    COUPON_EXPIRED("Ese cupón ha caducado.", "That coupon has expired.", "Esse cupão expirou.", "该优惠券已过期。",
            "Ce code promo a expiré.", "Dieser Gutschein ist abgelaufen.", "Questo coupon è scaduto.",
            "Deze coupon is verlopen."),
    COUPON_EXHAUSTED("Ese cupón se ha agotado.", "That coupon has run out.", "Esse cupão esgotou-se.", "该优惠券已用完。",
            "Ce code promo est épuisé.", "Dieser Gutschein ist aufgebraucht.", "Questo coupon è esaurito.",
            "Deze coupon is op."),
    COUPON_NOT_FOR_APP("Este cupón no es válido en la app.", "This coupon is not valid in the app.",
            "Este cupão não é válido na aplicação.", "该优惠券不能在 App 中使用。",
            "Ce code promo n'est pas valable dans l'application.", "Dieser Gutschein gilt nicht in der App.",
            "Questo coupon non è valido nell'app.", "Deze coupon is niet geldig in de app."),
    COUPON_NOT_FOR_WEB("Este cupón no es válido en la web.", "This coupon is not valid on the website.",
            "Este cupão não é válido no site.", "该优惠券不能在网站上使用。", "Ce code promo n'est pas valable sur le site.",
            "Dieser Gutschein gilt nicht auf der Website.", "Questo coupon non è valido sul sito.",
            "Deze coupon is niet geldig op de website."),
    COUPON_NOT_FOR_ACCOUNT("Ese cupón no está disponible para tu cuenta.",
            "That coupon is not available for your account.", "Esse cupão não está disponível para a sua conta.",
            "您的账户无法使用该优惠券。", "Ce code promo n'est pas disponible pour votre compte.",
            "Dieser Gutschein ist für dein Konto nicht verfügbar.",
            "Questo coupon non è disponibile per il tuo account.", "Deze coupon is niet beschikbaar voor je account."),
    COUPON_ALREADY_USED("Ya has usado ese cupón.", "You have already used that coupon.", "Já utilizou esse cupão.",
            "您已使用过该优惠券。", "Vous avez déjà utilisé ce code promo.", "Du hast diesen Gutschein bereits verwendet.",
            "Hai già usato questo coupon.", "Je hebt deze coupon al gebruikt."),
    COUPON_MINIMUM_ORDER("Ese cupón necesita un pedido mínimo de {0}.", "That coupon requires a minimum order of {0}.",
            "Esse cupão exige uma encomenda mínima de {0}.", "该优惠券要求订单金额至少为 {0}。",
            "Ce code promo nécessite une commande minimale de {0}.",
            "Dieser Gutschein erfordert einen Mindestbestellwert von {0}.",
            "Questo coupon richiede un ordine minimo di {0}.",
            "Voor deze coupon geldt een minimale bestelling van {0}."),
    COUPON_NOT_ON_WHOLESALE("Los precios por cantidad no admiten cupones.",
            "Volume prices cannot be combined with coupons.", "Os preços por quantidade não admitem cupões.",
            "批量价格不可使用优惠券。", "Les prix par quantité n'acceptent pas de code promo.",
            "Mengenpreise lassen keine Gutscheine zu.", "I prezzi per quantità non ammettono coupon.",
            "Staffelprijzen kunnen niet met een coupon worden gecombineerd."),
    COUPON_BETTER_DISCOUNT_APPLIED("Ya tienes un descuento mejor aplicado.",
            "You already have a better discount applied.", "Já tem um desconto melhor aplicado.", "您已享有更优惠的折扣。",
            "Vous bénéficiez déjà d'une remise plus avantageuse.", "Es ist bereits ein besserer Rabatt aktiv.",
            "Hai già uno sconto migliore applicato.", "Je hebt al een betere korting.");

    private final LocalizedText text;

    CouponMessage(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
