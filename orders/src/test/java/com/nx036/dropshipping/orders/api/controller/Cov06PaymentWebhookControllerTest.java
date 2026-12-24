package com.nx036.dropshipping.orders.api.controller;

import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.orders.application.usecase.PaymentUseCase;
import com.nx036.dropshipping.orders.infrastructure.integration.payment.PayPalGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Seguridad de transporte de los webhooks de cobro. Aquí se decide si un mensaje que dice "este pedido
 * está pagado" viene de verdad de la pasarela: si estas reglas fallan, cualquiera puede marcar pedidos
 * como pagados sin pagar.
 */
@ExtendWith(MockitoExtension.class)
class Cov06PaymentWebhookControllerTest {

    private static final String SECRET = "whsec_secreto_de_pruebas";

    @Mock
    PaymentUseCase paymentUseCase;
    @Mock
    OpsAlertService opsAlertService;
    @Mock
    PayPalGateway payPalGateway;

    @InjectMocks
    PaymentWebhookController controller;

    @BeforeEach
    void configureSecrets() {
        // Los secretos llegan por @Value; en un test unitario hay que ponerlos a mano.
        ReflectionTestUtils.setField(controller, "stripeWebhookSecret", SECRET);
        ReflectionTestUtils.setField(controller, "coinbaseWebhookSecret", SECRET);
    }

    /* ------------------------------ Stripe ------------------------------ */

    /**
     * Sin secreto configurado el evento no se puede verificar, pero contestar 2xx sería peor que el
     * fallo: Stripe lo daría por entregado y dejaría de reintentar, y esos cobros con tarjeta se
     * quedarían sin confirmar para siempre. Con 5xx los reintenta durante días y además se avisa al
     * responsable.
     */
    @Test
    void stripeWithoutSecretReturns503AndAlertsOperations() {
        ReflectionTestUtils.setField(controller, "stripeWebhookSecret", "");

        ResponseEntity<String> resp = controller.stripe("{\"type\":\"x\"}", "firma");

        assertThat(resp.getStatusCode().value()).isEqualTo(503);
        verify(opsAlertService).paymentFailed(eq("stripe"), anyString(), any(), anyString());
        verifyNoInteractions(paymentUseCase);
    }

    @Test
    void stripeWithInvalidSignatureDoesNotProcessTheEvent() {
        ResponseEntity<String> resp = controller.stripe("{\"type\":\"checkout.session.completed\"}", "t=1,v1=deadbeef");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(resp.getBody()).isEqualTo("bad signature");
        verifyNoInteractions(paymentUseCase);
    }

    @Test
    void stripeWithoutSignatureHeaderRejectsWith400Not500() {
        // Un webhook falso SIN cabecera de firma: constructEvent(payload, null, ...) lanza
        // IllegalArgumentException, no SignatureVerificationException, así que sin el guardón salía 500.
        // Un 500 por entrada inválida es ruido y una pista para quien sondea; se rechaza con 400.
        ResponseEntity<String> resp = controller.stripe("{\"type\":\"checkout.session.completed\"}", null);

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(resp.getBody()).isEqualTo("bad signature");
        verifyNoInteractions(paymentUseCase);
    }

    @Test
    void stripeWithValidSignatureDelegatesTheEventToTheUseCase() {
        String payload = "{\"type\":\"checkout.session.completed\"}";
        when(paymentUseCase.handleStripeEvent("checkout.session.completed", payload)).thenReturn("ok");

        ResponseEntity<String> resp = controller.stripe(payload, signedStripeHeader(payload));

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody()).isEqualTo("ok");
    }

    /* ------------------------------ PayPal ------------------------------ */

    /** Si PayPal no reconoce el aviso, no se procesa: cualquiera podría marcar pedidos como pagados. */
    @Test
    void paypalNotRecognizingTheNotificationDoesNotReachTheUseCase() {
        when(payPalGateway.isGenuineNotice(anyString(), anyMap())).thenReturn(false);

        ResponseEntity<String> resp = controller.paypal("{}", "f", "a", "c", "i", "h");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(paymentUseCase);
    }

    /** Las cinco cabeceras de PayPal llegan con el nombre que pide su API de verificación. */
    @Test
    void authenticPaypalDelegatesToTheUseCaseWithTheFiveHeaders() {
        String payload = "{\"event_type\":\"PAYMENT.CAPTURE.COMPLETED\"}";
        when(payPalGateway.isGenuineNotice(payload,
                Map.of("transmission_sig", "firma", "auth_algo", "SHA256withRSA", "cert_url",
                        "https://api.paypal.com/cert", "transmission_id", "id-1", "transmission_time", "hoy")))
                .thenReturn(true);
        when(paymentUseCase.handlePayPalEvent(payload)).thenReturn("ok");

        ResponseEntity<String> resp = controller.paypal(payload, "firma", "SHA256withRSA",
                "https://api.paypal.com/cert", "id-1", "hoy");

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody()).isEqualTo("ok");
    }

    /* ------------------------------ HMAC (Coinbase) ------------------------------ */

    /** Sin secreto configurado NO se acepta ningún aviso, ni aunque traiga firma. */
    @Test
    void coinbaseWithoutSecretRejects() {
        ReflectionTestUtils.setField(controller, "coinbaseWebhookSecret", "");

        assertThat(controller.coinbase("{}", hmacHex("{}")).getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(paymentUseCase);
    }

    @Test
    void coinbaseWithoutSignatureRejects() {
        assertThat(controller.coinbase("{}", null).getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(paymentUseCase);
    }

    /** Una firma que ni siquiera es hexadecimal es un aviso a rechazar, no un 500 del servidor. */
    @Test
    void coinbaseWithNonHexSignatureRejectsWithoutCrashing() {
        assertThat(controller.coinbase("{}", "no-es-hexadecimal").getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(paymentUseCase);
    }

    /** La firma se compara en bytes: mayúsculas/minúsculas y espacios sobrantes no invalidan un envío legítimo. */
    @Test
    void theHexSignatureIsAcceptedInUppercaseAndWithSpaces() {
        String payload = "{\"event\":\"charge:confirmed\"}";
        when(paymentUseCase.handleCoinbaseEvent(payload)).thenReturn("ok");

        ResponseEntity<String> resp = controller.coinbase(payload,
                "  " + hmacHex(payload).toUpperCase(Locale.ROOT) + "  ");

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void coinbaseWithInvalidSignatureRejects() {
        ResponseEntity<String> resp = controller.coinbase("{}", hmacHex("otra cosa"));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(paymentUseCase);
    }

    /* ------------------------------ helpers ------------------------------ */

    /** HMAC-SHA256 hexadecimal del contenido con el secreto configurado (lo que manda la pasarela). */
    private static String hmacHex(String payload) {
        return HexFormat.of().formatHex(hmac(payload.getBytes(StandardCharsets.UTF_8)));
    }

    /** Cabecera {@code Stripe-Signature} bien formada: {@code t=<epoch>,v1=<hmac(t.payload)>}. */
    private static String signedStripeHeader(String payload) {
        long ts = Instant.now().getEpochSecond();
        String signed = ts + "." + payload;
        return "t=" + ts + ",v1=" + HexFormat.of().formatHex(hmac(signed.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] hmac(byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
