package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.enums.BrandTagline;
import com.nexaplatform.dropshipping.domain.enums.Idiomas;
import com.nexaplatform.dropshipping.domain.enums.OrderEmailLabel;

import java.util.Map;

/**
 * Cabecera, pie e idioma del documento de un correo de {@code emails/notification} en el idioma del
 * DESTINATARIO.
 *
 * <p>Por qué existe: la plantilla trae como respaldo «Moda y complementos» y «Este es un mensaje automático…»
 * en español. Los correos que no ponían {@code tagline} y {@code footerNote} (plan contratado, cobro fallido,
 * código para borrar un método de pago, avisos de afiliado…) los enseñaban en español aunque el cuerpo
 * estuviera en el idioma del usuario. Solo rellena lo que el emisor no haya puesto ya.
 */
public final class PieDeCorreo {

    private PieDeCorreo() {
    }

    /** Pone {@code tagline}, {@code footerNote} y {@code lang} si faltan; devuelve el mismo mapa. */
    public static Map<String, Object> enIdioma(Map<String, Object> vars, String lang) {
        String idioma = Idiomas.corto(lang);
        vars.putIfAbsent("tagline", BrandTagline.of(idioma));
        vars.putIfAbsent("footerNote", OrderEmailLabel.AUTO_NOTE.of(idioma));
        vars.putIfAbsent("lang", idioma);
        return vars;
    }
}
