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
            "De apparaat-ID voor meldingen is ongeldig."),
    APP_RELEASE_NOT_FOUND("No se ha encontrado la versión de la aplicación.", "App version not found.",
            "Não foi possível encontrar a versão da aplicação.", "未找到该应用版本。", "Version de l'application introuvable.",
            "App-Version nicht gefunden.", "Versione dell'app non trovata.", "App-versie niet gevonden."),
    APP_PLATFORM_INVALID("La plataforma debe ser android o ios.", "The platform must be android or ios.",
            "A plataforma deve ser android ou ios.", "平台必须是 android 或 ios。", "La plateforme doit être android ou ios.",
            "Die Plattform muss android oder ios sein.", "La piattaforma deve essere android o ios.",
            "Het platform moet android of ios zijn."),
    APP_VERSION_NOT_INTEGER("Las versiones deben ser números enteros a partir de 0.",
            "Versions must be whole numbers from 0.", "As versões devem ser números inteiros a partir de 0.",
            "版本号必须是大于或等于 0 的整数。", "Les versions doivent être des nombres entiers à partir de 0.",
            "Versionen müssen ganze Zahlen ab 0 sein.", "Le versioni devono essere numeri interi da 0 in su.",
            "Versies moeten hele getallen vanaf 0 zijn."),
    APP_MINIMUM_ABOVE_LATEST("La versión mínima no puede ser mayor que la última.",
            "The minimum version cannot be higher than the latest one.",
            "A versão mínima não pode ser superior à mais recente.", "最低版本不能高于最新版本。",
            "La version minimale ne peut pas être supérieure à la dernière.",
            "Die Mindestversion darf nicht höher als die neueste sein.",
            "La versione minima non può essere superiore all'ultima.",
            "De minimale versie mag niet hoger zijn dan de nieuwste."),
    APP_STORE_URL_NOT_HTTPS("La dirección de la tienda debe empezar por https.",
            "The store address must start with https.", "O endereço da loja deve começar por https.",
            "商店地址必须以 https 开头。", "L'adresse de la boutique doit commencer par https.",
            "Die Adresse des Stores muss mit https beginnen.", "L'indirizzo dello store deve iniziare con https.",
            "Het adres van de winkel moet met https beginnen.");

    private final LocalizedText text;

    MessagingErrorCode(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
