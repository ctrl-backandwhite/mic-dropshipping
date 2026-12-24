package com.nx036.dropshipping.messaging.api.controller;

import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.messaging.infrastructure.campaign.MarketingUnsubscribeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.IContext;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Reglas de la página de baja/alta de los correos de campaña: idioma del texto, adónde lleva el botón
 * y —lo importante— que un token inválido NO confirme una baja que no ha ocurrido.
 *
 * <p>Se comprueban las variables que se le pasan a la plantilla, que es lo que decide el contenido.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov02CampaignUnsubscribeControllerTest {

    private static final String BACKEND = "http://backend:18082";
    private static final String STORE = "http://tienda:3003";
    private static final String TEMPLATE = "pages/unsubscribe-result";

    @Mock
    private MarketingUnsubscribeService unsubscribeService;

    @Mock
    private TemplateEngine templateEngine;

    @InjectMocks
    private CampaignUnsubscribeController controller;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(controller, "backendBaseUrl", BACKEND);
        ReflectionTestUtils.setField(controller, "storefrontBaseUrl", STORE);
        when(templateEngine.process(anyString(), any(IContext.class))).thenReturn("<html>pagina</html>");
    }

    /** Variables con las que se ha pintado la plantilla en la última llamada. */
    private IContext context() {
        ArgumentCaptor<IContext> captor = ArgumentCaptor.forClass(IContext.class);
        verify(templateEngine).process(eq(TEMPLATE), captor.capture());
        return captor.getValue();
    }

    @Test
    void validUnsubscribeShowsSpanishConfirmationWithTheReturnLink() {
        when(unsubscribeService.unsubscribe("tok")).thenReturn(Optional.of(new UserEntity()));

        ResponseEntity<String> reply = controller.unsubscribe("tok", "es");

        assertThat(reply.getStatusCode().value()).isEqualTo(200);
        assertThat(reply.getHeaders().getContentType()).isEqualTo(MediaType.TEXT_HTML);
        assertThat(reply.getBody()).isEqualTo("<html>pagina</html>");
        IContext ctx = context();
        assertThat(ctx.getVariable("title")).isEqualTo("Te has dado de baja");
        assertThat(ctx.getVariable("actionLabel")).isEqualTo("Volver a recibir novedades");
        assertThat(ctx.getVariable("actionUrl").toString())
                .startsWith(BACKEND + "/api/campaigns/resubscribe?lang=es&token=");
    }

    @Test
    void tokenTravelsEncodedInTheReactivationLink() {
        // Un token HMAC en base64 lleva "+" y "/": sin codificar, el "+" llega como espacio al backend
        // y el enlace de "volver a suscribirme" no funcionaría nunca.
        when(unsubscribeService.unsubscribe("a+b/c=")).thenReturn(Optional.of(new UserEntity()));

        controller.unsubscribe("a+b/c=", "es");

        assertThat(context().getVariable("actionUrl").toString()).endsWith("token=a%2Bb%2Fc%3D");
    }

    @Test
    void requestedLanguageIsRespectedInTextAndLink() {
        when(unsubscribeService.unsubscribe("tok")).thenReturn(Optional.of(new UserEntity()));

        controller.unsubscribe("tok", "en");

        IContext ctx = context();
        assertThat(ctx.getVariable("lang")).isEqualTo("en");
        assertThat(ctx.getVariable("title")).isEqualTo("You're unsubscribed");
        assertThat(ctx.getVariable("actionUrl").toString()).contains("lang=en");
    }

    @Test
    void aNullLanguageFallsBackToSpanish() {
        when(unsubscribeService.unsubscribe("tok")).thenReturn(Optional.of(new UserEntity()));

        controller.unsubscribe("tok", null);

        assertThat(context().getVariable("lang")).isEqualTo("es");
    }

    @Test
    void aBlankLanguageFallsBackToSpanish() {
        when(unsubscribeService.unsubscribe("tok")).thenReturn(Optional.of(new UserEntity()));

        controller.unsubscribe("tok", "   ");

        assertThat(context().getVariable("lang")).isEqualTo("es");
    }

    @Test
    void languageIsNormalizedTrimmedAndLowercased() {
        when(unsubscribeService.unsubscribe("tok")).thenReturn(Optional.of(new UserEntity()));

        controller.unsubscribe("tok", "  DE  ");

        IContext ctx = context();
        assertThat(ctx.getVariable("lang")).isEqualTo("de");
        assertThat(ctx.getVariable("title")).isEqualTo("Du bist abgemeldet");
    }

    @Test
    void anUnsupportedLanguageIsShownInSpanish() {
        when(unsubscribeService.unsubscribe("tok")).thenReturn(Optional.of(new UserEntity()));

        controller.unsubscribe("tok", "ru");

        assertThat(context().getVariable("title")).isEqualTo("Te has dado de baja");
    }

    @Test
    void aMaliciousLanguageIsNotReflected_FallsBackToSpanish() {
        // El `lang` llega por querystring y acaba en la página. Si no se cerrara a los 8 idiomas, un
        // valor como `"><script>` podría reflejarse (XSS). Se normaliza a "es" antes de llegar a la vista.
        when(unsubscribeService.unsubscribe("tok")).thenReturn(Optional.of(new UserEntity()));

        controller.unsubscribe("tok", "\"><script>alert(1)</script>");

        assertThat(context().getVariable("lang")).isEqualTo("es");
    }

    @Test
    void anInvalidTokenDoesNotConfirmAnUnsubscribeThatDidNotHappen() {
        // Si dijera "te has dado de baja", el usuario creería estar fuera y seguiría recibiendo correos.
        when(unsubscribeService.unsubscribe("falso")).thenReturn(Optional.empty());

        ResponseEntity<String> reply = controller.unsubscribe("falso", "es");

        assertThat(reply.getStatusCode().value()).isEqualTo(200);
        IContext ctx = context();
        assertThat(ctx.getVariable("title")).isEqualTo("Enlace no válido");
        assertThat(ctx.getVariable("actionUrl")).isEqualTo(STORE);
    }

    @Test
    void validReactivationLeadsBackToTheStore() {
        when(unsubscribeService.resubscribe("tok")).thenReturn(Optional.of(new UserEntity()));

        controller.resubscribe("tok", "es");

        IContext ctx = context();
        assertThat(ctx.getVariable("title")).isEqualTo("Suscripción reactivada");
        assertThat(ctx.getVariable("actionLabel")).isEqualTo("Ir a NX036");
        assertThat(ctx.getVariable("actionUrl")).isEqualTo(STORE);
    }

    @Test
    void reactivationWithInvalidTokenShowsTheExpiredLinkPage() {
        when(unsubscribeService.resubscribe("falso")).thenReturn(Optional.empty());

        controller.resubscribe("falso", "pt");

        assertThat(context().getVariable("title")).isEqualTo("Ligação inválida");
    }
}
