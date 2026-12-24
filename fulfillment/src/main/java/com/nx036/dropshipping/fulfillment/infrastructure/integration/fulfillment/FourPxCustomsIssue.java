package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.fulfillment.domain.enums.FulfillmentMessage;

/**
 * Los códigos de trayectoria de 4PX que <b>no son un paso del viaje, sino un problema</b>: dieciséis,
 * catorce en la aduana de exportación china ({@code FPX_Q_*}) y dos en el cierre del envío
 * ({@code FPX_Y_*}).
 *
 * <p><b>Por qué están separados del seguimiento.</b> Cada hito que se guarda de un pedido le manda un
 * correo a quien compró. Un «海关查验侵权» convertido en hito le cuenta al comprador, en el idioma del
 * transportista, que la aduana china ha retenido su pedido por infracción de marca — cuando lo que hay
 * ahí es un producto del catálogo con una marca que no le corresponde, y lo que hace falta es que un
 * administrador lo retire. Son dos destinatarios distintos y dos acciones distintas.
 *
 * <p><b>Y por qué se decide por código y no por tramo.</b> El tramo {@code FPX_Q} es mixto: junto a
 * estos catorce viven cuatro hitos de tránsito normal, recogidos en {@link TramiteNormal}, entre ellos
 * el <b>despacho de aduana</b>. Dar el tramo entero por incidencia levantaría una alarma cada vez que
 * un paquete sale de China sin problemas.
 *
 * <p>{@link #ourFault()} separa lo que se arregla en el catálogo de lo que no: una partida
 * arancelaria incompleta la corrige el administrador y el envío se puede volver a intentar; un decomiso
 * no se arregla, se reembolsa.
 */
public enum FourPxCustomsIssue {

    /**
     * {@code 海关查验侵权} — inspección de aduana por infracción de marca.
     *
     * <p>El que conecta con el problema de marca ajena del catálogo: una sandalia con el damero de Louis
     * Vuitton no se queda en una foto descartada, se queda en la aduana de Shenzhen. Y es también lo que
     * se evita no declarando como marca el nombre chino de la fábrica.
     */
    MARCA_AJENA("FPX_Q_IP", true,
            "La aduana china ha retenido el paquete por infracción de marca. Revisa el producto: o lleva una marca ajena, o se ha declarado una marca que no es la suya.",
            "Chinese customs has held the parcel for trademark infringement. Check the product: either it carries someone else's brand, or a brand that is not its own was declared.",
            "A alfândega chinesa reteve o pacote por infração de marca. Reveja o produto: ou leva uma marca alheia, ou foi declarada uma marca que não é a sua.",
            "中国海关因商标侵权扣留了包裹。请检查商品：要么带有他人品牌，要么申报了不属于它的品牌。",
            "La douane chinoise a retenu le colis pour contrefaçon de marque. Vérifiez le produit : soit il porte la marque d'un tiers, soit une marque qui n'est pas la sienne a été déclarée.",
            "Der chinesische Zoll hat das Paket wegen Markenverletzung zurückgehalten. Prüfe das Produkt: Entweder trägt es eine fremde Marke oder es wurde eine falsche Marke deklariert.",
            "La dogana cinese ha trattenuto il pacco per violazione di marchio. Controlla il prodotto: o porta un marchio altrui, o è stato dichiarato un marchio che non è il suo.",
            "De Chinese douane heeft het pakket vastgehouden wegens merkinbreuk. Controleer het product: het draagt andermans merk, of er is een verkeerd merk aangegeven."),

    /** {@code 海关编码不完整} — la partida arancelaria declarada está incompleta. */
    PARTIDA_INCOMPLETA("FPX_Q_IH", true,
            "La aduana china dice que la partida arancelaria está incompleta. Corrige el código HS del producto y relanza el envío.",
            "Chinese customs says the tariff code is incomplete. Correct the product's HS code and relaunch the shipment.",
            "A alfândega chinesa diz que a posição pautal está incompleta. Corrija o código HS do produto e relance o envio.",
            "中国海关表示税号不完整。请更正商品的 HS 编码并重新发起发货。",
            "La douane chinoise signale une position tarifaire incomplète. Corrigez le code HS du produit et relancez l'envoi.",
            "Der chinesische Zoll meldet eine unvollständige Zolltarifnummer. Korrigiere den HS-Code des Produkts und starte den Versand neu.",
            "La dogana cinese dice che la voce doganale è incompleta. Correggi il codice HS del prodotto e rilancia la spedizione.",
            "Volgens de Chinese douane is de tariefcode onvolledig. Corrigeer de HS-code van het product en start de zending opnieuw."),

