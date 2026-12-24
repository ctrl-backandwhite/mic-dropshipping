package com.nx036.dropshipping.orders.infrastructure.integration.stripe;

import com.stripe.Stripe;
import com.stripe.model.Customer;
import com.stripe.model.Invoice;
import com.stripe.model.InvoiceCollection;
import com.stripe.model.InvoiceLineItem;
import com.stripe.model.InvoiceLineItemCollection;
import com.stripe.model.PaymentMethod;
import com.stripe.model.PaymentMethodCollection;
import com.stripe.model.Subscription;
import com.stripe.model.SubscriptionItem;
import com.stripe.model.SubscriptionItemCollection;
import com.stripe.model.checkout.Session;
import com.stripe.param.CustomerUpdateParams;
import com.stripe.param.InvoiceListParams;
import com.stripe.param.PaymentMethodListParams;
import com.stripe.param.SubscriptionUpdateParams;
import com.stripe.param.checkout.SessionCreateParams;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Segunda tanda de {@link StripeService}: interruptor de configuración, checkout alojado, gestión de
 * la tarjeta guardada y ciclo de vida de la suscripción (cambio de plan y cancelación).
 *
 * <p>Todo el SDK es estático, así que cada test intercepta la clase concreta con {@link MockedStatic}.
 */
class Cov02StripeServiceTest {

    private static final String PLATFORM_ID = "nx036-dropshipping";
    private static final String PLATFORM_ENV = "test";

    private StripeService service;
    private String previousApiKey;

