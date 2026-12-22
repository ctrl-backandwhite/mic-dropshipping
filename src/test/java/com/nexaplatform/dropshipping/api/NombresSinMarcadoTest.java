package com.nexaplatform.dropshipping.api;

import com.nexaplatform.dropshipping.api.dto.in.AddressDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.RegisterDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.UpdateProfileDtoIn;
import com.nexaplatform.dropshipping.domain.enums.AuthEmailLabel;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.StringTemplateResolver;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El nombre que escribe quien se registra llegaba sin escapar a correos legítimos nuestros: cualquiera podía
 * mandar, desde nuestro dominio, un enlace propio metido en el saludo.
 */
class NombresSinMarcadoTest {

    private static final String ATAQUE = "<a href=\"https://malo.example\">pulsa</a>";

    private final Validator validador = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void elNombreEntraEscapadoEnLosCuerposDeCorreo() {
        assertThat(AuthEmailLabel.RESET_BODY.of("es", ATAQUE)).doesNotContain("<a href").contains("&lt;a href");
        assertThat(AuthEmailLabel.LOGIN_BODY.of("en", ATAQUE)).doesNotContain("<a href");
    }

    @Test
    void elSaludoQueSePintaComoTextoNoSeEscapaDosVeces() {
        assertThat(AuthEmailLabel.DELETE_GREETING.of("es", "Tom & Ana")).contains("Tom & Ana");
    }

    @Test
    void niElAltaNiElPerfilNiLaDireccionAdmitenSignosDeEtiqueta() {
        assertThat(validador.validateProperty(RegisterDtoIn.builder().firstName("<b>").build(), "firstName"))
                .extracting(v -> v.getMessage()).containsExactly("NAME_MARKUP_NOT_ALLOWED");
        assertThat(validador.validateProperty(UpdateProfileDtoIn.builder().displayName("a>b").build(), "displayName"))
                .hasSize(1);
        assertThat(validador.validateProperty(AddressDtoIn.builder().fullName("<img>").build(), "fullName")).hasSize(1);
        assertThat(validador.validateProperty(AddressDtoIn.builder().fullName("José O'Neill & Co").build(), "fullName"))
                .isEmpty();
    }

    @Test
    void elTextoPlanoDeUnAvisoNoSePintaComoHtml() throws IOException {
        String plantilla;
        try (InputStream in = getClass().getResourceAsStream("/templates/emails/notification.html")) {
            plantilla = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        // Solo el bloque del cuerpo: el resto de la plantilla depende de fragmentos y del tema.
        String cuerpo = plantilla
                .substring(plantilla.indexOf("<div th:style"),
                        plantilla.indexOf("</td></tr>", plantilla.indexOf("<div th:style")))
                .replace("th:style", "data-estilo");
        SpringTemplateEngine motor = new SpringTemplateEngine();
        StringTemplateResolver resolver = new StringTemplateResolver();
        resolver.setTemplateMode(TemplateMode.HTML);
        motor.setTemplateResolver(resolver);
        Context contexto = new Context();
        contexto.setVariable("body", ATAQUE);

        assertThat(motor.process(cuerpo, contexto)).doesNotContain("<a href").contains("&lt;a href");
    }
}
