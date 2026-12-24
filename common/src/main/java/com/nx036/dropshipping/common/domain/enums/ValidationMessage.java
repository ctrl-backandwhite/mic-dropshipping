package com.nx036.dropshipping.common.domain.enums;

/** Validaciones de los datos de una petición que no cubre Jakarta Validation: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum ValidationMessage implements MessageCode {

    LINE_QUANTITY_TOO_HIGH("Cantidad por línea demasiado alta.", "Quantity per line is too high.",
            "Quantidade por linha demasiado alta.", "单行数量过高。", "Quantité par ligne trop élevée.",
            "Menge pro Position ist zu hoch.", "Quantità per riga troppo alta.", "Aantal per regel is te hoog."),
    TOO_MANY_ORDER_LINES("Demasiadas líneas en el pedido.", "Too many lines in the order.",
            "Demasiadas linhas na encomenda.", "订单行数过多。", "Trop de lignes dans la commande.",
            "Zu viele Positionen in der Bestellung.", "Troppe righe nell'ordine.", "Te veel regels in de bestelling."),
    RECHARGE_OUT_OF_RANGE("Importe de recarga fuera de rango.", "Top-up amount out of range.",
            "Valor do carregamento fora do intervalo.", "充值金额超出范围。", "Montant de la recharge hors limites.",
            "Aufladebetrag außerhalb des erlaubten Bereichs.", "Importo della ricarica fuori intervallo.",
            "Opwaardeerbedrag buiten het toegestane bereik."),
    LANGUAGE_UNSUPPORTED("El idioma debe ser es, en, pt, zh, fr, de, it o nl.",
            "The language must be es, en, pt, zh, fr, de, it or nl.",
            "O idioma deve ser es, en, pt, zh, fr, de, it ou nl.", "语言必须是 es、en、pt、zh、fr、de、it 或 nl。",
            "La langue doit être es, en, pt, zh, fr, de, it ou nl.",
            "Die Sprache muss es, en, pt, zh, fr, de, it oder nl sein.",
            "La lingua deve essere es, en, pt, zh, fr, de, it o nl.",
            "De taal moet es, en, pt, zh, fr, de, it of nl zijn."),
    TERMS_NOT_ACCEPTED("Acepta las condiciones y la política de privacidad para crear la cuenta.",
            "Accept the terms and the privacy policy to create an account.",
            "Aceite as condições e a política de privacidade para criar a conta.", "请接受条款和隐私政策以创建账户。",
            "Acceptez les conditions et la politique de confidentialité pour créer un compte.",
            "Akzeptiere die Bedingungen und die Datenschutzerklärung, um ein Konto zu erstellen.",
            "Accetta le condizioni e l'informativa sulla privacy per creare l'account.",
            "Accepteer de voorwaarden en het privacybeleid om een account te maken."),
    TERMS_VERSION_REQUIRED("Falta la versión de las condiciones aceptadas.",
            "The version of the accepted terms is missing.", "Falta a versão das condições aceites.", "缺少所接受条款的版本。",
            "La version des conditions acceptées est manquante.", "Die Version der akzeptierten Bedingungen fehlt.",
            "Manca la versione delle condizioni accettate.", "De versie van de geaccepteerde voorwaarden ontbreekt."),
    VERSION_DATE_FORMAT("La versión debe tener el formato AAAA-MM-DD.", "The version must use the format YYYY-MM-DD.",
            "A versão deve ter o formato AAAA-MM-DD.", "版本格式必须为 YYYY-MM-DD。",
            "La version doit être au format AAAA-MM-JJ.", "Die Version muss das Format JJJJ-MM-TT haben.",
            "La versione deve avere il formato AAAA-MM-GG.", "De versie moet het formaat JJJJ-MM-DD hebben."),
    COUNTRY_TWO_LETTERS("El país debe ser un código de dos letras.", "The country must be a two-letter code.",
            "O país deve ser um código de duas letras.", "国家必须是两位字母代码。", "Le pays doit être un code à deux lettres.",
            "Das Land muss ein Code mit zwei Buchstaben sein.", "Il paese deve essere un codice di due lettere.",
            "Het land moet een code van twee letters zijn."),
    CODE_ALPHANUMERIC("El código solo puede llevar letras, números y guiones bajos.",
            "The code may only contain letters, numbers and underscores.",
            "O código só pode ter letras, números e sublinhados.", "代码只能包含字母、数字和下划线。",
            "Le code ne peut contenir que des lettres, des chiffres et des tirets bas.",
            "Der Code darf nur Buchstaben, Zahlen und Unterstriche enthalten.",
            "Il codice può contenere solo lettere, numeri e trattini bassi.",
            "De code mag alleen letters, cijfers en lage streepjes bevatten.");

    private final LocalizedText text;

    ValidationMessage(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
