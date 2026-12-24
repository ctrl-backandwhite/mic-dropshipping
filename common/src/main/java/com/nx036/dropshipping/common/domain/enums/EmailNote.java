package com.nx036.dropshipping.common.domain.enums;

/** El pie que llevan todos los correos automáticos. */
public enum EmailNote implements MessageCode {

    AUTOMATIC("Este es un mensaje automático, no respondas a este correo.",
            "This is an automated message, please do not reply to this email.",
            "Esta é uma mensagem automática, não responda a este e-mail.", "这是一封自动邮件，请勿回复。",
            "Ceci est un message automatique, merci de ne pas y répondre.",
            "Dies ist eine automatische Nachricht, bitte antworte nicht auf diese E-Mail.",
            "Questo è un messaggio automatico, non rispondere a questa email.",
            "Dit is een automatisch bericht, beantwoord deze e-mail niet.");

    private final LocalizedText text;

    EmailNote(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
