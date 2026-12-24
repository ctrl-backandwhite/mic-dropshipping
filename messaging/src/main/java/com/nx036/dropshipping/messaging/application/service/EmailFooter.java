package com.nx036.dropshipping.messaging.application.service;

import com.nx036.dropshipping.common.domain.enums.EmailNote;
import com.nx036.dropshipping.common.domain.enums.Languages;

import java.util.Map;

/**
 * Pie e idioma del documento de un correo de {@code emails/notification} en el idioma del
 * DESTINATARIO.
 *
 * <p>Por qué existe: la plantilla trae como respaldo «Este es un mensaje automático…»
 * en español. Los correos que no ponían {@code footerNote} (plan contratado, cobro fallido,
 * código para borrar un método de pago, avisos de afiliado…) los enseñaban en español aunque el cuerpo
 * estuviera en el idioma del usuario. Solo rellena lo que el emisor no haya puesto ya.
 */
public final class EmailFooter {

    private EmailFooter() {
    }

    /** Pone {@code footerNote} y {@code lang} si faltan; devuelve el mismo mapa. */
    public static Map<String, Object> inLanguage(Map<String, Object> vars, String lang) {
        String language = Languages.shortened(lang);
        vars.putIfAbsent("footerNote", EmailNote.AUTOMATIC.of(language));
        vars.putIfAbsent("lang", language);
        return vars;
    }
}
