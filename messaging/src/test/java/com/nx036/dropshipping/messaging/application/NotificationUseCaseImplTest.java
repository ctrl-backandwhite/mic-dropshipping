package com.nx036.dropshipping.messaging.application;

import com.nx036.dropshipping.common.domain.enums.ShipmentPhase;
import com.nx036.dropshipping.messaging.application.usecase.impl.NotificationUseCaseImpl;
import com.nx036.dropshipping.messaging.domain.model.PlatformNotification;
import com.nx036.dropshipping.messaging.domain.model.UnreadCount;
import com.nx036.dropshipping.messaging.domain.repository.NotificationRepository;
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
    void orderPaid_leavesTheNoticeInTheInboxInTheBuyersLanguage() {
        UUID userId = UUID.randomUUID();

        UUID order = UUID.randomUUID();

        useCase.orderPaid(userId, order, "NX-1788944263-4955", "es");

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification notice = captor.getValue();
        assertThat(notice.getUserId()).isEqualTo(userId);
        assertThat(notice.getEventType()).isEqualTo("ORDER_PAID");
        assertThat(notice.getChannel()).isEqualTo("IN_APP");
        assertThat(notice.getTitle()).isEqualTo("Pago confirmado");
        assertThat(notice.getBody()).contains("NX-1788944263-4955");
        // El pedido va en el payload (y de ahí en data.orderId / data.target=ORDER del push).
        assertThat(notice.getPayload()).containsEntry("orderId", order.toString());
    }

    @Test
    void orderPaid_translatesToTheBrowsingLanguage() {
        useCase.orderPaid(UUID.randomUUID(), UUID.randomUUID(), "NX-1", "de");

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getTitle()).isEqualTo("Zahlung bestätigt");
    }

    /** Sin destinatario o sin pedido no hay nada que dejar: no se guarda una fila vacía. */
    @Test
    void orderPaid_savesNothingWithoutData() {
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
    void orderShipmentPhase_leavesTheNoticeWithTheOrderInThePayload() {
        UUID userId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        useCase.orderShipmentPhase(userId, orderId, "NX-9", ShipmentPhase.EN_REPARTO, "en", false, false);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification notice = captor.getValue();
        assertThat(notice.getEventType()).isEqualTo("ORDER_OUT_FOR_DELIVERY");
        assertThat(notice.getTitle()).isEqualTo("Your order is out for delivery");
        assertThat(notice.getBody()).contains("NX-9").doesNotContain("import taxes");
        assertThat(notice.getPayload()).containsEntry("orderId", orderId.toString());
    }

    /** En DDU, quien recibe paga el impuesto en la puerta: el aviso de aduana y de reparto lo recuerda. */
    @Test
    void orderShipmentPhase_inDduRemindsOfTaxOnDelivery() {
        useCase.orderShipmentPhase(UUID.randomUUID(), UUID.randomUUID(), "NX-9", ShipmentPhase.EN_REPARTO, "es", false,
                true);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getBody()).contains("impuestos de importación se pagan al recibir");
    }

    /** Sale a reparto una caja y queda otra: el comprador lee «una parte», nunca que hay varios paquetes. */
    @Test
    void orderShipmentPhase_whenOnlyPartIsOutForDeliverySaysSo() {
        useCase.orderShipmentPhase(UUID.randomUUID(), UUID.randomUUID(), "NX-9", ShipmentPhase.EN_REPARTO, "es", true,
                false);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getTitle()).isEqualTo("Parte de tu pedido está en reparto");
        assertThat(captor.getValue().getPayload()).containsEntry("partial", true);
    }

    @Test
    void orderShipmentPhase_orderNoticesDoNotCarryTheTaxReminder() {
        useCase.orderShipmentPhase(UUID.randomUUID(), UUID.randomUUID(), "NX-9", ShipmentPhase.ENTREGADO, "es", false,
                true);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo("ORDER_DELIVERED");
        assertThat(captor.getValue().getBody()).doesNotContain("impuestos");
    }

    @Test
    void orderShipmentPhase_withoutRecipientOrderOrNotifiablePhaseSavesNothing() {
        useCase.orderShipmentPhase(null, UUID.randomUUID(), "NX-9", ShipmentPhase.EN_REPARTO, "es", false, false);
        useCase.orderShipmentPhase(UUID.randomUUID(), null, "NX-9", ShipmentPhase.EN_REPARTO, "es", false, false);
        useCase.orderShipmentPhase(UUID.randomUUID(), UUID.randomUUID(), "NX-9", ShipmentPhase.EN_ALMACEN, "es", false,
                false);
        useCase.orderShipmentPhase(UUID.randomUUID(), UUID.randomUUID(), "NX-9", null, "es", false, false);

        verify(notificationRepository, never()).save(any());
    }

    @Test
    void orderParcelDelivered_saysPartOfTheOrderHasArrivedWithoutCountingParcels() {
        UUID orderId = UUID.randomUUID();

        useCase.orderParcelDelivered(UUID.randomUUID(), orderId, "NX-9", "es");

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification notice = captor.getValue();
        assertThat(notice.getEventType()).isEqualTo("ORDER_PARCEL_DELIVERED");
        assertThat(notice.getTitle()).isEqualTo("Ya ha llegado parte de tu pedido");
        assertThat(notice.getBody()).contains("NX-9").contains("el resto está en camino")
                .doesNotContainIgnoringCase("paquete");
        assertThat(notice.getPayload()).containsEntry("orderId", orderId.toString());
    }

    @Test
    void orderParcelDelivered_withoutRecipientOrOrderSavesNothing() {
        useCase.orderParcelDelivered(null, UUID.randomUUID(), "NX-9", "es");
        useCase.orderParcelDelivered(UUID.randomUUID(), null, "NX-9", "es");

        verify(notificationRepository, never()).save(any());
    }

    /** El reembolso deja su aviso en el buzón con el pedido: sin él, el correo era lo único que lo contaba. */
    @Test
    void orderRefunded_leavesTheOrderNoticeWithTheOrderInThePayload() {
        UUID userId = UUID.randomUUID();
        UUID order = UUID.randomUUID();

        useCase.orderRefunded(userId, order, "NX-7", "en");

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification notice = captor.getValue();
        assertThat(notice.getEventType()).isEqualTo("ORDER_REFUNDED");
        assertThat(notice.getChannel()).isEqualTo("IN_APP");
        assertThat(notice.getTitle()).isEqualTo("Refund processed");
        assertThat(notice.getBody()).contains("NX-7").doesNotContain("<strong>");
        assertThat(notice.getPayload()).containsEntry("orderId", order.toString()).containsEntry("orderNumber", "NX-7");
    }

    @Test
    void orderRefunded_savesNothingWithoutData() {
        useCase.orderRefunded(null, UUID.randomUUID(), "NX-7", "es");
        useCase.orderRefunded(UUID.randomUUID(), null, "NX-7", "es");

        verify(notificationRepository, never()).save(any());
    }

    /** Todos los idiomas tienen texto en el cuerpo del reembolso: un hueco dejaría un push vacío. */
    @Test
    void orderRefunded_hasTextInAllEightLanguages() {
        for (String language : new String[]{"es", "en", "pt", "zh", "fr", "de", "it", "nl"}) {
            org.mockito.Mockito.clearInvocations(notificationRepository);
            useCase.orderRefunded(UUID.randomUUID(), UUID.randomUUID(), "NX-1", language);
            ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
            verify(notificationRepository).save(captor.capture());
            assertThat(captor.getValue().getBody()).as(language).isNotBlank().contains("NX-1");
        }
    }

    @Test
    void newProducts_severalProductsOpenTheNewArrivalsList() {
        UUID userId = UUID.randomUUID();

        useCase.newProducts(userId, "fr", null, null);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification notice = captor.getValue();
        assertThat(notice.getEventType()).isEqualTo("NEW_PRODUCTS");
        assertThat(notice.getTitle()).isEqualTo("Nouveaux produits disponibles aujourd'hui");
        assertThat(notice.getPayload()).containsEntry("target", "NEW_PRODUCTS").doesNotContainKey("productSlug");
    }

    @Test
    void newProducts_aSingleProductOpensItsSheet() {
        useCase.newProducts(UUID.randomUUID(), "es", "camiseta-roja", null);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getPayload()).containsEntry("target", "PRODUCT").containsEntry("productSlug",
                "camiseta-roja");
    }

    @Test
    void viewedProducts_opensHistoryAndIsInTheUsersLanguage() {
        useCase.viewedProducts(UUID.randomUUID(), "de", null);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        PlatformNotification notice = captor.getValue();
        assertThat(notice.getEventType()).isEqualTo("VIEWED_PRODUCTS");
        assertThat(notice.getTitle()).isEqualTo("Mach da weiter, wo du aufgehört hast");
        assertThat(notice.getPayload()).containsEntry("target", "VIEWED_HISTORY");
    }

    @Test
    void newProductsAndViewedProducts_withoutUserSaveNothing() {
        useCase.newProducts(null, "es", null, null);
        useCase.viewedProducts(null, "es", null);

        verify(notificationRepository, never()).save(any());
    }

    @Test
    void newProducts_withGroupsStoresThemInThePayload() {
        List<Map<String, Object>> groups = List.of(Map.of("name", "Bolsos", "categoryId", "c1", "products",
                List.of(Map.of("slug", "a", "title", "A", "image", "https://i/a.jpg", "price", "1,00 €"))));

        useCase.newProducts(UUID.randomUUID(), "es", null, groups);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getPayload()).containsEntry("target", "NEW_PRODUCTS").containsEntry("groups",
                groups);
    }

    @Test
    void newProducts_withOneProductKeepsProductSlugAndCarriesGroups() {
        List<Map<String, Object>> groups = List.of(Map.of("products", List.of(Map.of("slug", "a"))));

        useCase.newProducts(UUID.randomUUID(), "es", "a", groups);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getPayload()).containsEntry("target", "PRODUCT").containsEntry("productSlug", "a")
                .containsKey("groups");
    }

    @Test
    void withoutProductsThePayloadHasNoGroupsKey() {
        useCase.newProducts(UUID.randomUUID(), "es", null, List.of());
        useCase.viewedProducts(UUID.randomUUID(), "es", List.of());

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository, times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(n -> assertThat(n.getPayload()).doesNotContainKey("groups"));
    }

    @Test
    void viewedProducts_withGroupsStoresThemAndKeepsTheTarget() {
        List<Map<String, Object>> groups = List.of(Map.of("products", List.of(Map.of("slug", "a"))));

        useCase.viewedProducts(UUID.randomUUID(), "es", groups);

        ArgumentCaptor<PlatformNotification> captor = ArgumentCaptor.forClass(PlatformNotification.class);
        verify(notificationRepository).save(captor.capture());
        assertThat(captor.getValue().getPayload()).containsEntry("target", "VIEWED_HISTORY").containsEntry("groups",
                groups);
    }
}
