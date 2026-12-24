package com.nx036.dropshipping.fulfillment.application;

import com.nx036.dropshipping.fulfillment.application.service.PackOrderAlertService;
import com.nx036.dropshipping.fulfillment.application.service.SupplierPurchaseService;
import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService;
import com.nx036.dropshipping.fulfillment.domain.enums.PackOrderRegistrationStatus;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PackOrderAlertServiceTest {

    private static final UUID ORDER_ID = UUID.randomUUID();

    @Mock
    YunfulfillmentPackOrderService registrations;
    @Mock
    SupplierPurchaseService purchases;
    @Mock
    OrderRepository orderRepository;
    @Mock
    UserRepository userRepository;
    @Mock
    EmailQueueService emailQueue;

    PackOrderAlertService service;

    @BeforeEach
    void setUp() {
        service = new PackOrderAlertService(registrations, purchases, orderRepository, userRepository, emailQueue);
        lenient().when(registrations.overduePending()).thenReturn(List.of());
        lenient().when(registrations.failed()).thenReturn(List.of());
        lenient().when(registrations.withWarehouseIncident()).thenReturn(List.of());
        lenient().when(registrations.withoutWarehouseReply()).thenReturn(List.of());
        lenient().when(purchases.atRiskOfDestruction()).thenReturn(List.of());
        lenient().when(registrations.pendingAlertDays()).thenReturn(3);
        lenient().when(orderRepository.findById(ORDER_ID))
                .thenReturn(Optional.of(Order.builder().id(ORDER_ID).orderNumber("NX-<1>").build()));
    }

    private static User user(UserRole role, String email) {
        return User.builder().id(UUID.randomUUID()).role(role).email(email).build();
    }

    private static PackOrderRegistrationEntity pending() {
        return PackOrderRegistrationEntity.builder().orderId(ORDER_ID).status(PackOrderRegistrationStatus.PENDING)
                .ytNumber("YT1").pendingSince(Instant.now().minus(Duration.ofDays(5))).build();
    }

    @Test
    void nothingToReport_sendsNoEmail() {
        // Qué se rompería: un correo diario vacío enseña a los administradores a ignorarlo, justo el día
        // que sí hay un bulto a punto de destruirse.
        assertThat(service.sendDailySummary()).isZero();

        verify(emailQueue, never()).enqueue(anyString(), anyString(), anyString(), any());
        verify(userRepository, never()).findAll();
    }

    @Test
    void anOverduePendingSends_oneEmailToEachAdminAndNoneToOtherRoles() {
        when(registrations.overduePending()).thenReturn(List.of(pending()));
        when(registrations.daysPending(any())).thenReturn(5);
        when(userRepository.findAll())
                .thenReturn(List.of(user(UserRole.ADMIN, "a@x.com"), user(UserRole.ADMIN, "b@x.com"),
                        user(UserRole.ADMIN, " "), user(UserRole.ADMIN, null), user(UserRole.USER, "c@x.com")));

        assertThat(service.sendDailySummary()).isEqualTo(2);

        verify(emailQueue).enqueue(eq("a@x.com"), anyString(), eq("emails/notification"), any());
        verify(emailQueue).enqueue(eq("b@x.com"), anyString(), eq("emails/notification"), any());
        verify(emailQueue, never()).enqueue(eq("c@x.com"), anyString(), anyString(), any());
    }

    @Test
    void emailSummarisesTheThreeSectionsAndEscapesHtml() {
        SupplierPurchaseEntity atRisk = SupplierPurchaseEntity.builder().orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.AT_WAREHOUSE).domesticTracking("SF1")
                .receivedAt(Instant.now().minus(Duration.ofDays(22))).build();
        PackOrderRegistrationEntity failed = PackOrderRegistrationEntity.builder().orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.FAILED).ytNumber("YT2").lastError("<script>x</script>").build();
        when(registrations.overduePending()).thenReturn(List.of(pending()));
        when(registrations.daysPending(any())).thenReturn(5);
        when(registrations.failed()).thenReturn(List.of(failed));
        when(purchases.atRiskOfDestruction()).thenReturn(List.of(atRisk));
        when(userRepository.findAll()).thenReturn(List.of(user(UserRole.ADMIN, "a@x.com")));

        service.sendDailySummary();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("a@x.com"), eq("Almacén de Yunfulfillment: 3 aviso(s) por revisar"),
                eq("emails/notification"), vars.capture());
        String body = (String) vars.getValue().get("bodyHtml");
        assertThat(body).contains("más de 3 días").contains("Envíos fallidos").contains("20 días o más")
                .contains("5 días pendiente").contains("22 días en el almacén");
        // El texto del usuario/almacén no puede inyectar HTML en el correo.
        assertThat(body).doesNotContain("<script>").contains("&lt;script&gt;").contains("NX-&lt;1&gt;");
        assertThat(vars.getValue().get("details")).isEqualTo(List.of(List.of("Pendientes de enviar", "1"),
                List.of("Envíos fallidos", "1"), List.of("Bultos en riesgo de destrucción", "1"),
                List.of("Incidencias en el almacén", "0"), List.of("Sin respuesta del almacén", "0")));
    }

    @Test
    void anOrderWithSeveralWaybillsShowsThemAll() {
        // Qué se rompería: el aviso decía «YT1» de una orden que lleva tres guías, y el admin buscaba el resto.
        PackOrderRegistrationEntity failed = PackOrderRegistrationEntity.builder().orderId(ORDER_ID).dispatchGroup(2)
                .status(PackOrderRegistrationStatus.FAILED).ytNumber("YT1,YT2,YT3").lastError("rechazada").build();
        when(registrations.failed()).thenReturn(List.of(failed));
        when(userRepository.findAll()).thenReturn(List.of(user(UserRole.ADMIN, "a@x.com")));

        service.sendDailySummary();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("a@x.com"), anyString(), eq("emails/notification"), vars.capture());
        assertThat((String) vars.getValue().get("bodyHtml")).contains("YT1, YT2, YT3");
    }

    @Test
    void withManyLinesItIsTruncatedAndSaysHowManyAreLeft() {
        List<PackOrderRegistrationEntity> many = java.util.stream.IntStream.range(0, 20).mapToObj(i -> pending())
                .toList();
        when(registrations.overduePending()).thenReturn(many);
        when(registrations.daysPending(any())).thenReturn(5);
        when(userRepository.findAll()).thenReturn(List.of(user(UserRole.ADMIN, "a@x.com")));

        service.sendDailySummary();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("a@x.com"), anyString(), anyString(), vars.capture());
        assertThat((String) vars.getValue().get("bodyHtml")).contains("… y 5 más");
    }

    @Test
    void withoutAdminsNothingIsQueued() {
        when(registrations.overduePending()).thenReturn(List.of(pending()));
        when(registrations.daysPending(any())).thenReturn(5);
        when(userRepository.findAll()).thenReturn(List.of(user(UserRole.USER, "c@x.com")));

        assertThat(service.sendDailySummary()).isZero();
    }

    @Test
    void warehouseIncidentAndUnansweredOrderAreReportedEvenWithNothingElse() {
        // Qué se rompería: una incidencia abierta o un almacén mudo desde ayer pasarían inadvertidos hasta que
        // el bulto cumpliera los 30 días y se destruyera sin compensación.
        PackOrderRegistrationEntity incident = PackOrderRegistrationEntity.builder().orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.REGISTERED).ytNumber("YT3").exceptionInfo("Bulto <roto>").build();
        PackOrderRegistrationEntity silent = PackOrderRegistrationEntity.builder().orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.REGISTERED).ytNumber("YT4")
                .checkFailingSince(Instant.now().minus(Duration.ofHours(9))).build();
        when(registrations.withWarehouseIncident()).thenReturn(List.of(incident));
        when(registrations.withoutWarehouseReply()).thenReturn(List.of(silent));
        when(userRepository.findAll()).thenReturn(List.of(user(UserRole.ADMIN, "a@x.com")));

        assertThat(service.sendDailySummary()).isEqualTo(1);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("a@x.com"), eq("Almacén de Yunfulfillment: 2 aviso(s) por revisar"),
                eq("emails/notification"), vars.capture());
        String body = (String) vars.getValue().get("bodyHtml");
        assertThat(body).contains("Incidencias en el almacén").contains("Bulto &lt;roto&gt;")
                .contains("El almacén no responde").contains("9 h sin respuesta");
    }
}
