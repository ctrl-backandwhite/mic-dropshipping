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
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.util.HashSet;
import java.util.List;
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
}
