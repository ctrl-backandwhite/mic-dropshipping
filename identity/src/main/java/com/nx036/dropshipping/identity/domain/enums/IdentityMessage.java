package com.nx036.dropshipping.identity.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Avisos de cuenta y acceso: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum IdentityMessage implements MessageCode {

    ACCOUNT_CREATED("Cuenta creada. Mira tu correo para activarla.",
            "Account created. Check your email to activate it.", "Conta criada. Consulte o seu e-mail para a ativar.",
            "账户已创建。请查收您的邮件以激活账户。", "Compte créé. Consultez votre e-mail pour l'activer.",
            "Konto erstellt. Sieh in deinen E-Mails nach, um es zu aktivieren.",
            "Account creato. Controlla la tua e-mail per attivarlo.",
            "Account aangemaakt. Bekijk je e-mail om het te activeren."),
    UNKNOWN_DEVICE("Dispositivo desconocido", "Unknown device", "Dispositivo desconhecido", "未知设备", "Appareil inconnu",
            "Unbekanntes Gerät", "Dispositivo sconosciuto", "Onbekend apparaat"),
    UNKNOWN_BROWSER("Navegador", "Browser", "Navegador", "浏览器", "Navigateur", "Browser", "Browser", "Browser");

    private final LocalizedText text;

    IdentityMessage(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
