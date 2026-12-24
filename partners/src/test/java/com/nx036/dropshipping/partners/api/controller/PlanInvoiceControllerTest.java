package com.nx036.dropshipping.partners.api.controller;

import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.partners.application.usecase.CustomerSubscriptionUseCase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Factura de un plan en PDF")
class PlanInvoiceControllerTest {

    private final CustomerSubscriptionUseCase subscriptions = mock(CustomerSubscriptionUseCase.class);
    private final UserRepository users = mock(UserRepository.class);
    private final PlanInvoiceController controller = new PlanInvoiceController(subscriptions, users);
    private final UUID userId = UUID.randomUUID();
    private final Authentication auth = new UsernamePasswordAuthenticationToken(userId.toString(), null, List.of());

    @Test
    @DisplayName("sale en el idioma de la persona y con el número de factura como nombre de fichero")
    void aPlanInvoiceIsServedWithItsNumberAsFileName() throws Exception {
        when(users.getById(userId)).thenReturn(User.builder().id(userId).language("it").build());
        when(subscriptions.renderInvoicePdf(userId, "IN-42", "it")).thenReturn("%PDF".getBytes());

        ResponseEntity<byte[]> response = controller.myPlanInvoice(auth, "IN-42", null);

        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("inline; filename=\"factura-IN-42.pdf\"");
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
        assertThat(response.getBody()).isNotEmpty();
    }

    @Test
    @DisplayName("manda el idioma pedido y, sin idioma conocido, español")
    void requestedLanguageWinsAndSpanishIsTheFallback() throws Exception {
        controller.myPlanInvoice(auth, "IN-1", "fr");
        controller.myPlanInvoice(auth, "IN-2", " ");

        verify(subscriptions).renderInvoicePdf(userId, "IN-1", "fr");
        verify(subscriptions).renderInvoicePdf(userId, "IN-2", "es");
    }
}
