package com.nx036.dropshipping.messaging.infrastructure.integration.push;

import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.messaging.application.notifications.NoticeCreated;
import com.nx036.dropshipping.messaging.domain.enums.PushCategory;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.HashMap;
import java.util.Map;

/**
 * Lleva al teléfono los avisos que entran en el buzón.
 *
 * <p>Escucha <b>después del commit</b> a propósito: un aviso en el móvil no se puede retirar, y
 * mandarlo antes de que la transacción cierre significaría avisar de pedidos que luego se deshacen.
 *
 * <p><b>Solo filtra el push, nunca el buzón.</b> Los push de MARKETING respetan la baja del correo
 * ({@code marketing_opt_out}) y el interruptor «ofertas y novedades»; los de PEDIDO, el interruptor «mis
 * pedidos». El aviso ya está guardado cuando llega aquí: apagar un interruptor no hace desaparecer nada.
 *
 * <p>Y va en otro hilo porque hablar con el servicio de Expo puede tardar segundos: quien guardó el
 * aviso —la persona que respondió un ticket, el proceso que cobró una suscripción— no tiene por qué
 * esperar a que suene un teléfono.
 */
@Component
@RequiredArgsConstructor
public class PushNoticeDispatcher {

    private final FcmPushSender sender;
    private final UserRepository users;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onNoticeAdded(NoticeCreated notice) {
        if (!leInteresaElPush(notice)) {
            return;
        }
        // El identificador y el tipo viajan como datos para que la aplicación pueda abrir el aviso
        // —o la pantalla que le corresponda— al tocarlo, en vez de limitarse a abrirse por la portada.
        Map<String, Object> data = new HashMap<>();
        data.put("avisoId", String.valueOf(notice.noticeId()));
        data.put("eventType", notice.eventType() == null ? "" : notice.eventType());
        // Contrato con la app y el panel: data.target es uno de PRODUCT, VIEWED_HISTORY, NEW_PRODUCTS, ORDER,
        // APP_UPDATE, INBOX; productSlug solo con PRODUCT.
        data.put("target", notice.target() == null ? "INBOX" : notice.target());
        if (notice.productSlug() != null) {
            data.put("productSlug", notice.productSlug());
        }
        if (notice.orderId() != null) {
            // Contrato con la app y la web: el pedido va en data.orderId del push y en payload.orderId del buzón.
            data.put("orderId", notice.orderId());
        }
        sender.reparte(notice.userId(), notice.titulo(), notice.body(), data);
    }

    /**
     * Si las preferencias de esa persona dejan que este aviso suene en el teléfono. Un usuario que ya no se
     * encuentra no se filtra: es preferible avisar de más a perder el aviso de un pedido.
     */
    private boolean leInteresaElPush(NoticeCreated notice) {
        PushCategory category = PushCategory.ofType(notice.eventType());
        if (category == null) {
            return true;
        }
        UserEntity user = users.findById(notice.userId()).orElse(null);
        if (user == null) {
            return true;
        }
        return switch (category) {
            case MARKETING -> !user.isMarketingOptOut() && user.isPushMarketing();
            case PEDIDO -> user.isPushOrders();
        };
    }
}
