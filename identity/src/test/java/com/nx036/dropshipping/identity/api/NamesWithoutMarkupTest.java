package com.nx036.dropshipping.identity.api;

import com.nx036.dropshipping.identity.api.dto.in.AddressDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.RegisterDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.UpdateProfileDtoIn;
import com.nx036.dropshipping.identity.domain.enums.AuthEmailLabel;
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
class NamesWithoutMarkupTest {

    private static final String ATTACK = "<a href=\"https://malo.example\">pulsa</a>";

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void theNameIsEscapedInEmailBodies() {
        assertThat(AuthEmailLabel.RESET_BODY.of("es", ATTACK)).doesNotContain("<a href").contains("&lt;a href");
        assertThat(AuthEmailLabel.LOGIN_BODY.of("en", ATTACK)).doesNotContain("<a href");
    }

    @Test
    void theGreetingRenderedAsTextIsNotEscapedTwice() {
        assertThat(AuthEmailLabel.DELETE_GREETING.of("es", "Tom & Ana")).contains("Tom & Ana");
    }

    @Test
    void neitherSignUpNorProfileNorAddressAcceptTagCharacters() {
        assertThat(validator.validateProperty(RegisterDtoIn.builder().firstName("<b>").build(), "firstName"))
                .extracting(v -> v.getMessage()).containsExactly("NAME_MARKUP_NOT_ALLOWED");
        assertThat(validator.validateProperty(UpdateProfileDtoIn.builder().displayName("a>b").build(), "displayName"))
                .hasSize(1);
        assertThat(validator.validateProperty(AddressDtoIn.builder().fullName("<img>").build(), "fullName")).hasSize(1);
        assertThat(validator.validateProperty(AddressDtoIn.builder().fullName("José O'Neill & Co").build(), "fullName"))
                .isEmpty();
    }

    @Test
    void plainTextOfANoticeIsNotRenderedAsHtml() throws IOException {
        String template;
        try (InputStream in = getClass().getResourceAsStream("/templates/emails/notification.html")) {
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        // Solo el bloque del cuerpo: el resto de la plantilla depende de fragmentos y del tema.
        String body = template
                .substring(template.indexOf("<div th:style"),
                        template.indexOf("</td></tr>", template.indexOf("<div th:style")))
                .replace("th:style", "data-estilo");
        SpringTemplateEngine motor = new SpringTemplateEngine();
        StringTemplateResolver resolver = new StringTemplateResolver();
        resolver.setTemplateMode(TemplateMode.HTML);
        motor.setTemplateResolver(resolver);
        Context context = new Context();
        context.setVariable("body", ATTACK);

        assertThat(motor.process(body, context)).doesNotContain("<a href").contains("&lt;a href");
    }
}