    /** {@code 海关编码超长} — la partida arancelaria tiene más dígitos de los que admiten. */
    PARTIDA_DEMASIADO_LARGA("FPX_Q_HL", true,
            "La partida arancelaria declarada tiene más dígitos de los que admite la aduana china. Recórtala en el producto y relanza el envío.",
            "The declared tariff code has more digits than Chinese customs accepts. Shorten it in the product and relaunch the shipment.",
            "A posição pautal declarada tem mais dígitos do que a alfândega chinesa admite. Encurte-a no produto e relance o envio.",
            "申报的税号位数超过中国海关允许的长度。请在商品中缩短后重新发起发货。",
            "La position tarifaire déclarée a plus de chiffres que la douane chinoise n'en accepte. Raccourcissez-la dans le produit et relancez l'envoi.",
            "Die deklarierte Zolltarifnummer hat mehr Stellen, als der chinesische Zoll zulässt. Kürze sie im Produkt und starte den Versand neu.",
            "La voce doganale dichiarata ha più cifre di quelle ammesse dalla dogana cinese. Accorciala nel prodotto e rilancia la spedizione.",
            "De aangegeven tariefcode heeft meer cijfers dan de Chinese douane toestaat. Kort de code in bij het product en start de zending opnieuw."),

    /** {@code 申报品名错误} — el nombre declarado es erróneo. */
    NOMBRE_DECLARADO_ERRONEO("FPX_Q_NW", true,
            "La aduana china considera erróneo el nombre declarado de la mercancía. Corrige la descripción aduanera del producto.",
            "Chinese customs considers the declared name of the goods wrong. Correct the product's customs description.",
            "A alfândega chinesa considera errado o nome declarado da mercadoria. Corrija a descrição aduaneira do produto.",
            "中国海关认为申报品名有误。请更正商品的报关描述。",
            "La douane chinoise juge erroné le nom déclaré de la marchandise. Corrigez la description douanière du produit.",
            "Der chinesische Zoll hält die deklarierte Warenbezeichnung für falsch. Korrigiere die Zollbeschreibung des Produkts.",
            "La dogana cinese considera errato il nome dichiarato della merce. Correggi la descrizione doganale del prodotto.",
            "De Chinese douane vindt de aangegeven naam van de goederen onjuist. Corrigeer de douaneomschrijving van het product."),

    /** {@code 实物与品名不符} — lo que lleva el paquete no coincide con el nombre declarado. */
    MERCANCIA_NO_COINCIDE_CON_NOMBRE("FPX_Q_MN", true,
            "Lo que lleva el paquete no coincide con el nombre declarado. Suele significar que la ficha del producto describe otra cosa que lo que manda el proveedor.",
            "The contents of the parcel do not match the declared name. It usually means the product page describes something other than what the supplier sends.",
            "O que o pacote leva não coincide com o nome declarado. Costuma significar que a ficha do produto descreve algo diferente do que o fornecedor envia.",
            "包裹内容与申报品名不符。通常说明商品页描述的与供应商实际发货不一致。",
            "Le contenu du colis ne correspond pas au nom déclaré. En général, la fiche du produit décrit autre chose que ce qu'envoie le fournisseur.",
            "Der Paketinhalt passt nicht zur deklarierten Bezeichnung. Meist beschreibt die Produktseite etwas anderes, als der Lieferant schickt.",
            "Il contenuto del pacco non corrisponde al nome dichiarato. Di solito significa che la scheda del prodotto descrive altro rispetto a ciò che manda il fornitore.",
            "De inhoud van het pakket komt niet overeen met de aangegeven naam. Meestal beschrijft de productpagina iets anders dan wat de leverancier stuurt."),

