package com.nx036.dropshipping.extras.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Academia, mentores, diseño a medida, búsqueda de producto, app y métricas: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum ExtrasErrorCode implements MessageCode {

    COURSE_NOT_FOUND("No se ha encontrado el curso.", "Course not found.", "Não foi possível encontrar o curso.",
            "未找到该课程。", "Cours introuvable.", "Kurs nicht gefunden.", "Corso non trovato.", "Cursus niet gevonden."),
    ENROLLMENT_NOT_FOUND("No se ha encontrado la inscripción.", "Enrolment not found.",
            "Não foi possível encontrar a inscrição.", "未找到该报名记录。", "Inscription introuvable.",
            "Anmeldung nicht gefunden.", "Iscrizione non trovata.", "Inschrijving niet gevonden."),
    MENTOR_NOT_FOUND("No se ha encontrado el mentor.", "Mentor not found.", "Não foi possível encontrar o mentor.",
            "未找到该导师。", "Mentor introuvable.", "Mentor nicht gefunden.", "Mentor non trovato.", "Mentor niet gevonden."),
    MENTOR_BOOKING_NOT_FOUND("No se ha encontrado la reserva.", "Booking not found.",
            "Não foi possível encontrar a reserva.", "未找到该预约。", "Réservation introuvable.", "Buchung nicht gefunden.",
            "Prenotazione non trovata.", "Boeking niet gevonden."),
    MENTOR_EMAIL_REQUIRED("Indica el correo de un usuario ya registrado para el mentor.",
            "Provide the email of an already registered user for the mentor.",
            "Indique o e-mail de um utilizador já registado para o mentor.", "请填写已注册用户的邮箱作为导师。",
            "Indiquez l'adresse e-mail d'un utilisateur déjà inscrit pour le mentor.",
            "Gib für den Mentor die E-Mail-Adresse eines registrierten Benutzers an.",
            "Indica l'email di un utente già registrato per il mentor.",
            "Geef het e-mailadres van een geregistreerde gebruiker op voor de mentor."),
    MENTOR_HEADLINE_REQUIRED("Indica el titular del mentor.", "Please provide the mentor's headline.",
            "Indique o título do mentor.", "请填写导师简介标题。", "Indiquez l'accroche du mentor.",
            "Gib die Überschrift des Mentors an.", "Indica il titolo del mentor.", "Geef de kop van de mentor op."),
    ODM_PROJECT_NOT_FOUND("No se ha encontrado el proyecto a medida.", "Custom project not found.",
            "Não foi possível encontrar o projeto à medida.", "未找到该定制项目。", "Projet sur mesure introuvable.",
            "Individuelles Projekt nicht gefunden.", "Progetto su misura non trovato.",
            "Maatwerkproject niet gevonden."),
    DESIGN_NOT_FOUND("No se ha encontrado el diseño.", "Design not found.", "Não foi possível encontrar o design.",
            "未找到该设计。", "Création introuvable.", "Design nicht gefunden.", "Design non trovato.",
            "Ontwerp niet gevonden."),
    SOURCING_REQUEST_NOT_FOUND("No se ha encontrado la solicitud de búsqueda de producto.",
            "Sourcing request not found.", "Não foi possível encontrar o pedido de procura de produto.", "未找到该采购需求。",
            "Demande de recherche de produit introuvable.", "Beschaffungsanfrage nicht gefunden.",
            "Richiesta di ricerca prodotto non trovata.", "Inkoopverzoek niet gevonden."),
    SOURCING_AGENT_NOT_FOUND("No se ha encontrado el agente.", "Agent not found.",
            "Não foi possível encontrar o agente.", "未找到该采购专员。", "Agent introuvable.", "Agent nicht gefunden.",
            "Agente non trovato.", "Agent niet gevonden."),
    SOURCING_QUOTE_NOT_FOUND("No se ha encontrado el presupuesto.", "Quote not found.",
            "Não foi possível encontrar o orçamento.", "未找到该报价。", "Devis introuvable.", "Angebot nicht gefunden.",
            "Preventivo non trovato.", "Offerte niet gevonden."),
    SOURCING_QUOTE_MISMATCH("El presupuesto no es de esta solicitud.", "The quote does not belong to this request.",
            "O orçamento não pertence a este pedido.", "该报价不属于此需求。", "Le devis ne correspond pas à cette demande.",
            "Das Angebot gehört nicht zu dieser Anfrage.", "Il preventivo non appartiene a questa richiesta.",
            "De offerte hoort niet bij dit verzoek."),
    SOURCING_QUOTA_REACHED("Has llegado al máximo de solicitudes de tu plan {0} ({1} de {2}).",
            "You have reached the request limit of your {0} plan ({1} of {2}).",
            "Atingiu o máximo de pedidos do seu plano {0} ({1} de {2}).", "您已达到 {0} 套餐的需求上限（{1}/{2}）。",
            "Vous avez atteint le maximum de demandes de votre forfait {0} ({1} sur {2}).",
            "Du hast das Anfragelimit deines Tarifs {0} erreicht ({1} von {2}).",
            "Hai raggiunto il massimo di richieste del tuo piano {0} ({1} su {2}).",
            "Je hebt het maximum aantal verzoeken van je abonnement {0} bereikt ({1} van {2})."),
    SOURCING_URL_INVALID("Escribe una dirección web válida, que empiece por http o https.",
            "Enter a valid web address starting with http or https.",
            "Introduza um endereço web válido, que comece por http ou https.", "请输入以 http 或 https 开头的有效网址。",
            "Saisissez une adresse web valide commençant par http ou https.",
            "Gib eine gültige Webadresse ein, die mit http oder https beginnt.",
            "Inserisci un indirizzo web valido che inizi con http o https.",
            "Voer een geldig webadres in dat met http of https begint."),
    SOURCING_MARKETPLACE_UNSUPPORTED("No trabajamos con esa web. Usa 1688, Taobao, AliExpress, eBay o Amazon.",
            "We do not support that site. Use 1688, Taobao, AliExpress, eBay or Amazon.",
            "Não trabalhamos com esse site. Use 1688, Taobao, AliExpress, eBay ou Amazon.",
            "暂不支持该网站。请使用 1688、淘宝、AliExpress、eBay 或 Amazon。",
            "Nous ne prenons pas en charge ce site. Utilisez 1688, Taobao, AliExpress, eBay ou Amazon.",
            "Diese Website wird nicht unterstützt. Nutze 1688, Taobao, AliExpress, eBay oder Amazon.",
            "Non supportiamo quel sito. Usa 1688, Taobao, AliExpress, eBay o Amazon.",
            "We ondersteunen die site niet. Gebruik 1688, Taobao, AliExpress, eBay of Amazon."),
    SOURCING_HAS_ACCEPTED_QUOTE("No se puede eliminar: la solicitud ya tiene un presupuesto aceptado.",
            "It cannot be deleted: the request already has an accepted quote.",
            "Não é possível eliminar: o pedido já tem um orçamento aceite.", "无法删除：该需求已有接受的报价。",
            "Suppression impossible : la demande a déjà un devis accepté.",
            "Löschen nicht möglich: Für die Anfrage wurde schon ein Angebot angenommen.",
            "Impossibile eliminarla: la richiesta ha già un preventivo accettato.",
            "Verwijderen kan niet: er is al een offerte geaccepteerd voor dit verzoek."),
    INTELLIGENCE_ALERT_NOT_FOUND("No se ha encontrado la alerta.", "Alert not found.",
            "Não foi possível encontrar o alerta.", "未找到该提醒。", "Alerte introuvable.", "Hinweis nicht gefunden.",
            "Avviso non trovato.", "Waarschuwing niet gevonden.");

    private final LocalizedText text;

    ExtrasErrorCode(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
