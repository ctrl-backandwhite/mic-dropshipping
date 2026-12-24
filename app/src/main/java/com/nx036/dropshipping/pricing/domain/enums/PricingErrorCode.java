package com.nx036.dropshipping.pricing.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Márgenes, promociones y cupones: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum PricingErrorCode implements MessageCode {

    PRICE_RULE_NOT_FOUND("No se ha encontrado la regla de precio.", "Price rule not found.",
            "Não foi possível encontrar a regra de preço.", "未找到该定价规则。", "Règle de prix introuvable.",
            "Preisregel nicht gefunden.", "Regola di prezzo non trovata.", "Prijsregel niet gevonden."),
    SELECTION_REQUIRED("Selecciona al menos un elemento.", "Select at least one item.",
            "Selecione pelo menos um elemento.", "请至少选择一项。", "Sélectionnez au moins un élément.",
            "Wähle mindestens ein Element aus.", "Seleziona almeno un elemento.", "Selecteer minstens één item."),
    PROMOTION_NOT_FOUND("No se ha encontrado la promoción.", "Promotion not found.",
            "Não foi possível encontrar a promoção.", "未找到该促销活动。", "Promotion introuvable.", "Aktion nicht gefunden.",
            "Promozione non trovata.", "Actie niet gevonden."),
    PROMOTION_AMOUNT_OR_PERCENT("Indica un porcentaje o un importe fijo, pero no los dos.",
            "Enter either a percentage or a fixed amount, not both.",
            "Indique uma percentagem ou um valor fixo, mas não ambos.", "请填写百分比或固定金额，不能同时填写。",
            "Indiquez un pourcentage ou un montant fixe, mais pas les deux.",
            "Gib entweder einen Prozentsatz oder einen festen Betrag an, nicht beides.",
            "Indica una percentuale o un importo fisso, ma non entrambi.",
            "Geef een percentage of een vast bedrag op, niet allebei."),
    PROMOTION_PERCENT_RANGE("El porcentaje tiene que estar entre 1 y 99.", "The percentage must be between 1 and 99.",
            "A percentagem deve estar entre 1 e 99.", "百分比必须在 1 到 99 之间。",
            "Le pourcentage doit être compris entre 1 et 99.", "Der Prozentsatz muss zwischen 1 und 99 liegen.",
            "La percentuale deve essere tra 1 e 99.", "Het percentage moet tussen 1 en 99 liggen."),
    PROMOTION_AMOUNT_POSITIVE("El importe del descuento tiene que ser mayor que cero.",
            "The discount amount must be greater than zero.", "O valor do desconto deve ser superior a zero.",
            "折扣金额必须大于零。", "Le montant de la remise doit être supérieur à zéro.",
            "Der Rabattbetrag muss größer als null sein.", "L'importo dello sconto deve essere maggiore di zero.",
            "Het kortingsbedrag moet hoger zijn dan nul."),
    PROMOTION_DATES_INVALID("La fecha de fin tiene que ser posterior a la de inicio.",
            "The end date must be after the start date.", "A data de fim deve ser posterior à de início.",
            "结束日期必须晚于开始日期。", "La date de fin doit être postérieure à la date de début.",
            "Das Enddatum muss nach dem Startdatum liegen.",
            "La data di fine deve essere successiva a quella di inizio.", "De einddatum moet na de begindatum liggen."),
    PROMOTION_CATEGORY_REQUIRED("Elige al menos una categoría.", "Choose at least one category.",
            "Escolha pelo menos uma categoria.", "请至少选择一个类目。", "Choisissez au moins une catégorie.",
            "Wähle mindestens eine Kategorie.", "Scegli almeno una categoria.", "Kies minstens één categorie."),
    PROMOTION_PRODUCT_REQUIRED("Elige al menos un producto.", "Choose at least one product.",
            "Escolha pelo menos um produto.", "请至少选择一个商品。", "Choisissez au moins un produit.",
            "Wähle mindestens ein Produkt.", "Scegli almeno un prodotto.", "Kies minstens één product."),
    COUPON_CODE_TAKEN("Ya existe un cupón con el código {0}.", "A coupon with the code {0} already exists.",
            "Já existe um cupão com o código {0}.", "优惠码 {0} 已存在。", "Un coupon avec le code {0} existe déjà.",
            "Es gibt bereits einen Gutschein mit dem Code {0}.", "Esiste già un coupon con il codice {0}.",
            "Er bestaat al een kortingscode {0}."),
    PROMOTION_WITHOUT_CODE(
            "Sin código, la promoción tiene que ser una rebaja automática (SEASONAL, FLASH o CLEARANCE). Para un cupón, indica su código.",
            "Without a code, the promotion must be an automatic sale (SEASONAL, FLASH or CLEARANCE). For a coupon, provide its code.",
            "Sem código, a promoção deve ser um desconto automático (SEASONAL, FLASH ou CLEARANCE). Para um cupão, indique o código.",
            "没有优惠码时，促销必须是自动折扣（SEASONAL、FLASH 或 CLEARANCE）。如为优惠券，请填写优惠码。",
            "Sans code, la promotion doit être une remise automatique (SEASONAL, FLASH ou CLEARANCE). Pour un coupon, indiquez son code.",
            "Ohne Code muss die Aktion ein automatischer Rabatt sein (SEASONAL, FLASH oder CLEARANCE). Gib für einen Gutschein den Code an.",
            "Senza codice, la promozione deve essere uno sconto automatico (SEASONAL, FLASH o CLEARANCE). Per un coupon, indica il codice.",
            "Zonder code moet de actie een automatische korting zijn (SEASONAL, FLASH of CLEARANCE). Geef voor een kortingsbon de code op."),
    PROMOTION_CHANNEL_INVALID("El canal {0} no es válido.", "The channel {0} is not valid.",
            "O canal {0} não é válido.", "渠道 {0} 无效。", "Le canal {0} n'est pas valide.", "Der Kanal {0} ist ungültig.",
            "Il canale {0} non è valido.", "Het kanaal {0} is ongeldig."),
    PROMOTION_TYPE_INVALID("El tipo de promoción {0} no es válido.", "The promotion type {0} is not valid.",
            "O tipo de promoção {0} não é válido.", "促销类型 {0} 无效。", "Le type de promotion {0} n'est pas valide.",
            "Der Aktionstyp {0} ist ungültig.", "Il tipo di promozione {0} non è valido.",
            "Het actietype {0} is ongeldig."),
    PROMOTION_SCOPE_INVALID("El alcance {0} no es válido.", "The scope {0} is not valid.", "O âmbito {0} não é válido.",
            "适用范围 {0} 无效。", "La portée {0} n'est pas valide.", "Der Geltungsbereich {0} ist ungültig.",
            "L'ambito {0} non è valido.", "Het bereik {0} is ongeldig.");

    private final LocalizedText text;

    PricingErrorCode(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
