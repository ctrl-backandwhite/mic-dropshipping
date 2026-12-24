package com.nx036.dropshipping.messaging.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.messaging.domain.enums.OpsMessage;

/**
 * Traducción al español de los rechazos del transportista.
 *
 * <p>YunExpress contesta en inglés (y a veces en chino), así que meter su mensaje tal cual en un aviso
 * escrito en español deja un correo a medias entre dos idiomas y difícil de accionar. Aquí se convierte
 * el código en una explicación en español que dice <b>qué hacer</b>; el texto original se conserva aparte
 * como detalle técnico, que es lo que hace falta si hay que abrir incidencia con el transportista.
 *
 * <p>Mismo criterio que {@code ConstraintMessage} para los errores de base de datos: el código es la
 * clave estable y el texto legible vive en el enum.
 */
public enum CarrierErrorMessage {

    RULE_VERIFICATION("02039171",
            "El paquete no cumple las reglas del canal contratado (peso, valor declarado o datos de la declaración). Revisa los límites del producto logístico o reparte el pedido.",
            "The parcel breaks the rules of the contracted channel (weight, declared value or declaration data). Check the limits of the logistics product or split the order.",
            "O pacote não cumpre as regras do canal contratado (peso, valor declarado ou dados da declaração). Reveja os limites do produto logístico ou divida a encomenda.",
            "包裹不符合签约渠道的规则（重量、申报价值或申报信息）。请检查物流产品的限制或拆分订单。",
            "Le colis ne respecte pas les règles du canal souscrit (poids, valeur déclarée ou données de la déclaration). Vérifiez les limites du produit logistique ou répartissez la commande.",
            "Das Paket erfüllt die Regeln des gebuchten Kanals nicht (Gewicht, deklarierter Wert oder Zollangaben). Prüfe die Grenzen des Logistikprodukts oder teile die Bestellung auf.",
            "Il pacco non rispetta le regole del canale contrattato (peso, valore dichiarato o dati della dichiarazione). Controlla i limiti del prodotto logistico o dividi l'ordine.",
            "Het pakket voldoet niet aan de regels van het gecontracteerde kanaal (gewicht, aangegeven waarde of aangiftegegevens). Controleer de limieten van het logistieke product of splits de bestelling."),
    INVALID_REQUEST("02030002",
            "El transportista ha rechazado los datos del envío por inválidos. Revisa dirección, declaración aduanera y medidas del paquete.",
            "The carrier rejected the shipment data as invalid. Check the address, customs declaration and parcel dimensions.",
            "A transportadora rejeitou os dados do envio por serem inválidos. Reveja a morada, a declaração aduaneira e as medidas do pacote.",
            "承运商认为货件信息无效而拒收。请检查地址、报关信息和包裹尺寸。",
            "Le transporteur a refusé les données de l'envoi, jugées invalides. Vérifiez l'adresse, la déclaration en douane et les dimensions du colis.",
            "Der Spediteur hat die Sendungsdaten als ungültig abgelehnt. Prüfe Adresse, Zollerklärung und Paketmaße.",
            "Il corriere ha rifiutato i dati della spedizione perché non validi. Controlla indirizzo, dichiarazione doganale e misure del pacco.",
            "De vervoerder heeft de zendgegevens als ongeldig geweigerd. Controleer adres, douaneaangifte en afmetingen van het pakket."),
    UNKNOWN_PRODUCT("02030008",
            "El canal indicado no existe o no está contratado en la cuenta. Revisa el código de producto logístico configurado.",
            "The given channel does not exist or is not contracted in the account. Check the configured logistics product code.",
            "O canal indicado não existe ou não está contratado na conta. Reveja o código do produto logístico configurado.",
            "所选渠道不存在或账户未签约。请检查已配置的物流产品代码。",
            "Le canal indiqué n'existe pas ou n'est pas souscrit sur le compte. Vérifiez le code du produit logistique configuré.",
            "Der angegebene Kanal existiert nicht oder ist im Konto nicht gebucht. Prüfe den eingestellten Code des Logistikprodukts.",
            "Il canale indicato non esiste o non è attivo nel contratto dell'account. Controlla il codice del prodotto logistico configurato.",
            "Het opgegeven kanaal bestaat niet of is niet gecontracteerd in het account. Controleer de ingestelde code van het logistieke product."),
    DUPLICATED("02030014",
            "Ya existe un envío con ese número de pedido en el transportista. No se ha creado uno nuevo para no duplicar la guía.",
            "The carrier already has a shipment with that order number. No new one was created, so the waybill is not duplicated.",
            "Já existe um envio com esse número de encomenda na transportadora. Não foi criado um novo para não duplicar a guia.",
            "承运商处已有该订单号的货件。为避免运单重复，未创建新的货件。",
            "Une expédition avec ce numéro de commande existe déjà chez le transporteur. Aucune nouvelle n'a été créée pour ne pas dupliquer le bordereau.",
            "Beim Spediteur gibt es schon eine Sendung mit dieser Bestellnummer. Es wurde keine neue angelegt, damit der Frachtbrief nicht doppelt ist.",
            "Presso il corriere esiste già una spedizione con quel numero d'ordine. Non ne è stata creata una nuova per non duplicare la lettera di vettura.",
            "Er bestaat al een zending met dat bestelnummer bij de vervoerder. Er is geen nieuwe gemaakt, zodat de vrachtbrief niet dubbel is."),
    TIMEOUT("02030012", "El transportista no ha respondido a tiempo. Suele resolverse solo; se reintentará.",
            "The carrier did not answer in time. This usually resolves itself; it will be retried.",
            "A transportadora não respondeu a tempo. Costuma resolver-se sozinho; será tentado de novo.",
            "承运商未及时响应。通常会自行恢复，系统将重试。",
            "Le transporteur n'a pas répondu à temps. Cela se règle souvent tout seul ; une nouvelle tentative suivra.",
            "Der Spediteur hat nicht rechtzeitig geantwortet. Das löst sich meist von selbst; es wird erneut versucht.",
            "Il corriere non ha risposto in tempo. Di solito si risolve da solo; si riproverà.",
            "De vervoerder antwoordde niet op tijd. Meestal lost dit vanzelf op; het wordt opnieuw geprobeerd."),
    ORDER_NOT_FOUND("02041002",
            "El transportista todavía no reconoce esa guía. Es normal justo después de crearla: tarda unos minutos en propagarse.",
            "The carrier does not recognise that waybill yet. This is normal right after creating it: it takes a few minutes to appear.",
            "A transportadora ainda não reconhece essa guia. É normal logo após a criar: demora alguns minutos a propagar-se.",
            "承运商暂未识别该运单。刚创建后属正常现象，需几分钟同步。",
            "Le transporteur ne reconnaît pas encore ce bordereau. C'est normal juste après sa création : il faut quelques minutes.",
            "Der Spediteur kennt diesen Frachtbrief noch nicht. Direkt nach dem Anlegen ist das normal: Es dauert ein paar Minuten.",
            "Il corriere non riconosce ancora quella lettera di vettura. È normale appena creata: servono alcuni minuti.",
            "De vervoerder kent deze vrachtbrief nog niet. Dat is normaal vlak na het aanmaken: het duurt een paar minuten."),
    NO_PRICE("02060012",
            "El transportista no ofrece tarifa para ese destino y peso. Puede que el canal no cubra ese país o que falte el acuerdo comercial.",
            "The carrier offers no rate for that destination and weight. The channel may not cover that country, or the commercial agreement may be missing.",
            "A transportadora não oferece tarifa para esse destino e peso. Pode ser que o canal não cubra esse país ou que falte o acordo comercial.",
            "承运商没有该目的地和重量的报价。可能是渠道不覆盖该国家，或缺少商业协议。",
            "Le transporteur ne propose pas de tarif pour cette destination et ce poids. Le canal ne couvre peut-être pas ce pays, ou l'accord commercial manque.",
            "Der Spediteur bietet für dieses Ziel und Gewicht keinen Tarif. Vielleicht deckt der Kanal das Land nicht ab oder die Vereinbarung fehlt.",
            "Il corriere non offre tariffe per quella destinazione e peso. Forse il canale non copre quel paese o manca l'accordo commerciale.",
            "De vervoerder heeft geen tarief voor die bestemming en dat gewicht. Mogelijk dekt het kanaal dat land niet of ontbreekt de overeenkomst."),
    NO_PRICE_ALT("02060015",
            "El transportista no ofrece tarifa para ese destino y peso. Puede que el canal no cubra ese país o que falte el acuerdo comercial.",
            "The carrier offers no rate for that destination and weight. The channel may not cover that country, or the commercial agreement may be missing.",
            "A transportadora não oferece tarifa para esse destino e peso. Pode ser que o canal não cubra esse país ou que falte o acordo comercial.",
            "承运商没有该目的地和重量的报价。可能是渠道不覆盖该国家，或缺少商业协议。",
            "Le transporteur ne propose pas de tarif pour cette destination et ce poids. Le canal ne couvre peut-être pas ce pays, ou l'accord commercial manque.",
            "Der Spediteur bietet für dieses Ziel und Gewicht keinen Tarif. Vielleicht deckt der Kanal das Land nicht ab oder die Vereinbarung fehlt.",
            "Il corriere non offre tariffe per quella destinazione e peso. Forse il canale non copre quel paese o manca l'accordo commerciale.",
            "De vervoerder heeft geen tarief voor die bestemming en dat gewicht. Mogelijk dekt het kanaal dat land niet of ontbreekt de overeenkomst.");

    private final String code;
    private final LocalizedText message;

    CarrierErrorMessage(String code, String... translations) {
        this.code = code;
        this.message = new LocalizedText(translations);
    }

    public String code() {
        return code;
    }

    public String message(String lang) {
        return message.of(lang);
    }

    /**
     * Explicación del rechazo en el idioma pedido. Si el código no está catalogado se devuelve un texto genérico:
     * el motivo exacto sigue disponible en el detalle técnico, así que nunca se pierde información.
     */
    public static String humanize(String rawError, String lang) {
        if (rawError == null || rawError.isBlank()) {
            return OpsMessage.CARRIER_REJECTED_NO_REASON.of(lang);
        }
        for (CarrierErrorMessage value : values()) {
            if (rawError.contains(value.code())) {
                return value.message(lang);
            }
        }
        return OpsMessage.CARRIER_REJECTED.of(lang);
    }
}