    @BeforeEach
    void setUp() {
        previousApiKey = Stripe.apiKey;
        service = new StripeService();
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "secretKey", "sk_test_123");
        ReflectionTestUtils.setField(service, "publishableKey", "pk_test_123");
        ReflectionTestUtils.setField(service, "webhookSecret", "whsec_1");
        ReflectionTestUtils.setField(service, "platformId", PLATFORM_ID);
        ReflectionTestUtils.setField(service, "platformEnv", PLATFORM_ENV);
    }

    @AfterEach
    void tearDown() {
        // Stripe.apiKey es global del SDK: se restaura para no contaminar al resto de la suite.
        Stripe.apiKey = previousApiKey;
    }

    /* ============ interruptor de configuración ============ */

    @Test
    void withoutASecretKeyStripeIsDisabledEvenIfEnabled() {
        // Un despliegue con la variable a medias no debe intentar cobrar contra Stripe.
        ReflectionTestUtils.setField(service, "secretKey", "   ");

        service.init();

        assertThat(service.isEnabled()).isFalse();
    }

    @Test
    void withASecretKeyTheSdkIsConfiguredAndEnabled() {
        service.init();

        assertThat(service.isEnabled()).isTrue();
        assertThat(Stripe.apiKey).isEqualTo("sk_test_123");
    }

    @Test
    void thePublicKeyIsNeverNullForTheFrontend() {
        assertThat(service.publishableKey()).isEqualTo("pk_test_123");

        ReflectionTestUtils.setField(service, "publishableKey", null);
        assertThat(service.publishableKey()).isEmpty();
    }

    @Test
    void theWebhookIsOnlyConsideredConfiguredWithASecret() {
        assertThat(service.webhookConfigured()).isTrue();

        ReflectionTestUtils.setField(service, "webhookSecret", "  ");
        assertThat(service.webhookConfigured()).isFalse();
    }

    /* ============ checkout alojado ============ */

    @Test
    void hostedCheckoutMarksTheChargeAsPlanAndReturnsTheSessionId() throws Exception {
        Session sesion = mock(Session.class);
        ArgumentCaptor<SessionCreateParams> captor = ArgumentCaptor.forClass(SessionCreateParams.class);
        try (MockedStatic<Session> s = mockStatic(Session.class)) {
            s.when(() -> Session.create(any(SessionCreateParams.class))).thenReturn(sesion);

            Session result = service.createCheckoutSession("cliente@nx.com", "price_1", "https://nx036.com/ok",
                    "https://nx036.com/ko");

            assertThat(result).isSameAs(sesion);
            s.verify(() -> Session.create(captor.capture()));
            Map<String, Object> raw = captor.getValue().toMap();
            assertThat(raw).containsEntry("mode", "subscription").containsEntry("customer_email", "cliente@nx.com")
                    .containsEntry("cancel_url", "https://nx036.com/ko");
            // Sin el marcador de sesión la vuelta del pago no podría confirmarse contra Stripe.
            assertThat(raw.get("success_url")).asString().endsWith("?session_id={CHECKOUT_SESSION_ID}");
            @SuppressWarnings("unchecked")
            Map<String, Object> md = (Map<String, Object>) raw.get("metadata");
            // El dashboard separa el ingreso de PLANES del de productos por este metadato.
            assertThat(md).containsEntry("purpose", "subscription").containsEntry("platform", PLATFORM_ID);
        }
    }

    /* ============ tarjeta guardada ============ */

    @Test
    void settingTheDefaultCardWritesItToTheInvoiceSettings() throws Exception {
        Customer client = mock(Customer.class);
        ArgumentCaptor<CustomerUpdateParams> captor = ArgumentCaptor.forClass(CustomerUpdateParams.class);
        try (MockedStatic<Customer> c = mockStatic(Customer.class)) {
            c.when(() -> Customer.retrieve("cus_1")).thenReturn(client);

            service.setDefaultPaymentMethod("cus_1", "pm_9");

            verify(client).update(captor.capture());
            @SuppressWarnings("unchecked")
            Map<String, Object> settings = (Map<String, Object>) captor.getValue().toMap().get("invoice_settings");
            assertThat(settings).containsEntry("default_payment_method", "pm_9");
        }
    }

    @Test
    void unlinkingACardDetachesItFromTheCustomer() throws Exception {
        PaymentMethod card = mock(PaymentMethod.class);
        try (MockedStatic<PaymentMethod> pm = mockStatic(PaymentMethod.class)) {
            pm.when(() -> PaymentMethod.retrieve("pm_9")).thenReturn(card);

            service.detachPaymentMethod("pm_9");

            verify(card).detach();
        }
    }

    @Test
    void withoutInvoiceSettingsThereIsNoDefaultCard() throws Exception {
        Customer client = mock(Customer.class);
        when(client.getInvoiceSettings()).thenReturn(null);
        try (MockedStatic<Customer> c = mockStatic(Customer.class)) {
            c.when(() -> Customer.retrieve("cus_1")).thenReturn(client);

            assertThat(service.defaultPaymentMethodId("cus_1")).isNull();
        }
    }

    @Test
    void ifThereIsADefaultCardItIsTheOneCharged() throws Exception {
        Customer client = mock(Customer.class);
        Customer.InvoiceSettings settings = new Customer.InvoiceSettings();
        settings.setDefaultPaymentMethod("pm_default");
        when(client.getInvoiceSettings()).thenReturn(settings);
        try (MockedStatic<Customer> c = mockStatic(Customer.class)) {
            c.when(() -> Customer.retrieve("cus_1")).thenReturn(client);

            assertThat(service.defaultOrFirstCardId("cus_1")).isEqualTo("pm_default");
        }
    }

    @Test
    void withoutADefaultCardTheFirstSavedOneIsCharged() throws Exception {
        // El usuario guardó tarjeta pero nunca marcó cuál es la principal: la suscripción no puede
        // quedarse sin medio de cobro por ese detalle.
        Customer client = mock(Customer.class);
        Customer.InvoiceSettings settings = new Customer.InvoiceSettings();
        settings.setDefaultPaymentMethod("   ");
        when(client.getInvoiceSettings()).thenReturn(settings);
        PaymentMethod first = mock(PaymentMethod.class);
        when(first.getId()).thenReturn("pm_primera");
        PaymentMethodCollection collection = mock(PaymentMethodCollection.class);
        when(collection.getData()).thenReturn(List.of(first));
        try (MockedStatic<Customer> c = mockStatic(Customer.class);
                MockedStatic<PaymentMethod> pm = mockStatic(PaymentMethod.class)) {
            c.when(() -> Customer.retrieve("cus_1")).thenReturn(client);
            pm.when(() -> PaymentMethod.list(any(PaymentMethodListParams.class))).thenReturn(collection);

            assertThat(service.defaultOrFirstCardId("cus_1")).isEqualTo("pm_primera");
        }
    }

    @Test
    void withNoSavedCardThereIsNoPaymentMethod() throws Exception {
        Customer client = mock(Customer.class);
        when(client.getInvoiceSettings()).thenReturn(null);
        PaymentMethodCollection empty = mock(PaymentMethodCollection.class);
        when(empty.getData()).thenReturn(List.of());
        try (MockedStatic<Customer> c = mockStatic(Customer.class);
                MockedStatic<PaymentMethod> pm = mockStatic(PaymentMethod.class)) {
            c.when(() -> Customer.retrieve("cus_1")).thenReturn(client);
            pm.when(() -> PaymentMethod.list(any(PaymentMethodListParams.class))).thenReturn(empty);

            assertThat(service.defaultOrFirstCardId("cus_1")).isNull();
        }
    }

    /* ============ ciclo de vida de la suscripción ============ */

    @Test
    void changingPlanReplacesTheExistingItemWithProration() throws Exception {
        // Añadir una línea nueva en vez de reemplazar la actual cobraría los dos planes a la vez.
        SubscriptionItem linea = mock(SubscriptionItem.class);
        when(linea.getId()).thenReturn("si_1");
        SubscriptionItemCollection lineas = mock(SubscriptionItemCollection.class);
        when(lineas.getData()).thenReturn(List.of(linea));
        Subscription actual = mock(Subscription.class);
        when(actual.getItems()).thenReturn(lineas);
        Subscription updated = mock(Subscription.class);
        when(updated.getId()).thenReturn("sub_1");
        when(updated.getStatus()).thenReturn("active");
        when(actual.update(any(SubscriptionUpdateParams.class))).thenReturn(updated);
        ArgumentCaptor<SubscriptionUpdateParams> captor = ArgumentCaptor.forClass(SubscriptionUpdateParams.class);
        try (MockedStatic<Subscription> s = mockStatic(Subscription.class)) {
            s.when(() -> Subscription.retrieve("sub_1")).thenReturn(actual);

            StripeService.SubResult result = service.changeSubscriptionPrice("sub_1", "price_2", "PRO",
                    SubscriptionUpdateParams.ProrationBehavior.ALWAYS_INVOICE);

            assertThat(result.id()).isEqualTo("sub_1");
            assertThat(result.status()).isEqualTo("active");
            verify(actual).update(captor.capture());
            Map<String, Object> raw = captor.getValue().toMap();
            assertThat(raw).containsEntry("proration_behavior", "always_invoice");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> items = (List<Map<String, Object>>) raw.get("items");
            assertThat(items).hasSize(1);
            assertThat(items.get(0)).containsEntry("id", "si_1").containsEntry("price", "price_2");
        }
    }

    @Test
    void cancellingAtPeriodEndDoesNotCutTheAlreadyPaidService() throws Exception {
        Subscription actual = mock(Subscription.class);
        Subscription updated = mock(Subscription.class);
        when(updated.getId()).thenReturn("sub_1");
        when(updated.getStatus()).thenReturn("active");
        when(actual.update(any(SubscriptionUpdateParams.class))).thenReturn(updated);
        ArgumentCaptor<SubscriptionUpdateParams> captor = ArgumentCaptor.forClass(SubscriptionUpdateParams.class);
        try (MockedStatic<Subscription> s = mockStatic(Subscription.class)) {
            s.when(() -> Subscription.retrieve("sub_1")).thenReturn(actual);

            StripeService.SubResult result = service.cancelSubscription("sub_1", true);

            assertThat(result.status()).isEqualTo("active");
            verify(actual).update(captor.capture());
            assertThat(captor.getValue().toMap()).containsEntry("cancel_at_period_end", Boolean.TRUE);
            verify(actual, never()).cancel();
        }
    }

    @Test
    void cancellingImmediatelyEndsTheSubscriptionAtOnce() throws Exception {
        Subscription actual = mock(Subscription.class);
        Subscription cancelled = mock(Subscription.class);
        when(cancelled.getId()).thenReturn("sub_1");
        when(cancelled.getStatus()).thenReturn("canceled");
        when(actual.cancel()).thenReturn(cancelled);
        try (MockedStatic<Subscription> s = mockStatic(Subscription.class)) {
            s.when(() -> Subscription.retrieve("sub_1")).thenReturn(actual);

            StripeService.SubResult result = service.cancelSubscription("sub_1", false);

            assertThat(result.status()).isEqualTo("canceled");
            verify(actual).cancel();
        }
    }

    /* ============ facturas ============ */

    @Test
    void theInvoiceTakesDescriptionAndPeriodFromItsFirstLine() throws Exception {
        InvoiceLineItem.Period period = new InvoiceLineItem.Period();
        period.setStart(1000L);
        period.setEnd(2000L);
        InvoiceLineItem linea = mock(InvoiceLineItem.class);
        when(linea.getDescription()).thenReturn("Plan PRO — MONTHLY");
        when(linea.getPeriod()).thenReturn(period);
        InvoiceLineItemCollection lineas = mock(InvoiceLineItemCollection.class);
        when(lineas.getData()).thenReturn(List.of(linea));
        Invoice invoice = mock(Invoice.class);
        when(invoice.getLines()).thenReturn(lineas);
        when(invoice.getSubtotal()).thenReturn(2000L);
        when(invoice.getTax()).thenReturn(420L);
        when(invoice.getCustomerName()).thenReturn("Ana");
        when(invoice.getCustomerEmail()).thenReturn("ana@nx.com");
        InvoiceCollection collection = mock(InvoiceCollection.class);
        when(collection.getData()).thenReturn(List.of(invoice));
        try (MockedStatic<Invoice> inv = mockStatic(Invoice.class)) {
            inv.when(() -> Invoice.list(any(InvoiceListParams.class))).thenReturn(collection);

            StripeService.InvoiceInfo info = service.listInvoices("cus_1", 5).get(0);

            assertThat(info.lineDescription()).isEqualTo("Plan PRO — MONTHLY");
            assertThat(info.periodStart()).isEqualTo(1000L);
            assertThat(info.periodEnd()).isEqualTo(2000L);
            assertThat(info.subtotal()).isEqualTo(2000L);
            assertThat(info.tax()).isEqualTo(420L);
            assertThat(info.customerName()).isEqualTo("Ana");
            assertThat(info.customerEmail()).isEqualTo("ana@nx.com");
        }
    }

    @Test
    void anInvoiceWithoutLinesOrAmountsDoesNotBreakTheHistory() throws Exception {
        // Las facturas de importe 0 (prueba gratuita) llegan con subtotal/impuesto nulos.
        Invoice invoice = mock(Invoice.class);
        when(invoice.getLines()).thenReturn(null);
        when(invoice.getSubtotal()).thenReturn(null);
        when(invoice.getTax()).thenReturn(null);
        InvoiceCollection collection = mock(InvoiceCollection.class);
        when(collection.getData()).thenReturn(List.of(invoice));
        try (MockedStatic<Invoice> inv = mockStatic(Invoice.class)) {
            inv.when(() -> Invoice.list(any(InvoiceListParams.class))).thenReturn(collection);

            List<StripeService.InvoiceInfo> infos = service.listInvoices("cus_1", 5);

            assertThat(infos).hasSize(1);
            assertThat(infos.get(0).subtotal()).isZero();
            assertThat(infos.get(0).tax()).isZero();
            assertThat(infos.get(0).lineDescription()).isNull();
            assertThat(infos.get(0).periodStart()).isNull();
        }
    }

    @Test
    void theInvoiceLimitNeverDropsBelowOne() throws Exception {
        // Pedir "0 facturas" a Stripe es un error de parámetro: se sube a 1 antes de llamar.
        InvoiceCollection collection = mock(InvoiceCollection.class);
        when(collection.getData()).thenReturn(List.of());
        ArgumentCaptor<InvoiceListParams> captor = ArgumentCaptor.forClass(InvoiceListParams.class);
        try (MockedStatic<Invoice> inv = mockStatic(Invoice.class)) {
            inv.when(() -> Invoice.list(any(InvoiceListParams.class))).thenReturn(collection);

            service.listInvoices("cus_1", 0);

            inv.verify(() -> Invoice.list(captor.capture()));
            assertThat(captor.getValue().toMap()).containsEntry("limit", 1L);
        }
    }
}
