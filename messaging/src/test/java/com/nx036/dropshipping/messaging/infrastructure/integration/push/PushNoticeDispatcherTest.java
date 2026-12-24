package com.nx036.dropshipping.messaging.infrastructure.integration.push;

import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.notifications.NoticeCreated;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El push de un aviso lleva {@code data.orderId} y {@code data.target}: sin ellos, tocar la notificación
 * abre la portada y no la pantalla de la que habla. Y respeta las preferencias: el aviso del buzón se guarda
 * siempre, solo se filtra el push.
 */
@DisplayName("Repartidor de push · destino del toque y preferencias")
class PushNoticeDispatcherTest {

    private final FcmPushSender sender = mock(FcmPushSender.class);
    private final UserRepository users = mock(UserRepository.class);
    private final PushNoticeDispatcher dispatcher = new PushNoticeDispatcher(sender, users);
    private final UUID user = UUID.randomUUID();

    private void userWithPreferences(boolean emailOptOut, boolean pushMarketing, boolean orderPush) {
        UserEntity u = UserEntity.builder().email("a@test").marketingOptOut(emailOptOut).pushMarketing(pushMarketing)
                .pushOrders(orderPush).build();
        when(users.findById(user)).thenReturn(Optional.of(u));
    }

    private NoticeCreated notice(String kind, String order, String target, String slug) {
        return new NoticeCreated(user, UUID.randomUUID(), "t", "b", kind, order, target, slug);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> sentData() {
        ArgumentCaptor<Map<String, Object>> data = ArgumentCaptor.forClass(Map.class);
        verify(sender).allocate(eq(user), any(), any(), data.capture());
        return data.getValue();
    }

    @Test
    void thePushOfAnOrderNoticeCarriesOrderTypeAndTarget() {
        userWithPreferences(false, true, true);
        UUID order = UUID.randomUUID();
        NoticeCreated a = notice("ORDER_OUT_FOR_DELIVERY", order.toString(), "ORDER", null);

        dispatcher.onNoticeAdded(a);

        assertThat(sentData()).containsEntry("orderId", order.toString())
                .containsEntry("eventType", "ORDER_OUT_FOR_DELIVERY").containsEntry("avisoId", a.noticeId().toString())
                .containsEntry("target", "ORDER").doesNotContainKey("productSlug");
    }

    @Test
    void aNoticeWithoutOrderMakesUpNoOrderIdAndGoesToTheInbox() {
        userWithPreferences(false, true, true);

        dispatcher.onNoticeAdded(notice("ADMIN_MESSAGE", null, "INBOX", null));

        assertThat(sentData()).doesNotContainKey("orderId").containsEntry("target", "INBOX");
    }

    @Test
    void aProductCarriesItsSlug() {
        userWithPreferences(false, true, true);

        dispatcher.onNoticeAdded(notice("NEW_PRODUCTS", null, "PRODUCT", "camiseta"));

        assertThat(sentData()).containsEntry("target", "PRODUCT").containsEntry("productSlug", "camiseta");
    }

    @Test
    void marketingWithEmailOptOutIsNotSentAsPush() {
        userWithPreferences(true, true, true);

        dispatcher.onNoticeAdded(notice("NEW_PRODUCTS", null, "NEW_PRODUCTS", null));

        verify(sender, never()).allocate(any(), any(), any(), any());
    }

    @Test
    void marketingWithTheToggleOffIsNotSentAsPush() {
        userWithPreferences(false, false, true);

        dispatcher.onNoticeAdded(notice("VIEWED_PRODUCTS", null, "VIEWED_HISTORY", null));

        verify(sender, never()).allocate(any(), any(), any(), any());
    }

    @Test
    void orderWithTheOrdersToggleOffIsNotSentAsPush() {
        userWithPreferences(false, true, false);

        dispatcher.onNoticeAdded(notice("ORDER_PAID", UUID.randomUUID().toString(), "ORDER", null));

        verify(sender, never()).allocate(any(), any(), any(), any());
    }

    /** Los dos interruptores son independientes: apagar marketing no silencia el pedido, ni la baja del correo. */
    @Test
    void anOrderIsSentEvenWithMarketingOffAndEmailOptedOut() {
        userWithPreferences(true, false, true);

        dispatcher.onNoticeAdded(notice("ORDER_REFUNDED", UUID.randomUUID().toString(), "ORDER", null));

        verify(sender).allocate(eq(user), any(), any(), any());
    }

    @Test
    void enabledMarketingIsSent() {
        userWithPreferences(false, true, false);

        dispatcher.onNoticeAdded(notice("PROMOTION_STARTED", null, "INBOX", null));

        verify(sender).allocate(eq(user), any(), any(), any());
    }

    /** Soporte y demás sin categoría no dependen de ningún interruptor. */
    @Test
    void aNoticeWithoutCategoryIsAlwaysSent() {
        userWithPreferences(true, false, false);

        dispatcher.onNoticeAdded(notice("SUPPORT_REPLY", null, "INBOX", null));

        verify(sender).allocate(eq(user), any(), any(), any());
    }

    /** Un usuario que ya no existe no puede ser filtrado: se prefiere avisar a perder un aviso de pedido. */
    @Test
    void ifTheUserIsNotFoundItIsSentWithTheDefaults() {
        when(users.findById(user)).thenReturn(Optional.empty());

        dispatcher.onNoticeAdded(notice("ORDER_PAID", UUID.randomUUID().toString(), "ORDER", null));

        verify(sender).allocate(eq(user), any(), any(), any());
    }
}
