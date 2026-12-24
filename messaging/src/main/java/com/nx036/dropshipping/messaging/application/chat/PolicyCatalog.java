package com.nx036.dropshipping.messaging.application.chat;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Los hechos sobre envíos, plazos, aduanas y devoluciones que el asistente puede
 * afirmar. Van en un fichero del proyecto y no en la base de datos por una razón
 * práctica: son texto que compromete a la empresa ante un cliente, así que pasan
 * por revisión de código como cualquier otra cosa que se publica.
 *
 * <p>
 * Se cargan una vez al arrancar. Si el fichero solo tiene instrucciones y
 * comentarios —como viene de fábrica— el catálogo queda vacío y el asistente
 * responde que no lo sabe, que es justo lo que debe hacer: inventarse una
 * condición de devolución es peor que no contestar.
 */
@Slf4j
@Component
public class PolicyCatalog {

    private static final String PATH = "chat/politicas.md";
    private static final Pattern COMMENTS = Pattern.compile("<!--.*?-->", Pattern.DOTALL);

    private final String doneCount;

    public PolicyCatalog() {
        this.doneCount = load();
    }

    /** Los hechos publicables, o cadena vacía si no se ha escrito ninguno. */
    public String done() {
        return doneCount;
    }

    public boolean vacio() {
        return doneCount.isBlank();
    }

    private String load() {
        ClassPathResource resource = new ClassPathResource(PATH);
        if (!resource.exists()) {
            log.info("Sin catálogo de políticas ({}): el asistente no responderá sobre condiciones", PATH);
            return "";
        }
        try (InputStream in = resource.getInputStream()) {
            String raw = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            // Fuera los comentarios: son instrucciones para quien edita el fichero, no hechos que
            // el asistente deba contar a un cliente. Y fuera la cabecera de instrucciones, que va
            // hasta el primer encabezado de sección.
            String withoutComments = COMMENTS.matcher(raw).replaceAll("");
            Matcher firstSection = Pattern.compile("(?m)^## ").matcher(withoutComments);
            if (!firstSection.find()) {
                return "";
            }
            return withoutComments.substring(firstSection.start()).trim();
        } catch (IOException e) {
            log.warn("No se pudo leer {}: {}", PATH, e.getMessage());
            return "";
        }
    }
}
