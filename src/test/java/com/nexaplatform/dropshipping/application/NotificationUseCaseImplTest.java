package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.usecase.impl.NotificationUseCaseImpl;
import com.nexaplatform.dropshipping.domain.enums.ShipmentPhase;
import com.nexaplatform.dropshipping.domain.enums.SourcingStage;
import com.nexaplatform.dropshipping.domain.model.PlatformNotification;
import com.nexaplatform.dropshipping.domain.model.UnreadCount;
import com.nexaplatform.dropshipping.domain.repository.NotificationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationUseCaseImplTest {

    @Mock
    NotificationRepository notificationRepository;
    @InjectMocks
    NotificationUseCaseImpl useCase;

    @Test
    void unreadCount_wrapsRepositoryCounter() {
        UUID userId = UUID.randomUUID();
        when(notificationRepository.countUnreadByUserId(userId)).thenReturn(7L);

        UnreadCount result = useCase.unreadCount(userId);

        assertThat(result.getCount()).isEqualTo(7L);
    }

    @Test
    void markRead_setsReadAtWhenUnread() {
        UUID id = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        PlatformNotification model = PlatformNotification.builder().id(id).userId(userId).build();
        when(notificationRepository.getById(id)).thenReturn(model);

        useCase.markRead(id, userId);

        assertThat(model.getReadAt()).isNotNull();
        verify(notificationRepository).update(model);
    }

    @Test
    void markRead_isNoOpWhenAlreadyRead() {
        UUID id = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        // Estado coherente (leída + RECEIVED): markRead no debe cambiar nada.
        PlatformNotification model = PlatformNotification.builder().id(id).userId(userId).readAt(Instant.now())
                .status("RECEIVED").build();
        when(notificationRepository.getById(id)).thenReturn(model);

        useCase.markRead(id, userId);

        verify(notificationRepository, never()).update(model);
    }

    @Test
    void markRead_isNoOpForOtherUsersNotification() {
        UUID id = UUID.randomUUID();
        PlatformNotification model = PlatformNotification.builder().id(id).userId(UUID.randomUUID()).build();
        when(notificationRepository.getById(id)).thenReturn(model);

        useCase.markRead(id, UUID.randomUUID()); // otro usuario → no-op (IDOR)

        verify(notificationRepository, never()).update(model);
    }

    /**
     * Quien pagaba desde la aplicación abría «Avisos» y lo encontraba VACÍO, con el pedido ya
     * cobrado: el pago solo salía por correo y por el bus, y el buzón de la app no se enteraba.
     */
    @Test
    void orderPaid_dejaElAvisoEnElBuzonEnElIdiomaDelComprador() {
        UUID userId = UUID.randomUUID();

        UUID pedido = UUID.randomUUID();

        useCase.orderPaid(userId, pedido, "NX-1788944263-4955", "es");

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification aviso = captor.getValue();
        assertThat(aviso.getUserId()).isEqualTo(userId);
        assertThat(aviso.getEventType()).isEqualTo("ORDER_PAID");
        assertThat(aviso.getChannel()).isEqualTo("IN_APP");
        assertThat(aviso.getTitle()).isEqualTo("Pago confirmado");
        assertThat(aviso.getBody()).contains("NX-1788944263-4955");
        // El pedido va en el payload (y de ahí en data.orderId / data.target=ORDER del push).
        assertThat(aviso.getPayload()).containsEntry("orderId", pedido.toString());
    }

    @Test
    void orderPaid_traduceAlIdiomaConElQueNavega() {
        useCase.orderPaid(UUID.randomUUID(), UUID.randomUUID(), "NX-1", "de");

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getTitle()).isEqualTo("Zahlung bestätigt");
    }

    /** Sin destinatario o sin pedido no hay nada que dejar: no se guarda una fila vacía. */
    @Test
    void orderPaid_noGuardaNadaSinDatos() {
        useCase.orderPaid(null, UUID.randomUUID(), "NX-1", "es");
        useCase.orderPaid(UUID.randomUUID(), UUID.randomUUID(), "  ", "es");
        useCase.orderPaid(UUID.randomUUID(), null, "NX-1", "es");

        verify(notificationRepository, never()).save(any());
    }

    /**
     * El aviso de fase va al buzón con el pedido en {@code payload.orderId}: es lo que la web y la app usan
     * para abrir el pedido al tocar el aviso, y lo que el push copia a {@code data.orderId}.
     */
    @Test
    void orderShipmentPhase_dejaElAvisoConElPedidoEnElPayload() {
        UUID userId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        useCase.orderShipmentPhase(userId, orderId, "NX-9", ShipmentPhase.EN_REPARTO, "en", false);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification aviso = captor.getValue();
        assertThat(aviso.getEventType()).isEqualTo("ORDER_OUT_FOR_DELIVERY");
        assertThat(aviso.getTitle()).isEqualTo("Your order is out for delivery");
        assertThat(aviso.getBody()).contains("NX-9").doesNotContain("import taxes");
        assertThat(aviso.getPayload()).containsEntry("orderId", orderId.toString());
    }

    /** En DDU, quien recibe paga el impuesto en la puerta: el aviso de aduana y de reparto lo recuerda. */
    @Test
    void orderShipmentPhase_enDduRecuerdaElImpuestoAlRecibir() {
        useCase.orderShipmentPhase(UUID.randomUUID(), UUID.randomUUID(), "NX-9", ShipmentPhase.EN_ADUANA, "es", true);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getBody()).contains("impuestos de importación se pagan al recibir");
    }

    @Test
    void orderShipmentPhase_losAvisosDelPedidoNoLlevanElRecordatorioDelImpuesto() {
        useCase.orderShipmentPhase(UUID.randomUUID(), UUID.randomUUID(), "NX-9", ShipmentPhase.ENTREGADO, "es", true);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo("ORDER_DELIVERED");
        assertThat(captor.getValue().getBody()).doesNotContain("impuestos");
    }

    @Test
    void orderShipmentPhase_sinDestinatarioPedidoOFaseConAvisoNoGuardaNada() {
        useCase.orderShipmentPhase(null, UUID.randomUUID(), "NX-9", ShipmentPhase.EN_ADUANA, "es", false);
        useCase.orderShipmentPhase(UUID.randomUUID(), null, "NX-9", ShipmentPhase.EN_ADUANA, "es", false);
        useCase.orderShipmentPhase(UUID.randomUUID(), UUID.randomUUID(), "NX-9", ShipmentPhase.EN_ALMACEN, "es", false);
        useCase.orderShipmentPhase(UUID.randomUUID(), UUID.randomUUID(), "NX-9", null, "es", false);

        verify(notificationRepository, never()).save(any());
    }

    @Test
    void orderParcelDelivered_dejaElAvisoDelPaqueteConSuNumeroYElPedido() {
        UUID orderId = UUID.randomUUID();

        useCase.orderParcelDelivered(UUID.randomUUID(), orderId, "NX-9", "Paquete 2 de 3", "es");

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification aviso = captor.getValue();
        assertThat(aviso.getEventType()).isEqualTo("ORDER_PARCEL_DELIVERED");
        assertThat(aviso.getTitle()).isEqualTo("Ha llegado uno de tus paquetes");
        assertThat(aviso.getBody()).contains("NX-9").contains("El resto sigue en camino").endsWith("Paquete 2 de 3");
        assertThat(aviso.getPayload()).containsEntry("orderId", orderId.toString());
    }

    @Test
    void orderParcelDelivered_sinDestinatarioOPedidoNoGuardaNada() {
        useCase.orderParcelDelivered(null, UUID.randomUUID(), "NX-9", "Paquete 1 de 2", "es");
        useCase.orderParcelDelivered(UUID.randomUUID(), null, "NX-9", "Paquete 1 de 2", "es");

        verify(notificationRepository, never()).save(any());
    }

    @Test
    void orderSourcingStage_dejaElAvisoConElTipoDeEventoYElPedidoEnElPayload() {
        UUID userId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        useCase.orderSourcingStage(userId, orderId, "NX-9", SourcingStage.TO_WAREHOUSE, "en");

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification aviso = captor.getValue();
        assertThat(aviso.getEventType()).isEqualTo("ORDER_TO_WAREHOUSE");
        assertThat(aviso.getTitle()).isEqualTo("Your order is on its way to our warehouse");
        assertThat(aviso.getBody()).contains("NX-9");
        assertThat(aviso.getPayload()).containsEntry("orderId", orderId.toString());
    }

    @Test
    void orderSourcingStage_alLlegarAlAlmacenUsaSuPropioTipoDeEventoYNormalizaElIdioma() {
        // «pt-BR» tiene que caer en portugués y no en el respaldo español.
        useCase.orderSourcingStage(UUID.randomUUID(), UUID.randomUUID(), "NX-9", SourcingStage.AT_WAREHOUSE, "pt-BR");

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo("ORDER_AT_WAREHOUSE");
        assertThat(captor.getValue().getTitle()).isEqualTo("A sua encomenda chegou ao nosso armazém");
    }

    @Test
    void orderSourcingStage_sinDestinatarioPedidoOEtapaConAvisoNoGuardaNada() {
        useCase.orderSourcingStage(null, UUID.randomUUID(), "NX-9", SourcingStage.TO_WAREHOUSE, "es");
        useCase.orderSourcingStage(UUID.randomUUID(), null, "NX-9", SourcingStage.TO_WAREHOUSE, "es");
        useCase.orderSourcingStage(UUID.randomUUID(), UUID.randomUUID(), "NX-9", SourcingStage.PURCHASED, "es");
        useCase.orderSourcingStage(UUID.randomUUID(), UUID.randomUUID(), "NX-9", null, "es");

        verify(notificationRepository, never()).save(any());
    }

    /** El reembolso deja su aviso en el buzón con el pedido: sin él, el correo era lo único que lo contaba. */
    @Test
    void orderRefunded_dejaElAvisoDePedidoConElPedidoEnElPayload() {
        UUID userId = UUID.randomUUID();
        UUID pedido = UUID.randomUUID();

        useCase.orderRefunded(userId, pedido, "NX-7", "en");

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification aviso = captor.getValue();
        assertThat(aviso.getEventType()).isEqualTo("ORDER_REFUNDED");
        assertThat(aviso.getChannel()).isEqualTo("IN_APP");
        assertThat(aviso.getTitle()).isEqualTo("Refund processed");
        assertThat(aviso.getBody()).contains("NX-7").doesNotContain("<strong>");
        assertThat(aviso.getPayload()).containsEntry("orderId", pedido.toString()).containsEntry("orderNumber", "NX-7");
    }

    @Test
    void orderRefunded_noGuardaNadaSinDatos() {
        useCase.orderRefunded(null, UUID.randomUUID(), "NX-7", "es");
        useCase.orderRefunded(UUID.randomUUID(), null, "NX-7", "es");

        verify(notificationRepository, never()).save(any());
    }

    /** Todos los idiomas tienen texto en el cuerpo del reembolso: un hueco dejaría un push vacío. */
    @Test
    void orderRefunded_tieneTextoEnLosOchoIdiomas() {
        for (String idioma : new String[]{"es", "en", "pt", "zh", "fr", "de", "it", "nl"}) {
            org.mockito.Mockito.clearInvocations(notificationRepository);
            useCase.orderRefunded(UUID.randomUUID(), UUID.randomUUID(), "NX-1", idioma);
            ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
            verify(notificationRepository).save(captor.capture());
            assertThat(captor.getValue().getBody()).as(idioma).isNotBlank().contains("NX-1");
        }
    }

    @Test
    void newProducts_variosProductosAbrenLaListaDeNovedades() {
        UUID userId = UUID.randomUUID();

        useCase.newProducts(userId, "fr", null, null);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification aviso = captor.getValue();
        assertThat(aviso.getEventType()).isEqualTo("NEW_PRODUCTS");
        assertThat(aviso.getTitle()).isEqualTo("Nouveaux produits disponibles aujourd'hui");
        assertThat(aviso.getPayload()).containsEntry("target", "NEW_PRODUCTS").doesNotContainKey("productSlug");
    }

    @Test
    void newProducts_unSoloProductoAbreEsaFicha() {
        useCase.newProducts(UUID.randomUUID(), "es", "camiseta-roja", null);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getPayload()).containsEntry("target", "PRODUCT").containsEntry("productSlug",
                "camiseta-roja");
    }

    @Test
    void viewedProducts_abreElHistorialYEstaEnElIdiomaDelUsuario() {
        useCase.viewedProducts(UUID.randomUUID(), "de", null);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification aviso = captor.getValue();
        assertThat(aviso.getEventType()).isEqualTo("VIEWED_PRODUCTS");
        assertThat(aviso.getTitle()).isEqualTo("Mach da weiter, wo du aufgehört hast");
        assertThat(aviso.getPayload()).containsEntry("target", "VIEWED_HISTORY");
    }

    @Test
    void newProductsYViewedProducts_sinUsuarioNoGuardanNada() {
        useCase.newProducts(null, "es", null, null);
        useCase.viewedProducts(null, "es", null);

        verify(notificationRepository, never()).save(any());
    }

    @Test
    void newProducts_conGruposLosGuardaEnElPayload() {
        List<Map<String, Object>> grupos = List.of(Map.of("name", "Bolsos", "categoryId", "c1", "products",
                List.of(Map.of("slug", "a", "title", "A", "image", "https://i/a.jpg", "price", "1,00 €"))));

        useCase.newProducts(UUID.randomUUID(), "es", null, grupos);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getPayload()).containsEntry("target", "NEW_PRODUCTS").containsEntry("groups",
                grupos);
    }

    @Test
    void newProducts_conUnProductoMantieneProductSlugYLlevaGrupos() {
        List<Map<String, Object>> grupos = List.of(Map.of("products", List.of(Map.of("slug", "a"))));

        useCase.newProducts(UUID.randomUUID(), "es", "a", grupos);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getPayload()).containsEntry("target", "PRODUCT").containsEntry("productSlug", "a")
                .containsKey("groups");
    }

    @Test
    void sinProductosElPayloadNoLlevaLaClaveGroups() {
        useCase.newProducts(UUID.randomUUID(), "es", null, List.of());
        useCase.viewedProducts(UUID.randomUUID(), "es", List.of());

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository, times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(n -> assertThat(n.getPayload()).doesNotContainKey("groups"));
    }

    @Test
    void viewedProducts_conGruposLosGuardaYMantieneElTarget() {
        List<Map<String, Object>> grupos = List.of(Map.of("products", List.of(Map.of("slug", "a"))));

        useCase.viewedProducts(UUID.randomUUID(), "es", grupos);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getPayload()).containsEntry("target", "VIEWED_HISTORY").containsEntry("groups",
                grupos);
    }
}
