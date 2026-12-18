package com.nexaplatform.dropshipping.infrastructure.email;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Decisión del titular (18-dic-2026): la cabecera de todos los correos es solo «NX036», sin descriptor
 * («Moda y complementos» en ocho idiomas, ni «Dropshipping» para socios). Se renderizan las plantillas en
 * los 8 idiomas y se vigila además el texto fuente de cada una.
 */
class CabeceraSoloMarcaTest {

    private static final List<String> PROHIBIDOS = List.of("Moda y complementos", "Fashion and accessories",
            "Moda e acessórios", "时尚与配饰", "Mode et accessoires", "Mode und Accessoires", "Moda e accessori",
            "Mode en accessoires", "· Dropshipping", "&#183; Dropshipping", "一件代发");

    private static SpringTemplateEngine motor;

    @BeforeAll
    static void motor() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding("UTF-8");
        motor = new SpringTemplateEngine();
        motor.setTemplateResolver(resolver);
    }

    @ParameterizedTest
    @ValueSource(strings = {"es", "en", "pt", "zh", "fr", "de", "it", "nl"})
    void ningunaPlantillaPintaDescriptorEnLaCabecera(String lang) {
        Map<String, Map<String, Object>> plantillas = Map.of("notification",
                Map.of("title", "T", "bodyHtml", "B", "footerNote", "F"), "welcome",
                Map.of("title", "Título de bienvenida", "bodyHtml", "B", "footerNote", "F"), "contact-ack",
                mapa("title", "T", "greeting", "G", "intro", "I", "timeBefore", "a", "hours", "h", "timeAfter", "d",
                        "subject", "S", "subjectLabel", "L", "bye", "b", "team", "t", "footerNote", "F"),
                "account-deletion-code",
                Map.of("title", "T", "greeting", "G", "intro", "I", "code", "123456", "expires", "E", "ignoreNote", "N",
                        "footerNote", "F"),
                "legal-update",
                Map.of("title", "T", "intro", "I", "whatToDo", "W", "privacyUrl", "https://x", "privacyLabel", "P",
                        "termsUrl", "https://x", "termsLabel", "T", "version", "v", "footerNote", "F"),
                "viewed-products",
                Map.of("title", "T", "intro", "I", "rows", List.of(), "ctaUrl", "https://x", "ctaLabel", "C",
                        "footerNote", "F", "unsubscribeUrl", "https://x", "unsubscribeLabel", "U"),
                "new-products", Map.of("title", "T", "intro", "I", "categories", List.of(), "ctaUrl", "https://x",
                        "ctaLabel", "C", "footerNote", "F", "unsubscribeUrl", "https://x", "unsubscribeLabel", "U"));
        plantillas.forEach((nombre, base) -> {
            Map<String, Object> vars = new java.util.HashMap<>(base);
            vars.put("lang", lang);
            String html = PlantillaDeCorreo.renderizar(motor, "emails/" + nombre, vars);
            assertThat(html).as(nombre + " en " + lang).contains("NX036");
            for (String prohibido : PROHIBIDOS) {
                assertThat(html).as(nombre + " en " + lang).doesNotContain(prohibido);
            }
        });
    }

    private static Map<String, Object> mapa(Object... pares) {
        Map<String, Object> m = new java.util.HashMap<>();
        for (int i = 0; i < pares.length; i += 2) {
            m.put((String) pares[i], pares[i + 1]);
        }
        return m;
    }

    @Test
    void elPreheaderDeLaBienvenidaEsSuTituloLocalizadoYNoLaCabecera() {
        String html = PlantillaDeCorreo.renderizar(motor, "emails/welcome",
                Map.of("title", "Confirma tu cuenta", "bodyHtml", "B", "lang", "es"));
        assertThat(html).contains("opacity:0;mso-hide:all;\">Confirma tu cuenta</div>");
    }

    @Test
    void elTextoFuenteDeLasPlantillasNoTraeElDescriptor() throws IOException {
        try (Stream<Path> ficheros = Files.list(Path.of("src/main/resources/templates/emails"))) {
            for (Path f : ficheros.filter(p -> p.toString().endsWith(".html")).toList()) {
                String fuente = Files.readString(f, StandardCharsets.UTF_8);
                assertThat(fuente).as(f.getFileName().toString()).doesNotContain("Moda y complementos")
                        .doesNotContain("tagline");
            }
        }
    }
}
