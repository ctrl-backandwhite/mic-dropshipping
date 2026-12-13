package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.PackOrderAlertService;
import com.nexaplatform.dropshipping.application.service.SupplierPurchaseService;
import com.nexaplatform.dropshipping.application.service.YunfulfillmentPackOrderService;
import com.nexaplatform.dropshipping.domain.enums.PackOrderRegistrationStatus;
import com.nexaplatform.dropshipping.domain.enums.SupplierPurchaseStatus;
import com.nexaplatform.dropshipping.domain.enums.UserRole;
import com.nexaplatform.dropshipping.domain.model.Order;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.domain.repository.OrderRepository;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.email.EmailQueueService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity;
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
        lenient().when(registrations.conIncidenciaEnElAlmacen()).thenReturn(List.of());
        lenient().when(registrations.sinRespuestaDelAlmacen()).thenReturn(List.of());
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
    void sinNadaQueAvisarNoSeManda_ningunCorreo() {
        // Qué se rompería: un correo diario vacío enseña a los administradores a ignorarlo, justo el día
        // que sí hay un bulto a punto de destruirse.
        assertThat(service.sendDailySummary()).isZero();

        verify(emailQueue, never()).enqueue(anyString(), anyString(), anyString(), any());
        verify(userRepository, never()).findAll();
    }

    @Test
    void unPendienteVencidoManda_UnCorreoACadaAdminYNingunoAOtrosRoles() {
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
    void elCorreoResumeLosTresApartadosYEscapaElHtml() {
        SupplierPurchaseEntity enRiesgo = SupplierPurchaseEntity.builder().orderId(ORDER_ID)
                .status(SupplierPurchaseStatus.AT_WAREHOUSE).domesticTracking("SF1")
                .receivedAt(Instant.now().minus(Duration.ofDays(22))).build();
        PackOrderRegistrationEntity fallido = PackOrderRegistrationEntity.builder().orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.FAILED).ytNumber("YT2").lastError("<script>x</script>").build();
        when(registrations.overduePending()).thenReturn(List.of(pending()));
        when(registrations.daysPending(any())).thenReturn(5);
        when(registrations.failed()).thenReturn(List.of(fallido));
        when(purchases.atRiskOfDestruction()).thenReturn(List.of(enRiesgo));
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
    void unaOrdenConVariasGuiasLasEnseñaTodas() {
        // Qué se rompería: el aviso decía «YT1» de una orden que lleva tres guías, y el admin buscaba el resto.
        PackOrderRegistrationEntity fallido = PackOrderRegistrationEntity.builder().orderId(ORDER_ID).grupo(2)
                .status(PackOrderRegistrationStatus.FAILED).ytNumber("YT1,YT2,YT3").lastError("rechazada").build();
        when(registrations.failed()).thenReturn(List.of(fallido));
        when(userRepository.findAll()).thenReturn(List.of(user(UserRole.ADMIN, "a@x.com")));

        service.sendDailySummary();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("a@x.com"), anyString(), eq("emails/notification"), vars.capture());
        assertThat((String) vars.getValue().get("bodyHtml")).contains("YT1, YT2, YT3");
    }

    @Test
    void conMuchasLineasSeCortaYSeDiceCuantasFaltan() {
        List<PackOrderRegistrationEntity> muchos = java.util.stream.IntStream.range(0, 20).mapToObj(i -> pending())
                .toList();
        when(registrations.overduePending()).thenReturn(muchos);
        when(registrations.daysPending(any())).thenReturn(5);
        when(userRepository.findAll()).thenReturn(List.of(user(UserRole.ADMIN, "a@x.com")));

        service.sendDailySummary();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue).enqueue(eq("a@x.com"), anyString(), anyString(), vars.capture());
        assertThat((String) vars.getValue().get("bodyHtml")).contains("… y 5 más");
    }

    @Test
    void sinAdministradoresNoSeEncolaNada() {
        when(registrations.overduePending()).thenReturn(List.of(pending()));
        when(registrations.daysPending(any())).thenReturn(5);
        when(userRepository.findAll()).thenReturn(List.of(user(UserRole.USER, "c@x.com")));

        assertThat(service.sendDailySummary()).isZero();
    }

    @Test
    void unaIncidenciaDelAlmacenYUnaOrdenSinRespuestaSeAvisanAunqueNoHayaNadaMas() {
        // Qué se rompería: una incidencia abierta o un almacén mudo desde ayer pasarían inadvertidos hasta que
        // el bulto cumpliera los 30 días y se destruyera sin compensación.
        PackOrderRegistrationEntity incidencia = PackOrderRegistrationEntity.builder().orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.REGISTERED).ytNumber("YT3").exceptionInfo("Bulto <roto>").build();
        PackOrderRegistrationEntity muda = PackOrderRegistrationEntity.builder().orderId(ORDER_ID)
                .status(PackOrderRegistrationStatus.REGISTERED).ytNumber("YT4")
                .checkFailingSince(Instant.now().minus(Duration.ofHours(9))).build();
        when(registrations.conIncidenciaEnElAlmacen()).thenReturn(List.of(incidencia));
        when(registrations.sinRespuestaDelAlmacen()).thenReturn(List.of(muda));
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
