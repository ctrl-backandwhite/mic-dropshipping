package com.nx036.dropshipping.messaging.api.dto;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Los formularios públicos (contacto, boletín) entraban como Map crudo, sin validación. Estos casos fijan
 * que ahora un email mal formado, un campo vacío o un cuerpo oversized se rechazan (violación de
 * constraint → 400 vía GlobalExceptionHandler) en vez de procesarse.
 */
class PublicFormValidationTest {

    private static ValidatorFactory factory;
    private static Validator v;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        v = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    @Test
    void validContactHasNoViolations() {
        assertThat(v.validate(new ContactRequest("Ana", "ana@ejemplo.com", "Hola", "un mensaje"))).isEmpty();
    }

    @Test
    void contactRejectsMalformedEmailAndEmptyRequiredFields() {
        assertThat(v.validate(new ContactRequest("", "no-es-un-email", null, ""))).isNotEmpty();
    }

    @Test
    void contactRejectsOversizedMessage() {
        assertThat(v.validate(new ContactRequest("Ana", "ana@ejemplo.com", null, "x".repeat(5001))))
                .anyMatch(c -> c.getPropertyPath().toString().equals("message"));
    }

    @Test
    void newsletterSignupRequiresWellFormedEmail() {
        assertThat(v.validate(new NewsletterRequests.Subscribe("ana@ejemplo.com"))).isEmpty();
        assertThat(v.validate(new NewsletterRequests.Subscribe("malo"))).isNotEmpty();
    }

    @Test
    void newsletterUnsubscribeRequiresToken() {
        assertThat(v.validate(new NewsletterRequests.Unsubscribe("un-token"))).isEmpty();
        assertThat(v.validate(new NewsletterRequests.Unsubscribe(""))).isNotEmpty();
    }
}
