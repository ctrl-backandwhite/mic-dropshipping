package com.nx036.dropshipping.messaging.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Correo, avisos, push y soporte: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum MessagingErrorCode implements MessageCode {

    NOTIFICATION_NOT_FOUND("No se ha encontrado el aviso.", "Notification not found.",
            "Não foi possível encontrar o aviso.", "未找到该通知。", "Notification introuvable.",
            "Benachrichtigung nicht gefunden.", "Notifica non trovata.", "Melding niet gevonden."),
    NOTIFICATION_STATUS_INVALID("El estado de aviso {0} no existe.", "The notification status {0} does not exist.",
            "O estado de aviso {0} não existe.", "通知状态 {0} 不存在。", "Le statut de notification {0} n'existe pas.",
            "Den Benachrichtigungsstatus {0} gibt es nicht.", "Lo stato di notifica {0} non esiste.",
            "De meldingsstatus {0} bestaat niet."),
    RECIPIENT_NOT_FOUND("No se ha encontrado al usuario {0}.", "User {0} was not found.",
            "Não foi possível encontrar o utilizador {0}.", "未找到用户 {0}。", "L'utilisateur {0} est introuvable.",
            "Der Benutzer {0} wurde nicht gefunden.", "L'utente {0} non è stato trovato.",
            "Gebruiker {0} is niet gevonden."),
    TICKET_NOT_FOUND("No se ha encontrado la consulta de soporte.", "Support ticket not found.",
            "Não foi possível encontrar o pedido de apoio.", "未找到该客服工单。", "Demande d'assistance introuvable.",
            "Supportanfrage nicht gefunden.", "Richiesta di assistenza non trovata.", "Supportverzoek niet gevonden."),
    MESSAGE_EMPTY("El mensaje no puede estar vacío.", "The message cannot be empty.",
            "A mensagem não pode estar vazia.", "消息不能为空。", "Le message ne peut pas être vide.",
            "Die Nachricht darf nicht leer sein.", "Il messaggio non può essere vuoto.",
            "Het bericht mag niet leeg zijn."),
    EMAIL_REQUIRED("Indica un correo electrónico.", "Please provide an email address.", "Indique um e-mail.", "请填写邮箱。",
            "Indiquez une adresse e-mail.", "Gib eine E-Mail-Adresse an.", "Indica un'email.",
            "Geef een e-mailadres op."),
    NEWSLETTER_CONTENT_REQUIRED("El boletín necesita asunto y contenido.",
            "The newsletter needs a subject and content.", "A newsletter precisa de assunto e conteúdo.",
            "简报需要填写主题和内容。", "La newsletter doit avoir un objet et un contenu.",
            "Der Newsletter braucht einen Betreff und einen Inhalt.",
            "La newsletter ha bisogno di oggetto e contenuto.", "De nieuwsbrief heeft een onderwerp en inhoud nodig."),
    PUSH_TOKEN_INVALID("El identificador del dispositivo para los avisos no es válido.",
            "The device identifier for notifications is not valid.",
            "O identificador do dispositivo para os avisos não é válido.", "用于通知的设备标识无效。",
            "L'identifiant de l'appareil pour les notifications n'est pas valide.",
            "Die Gerätekennung für Benachrichtigungen ist ungültig.",
            "L'identificativo del dispositivo per le notifiche non è valido.",
            "De apparaat-ID voor meldingen is ongeldig.");

    private final LocalizedText text;

    MessagingErrorCode(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