    /** {@code 货实不符} — la mercancía no coincide con la descripción. */
    MERCANCIA_NO_COINCIDE_CON_DESCRIPCION("FPX_Q_PD", true,
            "La mercancía no coincide con la descripción declarada. Hay que revisar la ficha del producto contra lo que envía el proveedor.",
            "The goods do not match the declared description. The product page must be checked against what the supplier sends.",
            "A mercadoria não coincide com a descrição declarada. É preciso rever a ficha do produto em relação ao que o fornecedor envia.",
            "货物与申报描述不符。需对照供应商实际发货核查商品页。",
            "La marchandise ne correspond pas à la description déclarée. Il faut comparer la fiche du produit avec ce qu'envoie le fournisseur.",
            "Die Ware passt nicht zur deklarierten Beschreibung. Die Produktseite muss mit der Lieferung des Lieferanten abgeglichen werden.",
            "La merce non corrisponde alla descrizione dichiarata. Bisogna confrontare la scheda del prodotto con ciò che manda il fornitore.",
            "De goederen komen niet overeen met de aangegeven omschrijving. Vergelijk de productpagina met wat de leverancier stuurt."),

    /** {@code 申报价值异常} — el valor declarado les parece anómalo. */
    VALOR_ANOMALO("FPX_Q_VE", true,
            "La aduana china considera anómalo el valor declarado. Comprueba el precio del producto: declarar muy por debajo del valor real es infradeclaración.",
            "Chinese customs considers the declared value abnormal. Check the product's price: declaring far below the real value is under-declaration.",
            "A alfândega chinesa considera anómalo o valor declarado. Verifique o preço do produto: declarar muito abaixo do valor real é subdeclaração.",
            "中国海关认为申报价值异常。请核对商品价格：申报远低于实际价值属于低报。",
            "La douane chinoise juge anormale la valeur déclarée. Vérifiez le prix du produit : déclarer bien en dessous de la valeur réelle est une sous-déclaration.",
            "Der chinesische Zoll hält den deklarierten Wert für auffällig. Prüfe den Produktpreis: Weit unter dem echten Wert zu deklarieren ist eine Unterdeklaration.",
            "La dogana cinese considera anomalo il valore dichiarato. Controlla il prezzo del prodotto: dichiarare molto meno del valore reale è sottofatturazione.",
            "De Chinese douane vindt de aangegeven waarde afwijkend. Controleer de prijs van het product: ver onder de echte waarde aangeven is onderwaardering."),

    /** {@code 申报价值超限} — el valor declarado pasa del límite del canal. */
    VALOR_FUERA_DE_LIMITE("FPX_Q_DE", true,
            "El valor declarado supera el límite del canal. El pedido tiene que repartirse en más bultos o salir por otro canal.",
            "The declared value exceeds the channel's limit. The order must be split into more parcels or go through another channel.",
            "O valor declarado ultrapassa o limite do canal. A encomenda tem de ser dividida em mais volumes ou seguir por outro canal.",
            "申报价值超过渠道限额。订单需拆成更多包裹或改走其他渠道。",
            "La valeur déclarée dépasse la limite du canal. La commande doit être répartie en plus de colis ou partir par un autre canal.",
            "Der deklarierte Wert übersteigt die Grenze des Kanals. Die Bestellung muss auf mehr Pakete verteilt werden oder über einen anderen Kanal gehen.",
            "Il valore dichiarato supera il limite del canale. L'ordine va diviso in più colli o spedito con un altro canale.",
            "De aangegeven waarde overschrijdt de limiet van het kanaal. Verdeel de bestelling over meer pakketten of gebruik een ander kanaal."),

    /**
     * {@code 出口海关查验（具体原因未明）} — inspección sin motivo declarado.
     *
     * <p>No dice de quién es la culpa, así que se trata como incidencia y no como hito: el paquete está
     * parado y alguien tiene que seguirlo.
     */
    INSPECCION_SIN_MOTIVO("FPX_Q_ECI", false,
            "La aduana china ha abierto una inspección sin declarar el motivo. El paquete está parado; conviene seguirlo con el transportista.",
            "Chinese customs has opened an inspection without stating the reason. The parcel is stopped; it is worth following up with the carrier.",
            "A alfândega chinesa abriu uma inspeção sem indicar o motivo. O pacote está parado; convém acompanhá-lo com a transportadora.",
            "中国海关已开启查验，但未说明原因。包裹已停滞，建议与承运商跟进。",
            "La douane chinoise a ouvert une inspection sans en donner le motif. Le colis est bloqué ; mieux vaut le suivre avec le transporteur.",
            "Der chinesische Zoll prüft das Paket, ohne einen Grund zu nennen. Es steht still; am besten beim Spediteur nachfassen.",
            "La dogana cinese ha aperto un'ispezione senza indicare il motivo. Il pacco è fermo; conviene seguirlo con il corriere.",
            "De Chinese douane is een inspectie gestart zonder reden op te geven. Het pakket ligt stil; volg het op met de vervoerder."),

