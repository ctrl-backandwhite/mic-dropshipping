package com.nexaplatform.dropshipping.infrastructure.email;

import com.nexaplatform.dropshipping.application.service.ContactService;
import com.nexaplatform.dropshipping.domain.repository.NotificationRepository;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.integration.locale.LocaleHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Lo que RECIBE una persona, renderizado de verdad: el acuse del formulario de contacto en los 8 idiomas
 * (la plantilla estaba escrita en español, sin variables) y los textos de la página de login (estaba solo en
 * inglés).
 */
class CorreosYPaginasPorIdiomaRenderTest {

    private static final List<String> IDIOMAS = List.of("es", "en", "pt", "zh", "fr", "de", "it", "nl");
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

    @AfterEach
    void limpia() {
        LocaleHolder.clear();
    }

    @SuppressWarnings("unchecked")
    private String acuseRenderizado(String idioma) {
        EmailQueueService correo = mock(EmailQueueService.class);
        ContactService service = new ContactService(mock(UserRepository.class), mock(NotificationRepository.class),
                correo);
        LocaleHolder.set(idioma);
        service.submit("Ana", "ana@example.com", "Mi pedido", "¿Dónde está?");
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(correo).enqueue(eq("ana@example.com"), anyString(), eq("emails/contact-ack"), vars.capture());
        return PlantillaDeCorreo.renderizar(motor, "emails/contact-ack", vars.getValue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"es", "en", "pt", "zh", "fr", "de", "it", "nl"})
    void elAcuseDeContactoSeRenderizaEnElIdiomaPedidoYSinHuecosSinResolver(String idioma) {
        String html = acuseRenderizado(idioma);

        assertThat(html).contains("lang=\"" + idioma + "\"").contains("Mi pedido").contains("<strong");
        assertThat(html).doesNotContain("${").doesNotContain(" th:");
        if (!idioma.equals("es")) {
            assertThat(html).doesNotContain("Hemos recibido").doesNotContain("Un cordial saludo")
                    .doesNotContain("Moda y complementos");
        }
    }

    @Test
    void cadaIdiomaDelAcuseEsDistinto() {
        Set<String> cuerpos = new HashSet<>();
        for (String idioma : IDIOMAS) {
            cuerpos.add(acuseRenderizado(idioma));
        }
        assertThat(cuerpos).hasSize(8);
    }

    @Test
    void laPaginaDeLoginTieneTodosSusTextosEnLosOchoIdiomas() throws IOException {
        ResourceBundleMessageSource mensajes = new ResourceBundleMessageSource();
        mensajes.setBasename("i18n/messages");
        mensajes.setDefaultEncoding("UTF-8");
        mensajes.setFallbackToSystemLocale(false);
        String pagina = Files.readString(Path.of("src/main/resources/templates/login.html"), StandardCharsets.UTF_8);
        List<String> claves = List.of("login.subtitle", "login.error", "login.logout", "login.email", "login.password",
                "login.submit", "login.noaccount", "login.register");
        Set<String> subtitulos = new HashSet<>();
        for (String clave : claves) {
            // La página no puede dejar ningún texto sin pasar por el paquete de mensajes.
            assertThat(pagina).contains("#{" + clave + "}");
            for (String idioma : IDIOMAS) {
                String texto = mensajes.getMessage(clave, null, Locale.forLanguageTag(idioma));
                assertThat(texto).as(clave + " en " + idioma).isNotBlank().doesNotContain("''");
                if (clave.equals("login.subtitle")) {
                    subtitulos.add(texto);
                }
            }
        }
        assertThat(subtitulos).hasSize(8);
        // Un idioma fuera de los ocho cae en español, nunca en el del servidor.
        assertThat(mensajes.getMessage("login.submit", null, Locale.forLanguageTag("ja"))).isEqualTo("Iniciar sesión");
        assertThat(mensajes.getMessage("login.submit", null, Locale.forLanguageTag("pt-BR")))
                .isEqualTo("Iniciar sessão");
        assertThat(pagina).doesNotContain("Sign in to your dashboard").doesNotContain("Invalid email or password");
    }
}
