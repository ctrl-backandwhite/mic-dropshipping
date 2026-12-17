package com.nexaplatform.dropshipping.infrastructure.integration.push;

import com.nexaplatform.dropshipping.application.notifications.AvisoCreado;
import com.nexaplatform.dropshipping.domain.enums.PushCategory;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.UserEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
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
public class RepartidorDeAvisosPush {

    private final FcmPushSender sender;
    private final UserRepository usuarios;

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void alEntrarUnAviso(AvisoCreado aviso) {
        if (!leInteresaElPush(aviso)) {
            return;
        }
        // El identificador y el tipo viajan como datos para que la aplicación pueda abrir el aviso
        // —o la pantalla que le corresponda— al tocarlo, en vez de limitarse a abrirse por la portada.
        Map<String, Object> datos = new HashMap<>();
        datos.put("avisoId", String.valueOf(aviso.avisoId()));
        datos.put("eventType", aviso.eventType() == null ? "" : aviso.eventType());
        // Contrato con la app y el panel: data.target es uno de PRODUCT, VIEWED_HISTORY, NEW_PRODUCTS, ORDER,
        // APP_UPDATE, INBOX; productSlug solo con PRODUCT.
        datos.put("target", aviso.target() == null ? "INBOX" : aviso.target());
        if (aviso.productSlug() != null) {
            datos.put("productSlug", aviso.productSlug());
        }
        if (aviso.orderId() != null) {
            // Contrato con la app y la web: el pedido va en data.orderId del push y en payload.orderId del buzón.
            datos.put("orderId", aviso.orderId());
        }
        sender.reparte(aviso.userId(), aviso.titulo(), aviso.cuerpo(), datos);
    }

    /**
     * Si las preferencias de esa persona dejan que este aviso suene en el teléfono. Un usuario que ya no se
     * encuentra no se filtra: es preferible avisar de más a perder el aviso de un pedido.
     */
    private boolean leInteresaElPush(AvisoCreado aviso) {
        PushCategory categoria = PushCategory.deTipo(aviso.eventType());
        if (categoria == null) {
            return true;
        }
        UserEntity usuario = usuarios.findById(aviso.userId()).orElse(null);
        if (usuario == null) {
            return true;
        }
        return switch (categoria) {
            case MARKETING -> !usuario.isMarketingOptOut() && usuario.isPushMarketing();
            case PEDIDO -> usuario.isPushOrders();
        };
    }
}