    /** {@code 出口限制} — el artículo tiene restricción de exportación. */
    RESTRINGIDO_PARA_EXPORTAR("FPX_Q_ER", true,
            "El artículo tiene restricción de exportación en China. No puede salir por este canal: hay que retirarlo del catálogo o buscarle otra vía.",
            "The item is restricted for export from China. It cannot leave through this channel: remove it from the catalogue or find another route.",
            "O artigo tem restrição de exportação na China. Não pode sair por este canal: é preciso retirá-lo do catálogo ou encontrar outra via.",
            "该商品在中国受出口限制，不能走此渠道：需从目录下架或另寻途径。",
            "L'article est soumis à une restriction d'exportation en Chine. Il ne peut pas partir par ce canal : il faut le retirer du catalogue ou trouver une autre voie.",
            "Für den Artikel gilt in China eine Ausfuhrbeschränkung. Über diesen Kanal geht er nicht: aus dem Katalog nehmen oder einen anderen Weg suchen.",
            "L'articolo ha una restrizione all'esportazione in Cina. Non può partire con questo canale: va tolto dal catalogo o spedito per un'altra via.",
            "Voor dit artikel geldt in China een exportbeperking. Het kan niet via dit kanaal: haal het uit de catalogus of zoek een andere route."),

    /** {@code 出口清关延误} — retraso en el despacho de exportación. */
    DESPACHO_RETRASADO("FPX_Q_ECCD", false,
            "El despacho de exportación va con retraso. No es un fallo de la declaración, pero el plazo prometido al comprador ya no se va a cumplir.",
            "Export clearance is running late. It is not a declaration error, but the delivery time promised to the buyer will no longer be met.",
            "O despacho de exportação está atrasado. Não é uma falha da declaração, mas o prazo prometido ao comprador já não será cumprido.",
            "出口清关延误。并非申报错误，但已无法按承诺的时效送达买家。",
            "Le dédouanement à l'export a du retard. Ce n'est pas une erreur de déclaration, mais le délai promis à l'acheteur ne sera plus tenu.",
            "Die Ausfuhrabfertigung verzögert sich. Das ist kein Deklarationsfehler, aber die zugesagte Lieferzeit wird nicht mehr eingehalten.",
            "Lo sdoganamento all'esportazione è in ritardo. Non è un errore della dichiarazione, ma il termine promesso all'acquirente non sarà più rispettato.",
            "De exportafhandeling loopt vertraging op. Het is geen fout in de aangifte, maar de aan de koper beloofde levertijd wordt niet meer gehaald."),

    /** {@code 出口海关退关} — la aduana de exportación devuelve el envío. */
    DEVUELTO_POR_LA_ADUANA("FPX_Q_ECR", false,
            "La aduana china ha devuelto el envío. El paquete no sale: hay que decidir entre reenviarlo por otro canal o reembolsar.",
            "Chinese customs has returned the shipment. The parcel is not leaving: decide whether to resend it through another channel or refund it.",
            "A alfândega chinesa devolveu o envio. O pacote não sai: é preciso decidir entre reenviá-lo por outro canal ou reembolsar.",
            "中国海关已退回该货件，包裹无法出境：需决定改走其他渠道重发或退款。",
            "La douane chinoise a renvoyé l'expédition. Le colis ne part pas : il faut choisir entre le renvoyer par un autre canal ou rembourser.",
            "Der chinesische Zoll hat die Sendung zurückgeschickt. Das Paket geht nicht raus: über einen anderen Kanal neu senden oder erstatten.",
            "La dogana cinese ha restituito la spedizione. Il pacco non parte: bisogna decidere se rispedirlo con un altro canale o rimborsare.",
            "De Chinese douane heeft de zending teruggestuurd. Het pakket vertrekt niet: kies tussen opnieuw verzenden via een ander kanaal of terugbetalen."),

