package com.nexaplatform.dropshipping.api.controller;

import com.nexaplatform.dropshipping.infrastructure.integration.payment.PaymentMethodAvailability;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Métodos de pago que el checkout puede ofrecer ahora mismo. Público: solo dice sí/no por método. */
@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentMethodsController {

    private final PaymentMethodAvailability availability;

    @Operation(summary = "Métodos de pago disponibles (card, paypal, wallet)")
    @GetMapping("/methods")
    public PaymentMethodAvailability.Methods methods() {
        return availability.current();
    }
}
