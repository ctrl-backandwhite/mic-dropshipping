package com.nx036.dropshipping.partners.api.controller;

import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.partners.application.usecase.CustomerSubscriptionUseCase;
import com.stripe.exception.StripeException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Descarga de la factura de un plan de pago en PDF, con el mismo diseño que la de un pedido. */
@Tag(name = "Invoices", description = "Factura del pedido en PDF")
@RestController
@RequiredArgsConstructor
public class PlanInvoiceController {

    private final CustomerSubscriptionUseCase subscriptions;
    private final UserRepository userRepository;

    @Operation(summary = "Descargar la factura (PDF) de un plan del usuario autenticado (mismo diseño que pedidos)")
    @GetMapping("/api/me/billing/invoices/{number}/invoice.pdf")
    public ResponseEntity<byte[]> myPlanInvoice(Authentication auth, @PathVariable String number,
            @RequestParam(required = false) String lang) throws StripeException {
        UUID userId = UUID.fromString(auth.getName());
        String resolved = resolveLang(lang, userId);
        byte[] bytes = subscriptions.renderInvoicePdf(userId, number, resolved);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"factura-" + number + ".pdf\"").body(bytes);
    }

    /** El idioma pedido, el de la persona o, si no consta, español. */
    private String resolveLang(String lang, UUID userId) {
        if (lang != null && !lang.isBlank()) {
            return lang;
        }
        User user = userRepository.getById(userId);
        String own = user == null ? null : user.getLanguage();
        return own == null || own.isBlank() ? "es" : own;
    }
}