    /** {@code 买家未缴关税弃货} — abandonado porque el comprador no pagó el arancel. */
    ABANDONADO_POR_ARANCEL_IMPAGADO("FPX_Q_AC", false,
            "El paquete se ha abandonado porque no se pagó el arancel en destino. Si el pedido se vendió con impuestos incluidos, esto es un fallo del despacho y no del comprador.",
            "The parcel was abandoned because the duty was not paid at destination. If the order was sold with taxes included, this is a clearance failure, not the buyer's fault.",
            "O pacote foi abandonado porque não se pagou o direito aduaneiro no destino. Se a encomenda foi vendida com impostos incluídos, é uma falha do despacho e não do comprador.",
            "包裹因目的地未缴关税而被弃置。若订单按含税价出售，则属于清关失误，并非买家责任。",
            "Le colis a été abandonné car le droit de douane n'a pas été payé à destination. Si la commande a été vendue taxes comprises, c'est une erreur du dédouanement et non de l'acheteur.",
            "Das Paket wurde aufgegeben, weil der Zoll am Zielort nicht bezahlt wurde. Wurde die Bestellung inklusive Abgaben verkauft, liegt der Fehler bei der Abfertigung und nicht beim Käufer.",
            "Il pacco è stato abbandonato perché il dazio non è stato pagato a destinazione. Se l'ordine è stato venduto con imposte incluse, è un errore dello sdoganamento e non dell'acquirente.",
            "Het pakket is achtergelaten omdat de invoerrechten op de bestemming niet zijn betaald. Is de bestelling inclusief belasting verkocht, dan ligt de fout bij de inklaring en niet bij de koper."),

    /** {@code 出口报关异常-特指海关罚没} — decomiso en aduana. */
    DECOMISADO("FPX_Q_HEC", false,
            "La aduana china ha decomisado la mercancía. No se recupera: hay que reembolsar el pedido.",
            "Chinese customs has seized the goods. They cannot be recovered: the order must be refunded.",
            "A alfândega chinesa apreendeu a mercadoria. Não se recupera: é preciso reembolsar a encomenda.",
            "中国海关已没收货物，无法追回：需为订单退款。",
            "La douane chinoise a saisi la marchandise. Elle ne sera pas récupérée : il faut rembourser la commande.",
            "Der chinesische Zoll hat die Ware beschlagnahmt. Damit ist die Ware verloren, die Bestellung muss erstattet werden.",
            "La dogana cinese ha sequestrato la merce. Non si recupera: bisogna rimborsare l'ordine.",
            "De Chinese douane heeft de goederen in beslag genomen. Ze komen niet terug: betaal de bestelling terug."),

    /** {@code 包裹异常，手工关闭} — el envío se ha cerrado a mano por una anomalía. */
    CERRADO_A_MANO("FPX_Y_OVER", false,
            "4PX ha cerrado el envío a mano por una anomalía del paquete. No va a avanzar más: hay que reclamarlo o reembolsar.",
            "4PX has closed the shipment by hand because of a problem with the parcel. It will not move any further: file a claim or refund it.",
            "A 4PX encerrou o envio manualmente por uma anomalia do pacote. Não vai avançar mais: é preciso reclamá-lo ou reembolsar.",
            "4PX 因包裹异常已人工关闭该货件，不会再有进展：需索赔或退款。",
            "4PX a clos l'expédition à la main à cause d'une anomalie du colis. Elle n'avancera plus : il faut réclamer ou rembourser.",
            "4PX hat die Sendung wegen eines Problems mit dem Paket von Hand geschlossen. Es geht nicht weiter: reklamieren oder erstatten.",
            "4PX ha chiuso la spedizione a mano per un'anomalia del pacco. Non avanzerà più: bisogna reclamarlo o rimborsare.",
            "4PX heeft de zending handmatig gesloten vanwege een probleem met het pakket. Er gebeurt niets meer: dien een claim in of betaal terug."),

    /** {@code 海外服务商销毁货物} — el proveedor de destino ha destruido la mercancía. */
    DESTRUIDO_EN_DESTINO("FPX_Y_DS", false,
            "El proveedor de destino ha destruido la mercancía. El pedido no se puede entregar: hay que reembolsarlo.",
            "The destination provider has destroyed the goods. The order cannot be delivered: it must be refunded.",
            "O prestador no destino destruiu a mercadoria. A encomenda não pode ser entregue: é preciso reembolsá-la.",
            "目的地服务商已销毁货物，订单无法送达：需退款。",
            "Le prestataire à destination a détruit la marchandise. La commande ne peut pas être livrée : il faut la rembourser.",
            "Der Dienstleister am Zielort hat die Ware vernichtet. Die Bestellung kann nicht zugestellt werden und muss erstattet werden.",
            "Il fornitore a destinazione ha distrutto la merce. L'ordine non si può consegnare: va rimborsato.",
            "De dienstverlener op de bestemming heeft de goederen vernietigd. De bestelling kan niet worden bezorgd: betaal haar terug.");

