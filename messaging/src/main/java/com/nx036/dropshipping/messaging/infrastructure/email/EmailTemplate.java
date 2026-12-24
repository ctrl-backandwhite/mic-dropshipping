package com.nx036.dropshipping.messaging.infrastructure.email;

import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.util.Map;

/**
 * El único punto por el que pasa el renderizado de un correo (y de la página de baja que se abre desde
 * él): añade la paleta al modelo para que ninguna plantilla tenga que escribir un color a mano.
 *
 * <p>Se hizo como método estático y no como bean para no obligar a cambiar el constructor de los tres
 * servicios que renderizan; el motor de Thymeleaf ya les llega inyectado.
 */
public final class EmailTemplate {

    /** Nombre con el que las plantillas ven la paleta: {@code ${tema['texto']}}. */
    public static final String TOPIC = "tema";

    private EmailTemplate() {
    }

    public static String renderizar(TemplateEngine motor, String template, Map<String, Object> variables) {
        Context ctx = new Context();
        variables.forEach(ctx::setVariable);
        ctx.setVariable(TOPIC, EmailColor.forTemplate());
        return motor.process(template, ctx);
    }
}