    /**
     * Los cuatro códigos del tramo de aduana de exportación que <b>sí son tránsito normal</b>.
     *
     * <p>Están aquí con nombre propio porque es lo que impide que el tramo entero se trate como
     * problema. {@code ECC} es además un hito que el comprador quiere ver: su paquete ha pasado la
     * aduana china.
     */
    private enum RegularClearance {

        /** {@code 中国海关出口报关中} — en trámite de exportación. */
        EN_TRAMITE("FPX_Q_UEPC"),

        /** {@code 到达出口口岸中心} — llegada al centro del puerto de salida. */
        LLEGADA_AL_PUERTO("FPX_Q_AAEC"),

        /** {@code 出口海关放行} — DESPACHADO por la aduana de exportación. */
        DESPACHADO("FPX_Q_ECC"),

        /** {@code 离开出口口岸中心} — salida del centro del puerto. */
        SALIDA_DEL_PUERTO("FPX_Q_DFEC");

        private final String code;

        RegularClearance(String code) {
            this.code = code;
        }

        static boolean matches(String codeText) {
            for (RegularClearance value : values()) {
                if (value.code.equals(codeText)) {
                    return true;
                }
            }
            return false;
        }
    }

    private final String code;
    private final boolean ourFault;
    private final LocalizedText cause;

    FourPxCustomsIssue(String code, boolean ourFault, String... translations) {
        this.code = code;
        this.ourFault = ourFault;
        this.cause = new LocalizedText(translations);
    }

    public String code() {
        return code;
    }

    /**
     * ¿Se arregla en nuestro catálogo?
     *
     * <p>Separa «corrige el producto y relanza» de «esto ya no se recupera». No es un matiz informativo:
     * decide si tiene sentido volver a intentar el envío.
     */
    public boolean ourFault() {
        return ourFault;
    }

    /** Qué ha pasado y qué hay que hacer, para el aviso al administrador. */
    public String cause() {
        return cause.of(LocaleHolder.get());
    }

    /** El problema catalogado con ese código de trayectoria, o {@code null} si no es ninguno. */
    public static FourPxCustomsIssue of(String businessLinkCode) {
        if (businessLinkCode == null) {
            return null;
        }
        String codeText = businessLinkCode.trim().toUpperCase();
        for (FourPxCustomsIssue value : values()) {
            if (value.code.equals(codeText)) {
                return value;
            }
        }
        return null;
    }

    /**
     * ¿Este código hay que tratarlo como incidencia del panel en vez de como hito del seguimiento?
     *
     * <p>Tres preguntas en orden: si está catalogado como problema, sí; si es uno de los cuatro trámites
     * normales, no; y si no lo conocemos, manda el sesgo del tramo
     * ({@link FourPxTrackSegment#isIncidentByDefault()}), que solo está a cierto en los dos tramos de
     * excepción. Un código con otra forma —su propia ficha de ejemplo devuelve {@code "AA"}— no es
     * incidencia: es un código que no sabemos leer, y eso lo resuelve quien construye el seguimiento.
     */
    public static boolean isIncident(String businessLinkCode) {
        if (of(businessLinkCode) != null) {
            return true;
        }
        String codeText = businessLinkCode == null ? "" : businessLinkCode.trim().toUpperCase();
        if (RegularClearance.matches(codeText)) {
            return false;
        }
        FourPxTrackSegment segment = FourPxTrackSegment.from(codeText);
        return segment != null && segment.isIncidentByDefault();
    }

    /**
     * Qué hay que contarle al administrador de este código. Para los dieciséis catalogados, su causa;
     * para un código desconocido de un tramo de excepción, un texto que dice exactamente eso en vez de
     * inventarse un motivo.
     */
    public static String explain(String businessLinkCode) {
        FourPxCustomsIssue known = of(businessLinkCode);
        if (known != null) {
            return known.cause();
        }
        return FulfillmentMessage.UNKNOWN_CUSTOMS_CODE.of(LocaleHolder.get(), businessLinkCode);
    }
}
