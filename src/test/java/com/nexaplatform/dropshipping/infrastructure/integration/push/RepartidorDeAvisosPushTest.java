package com.nexaplatform.dropshipping.infrastructure.integration.push;

import com.nexaplatform.dropshipping.application.notifications.AvisoCreado;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * El push de un aviso de pedido lleva {@code data.orderId}: sin él, tocar la notificación en el teléfono
 * abre la portada de la aplicación y no el pedido del que habla.
 */
class RepartidorDeAvisosPushTest {

    private final ExpoPushSender sender = mock(ExpoPushSender.class);
    private final RepartidorDeAvisosPush repartidor = new RepartidorDeAvisosPush(sender);

    @SuppressWarnings("unchecked")
    private Map<String, Object> datosEnviados(UUID usuario) {
        ArgumentCaptor<Map<String, Object>> datos = ArgumentCaptor.forClass(Map.class);
        verify(sender).reparte(eq(usuario), any(), any(), datos.capture());
        return datos.getValue();
    }

    @Test
    void elPushDeUnAvisoDePedidoLlevaElPedidoYElTipo() {
        UUID usuario = UUID.randomUUID();
        UUID aviso = UUID.randomUUID();
        UUID pedido = UUID.randomUUID();

        repartidor.alEntrarUnAviso(
                new AvisoCreado(usuario, aviso, "t", "b", "ORDER_OUT_FOR_DELIVERY", pedido.toString()));

        assertThat(datosEnviados(usuario)).containsEntry("orderId", pedido.toString())
                .containsEntry("eventType", "ORDER_OUT_FOR_DELIVERY").containsEntry("avisoId", aviso.toString());
    }

    @Test
    void unAvisoSinPedidoNoInventaUnOrderId() {
        UUID usuario = UUID.randomUUID();

        repartidor.alEntrarUnAviso(new AvisoCreado(usuario, UUID.randomUUID(), "t", "b", "ADMIN_MESSAGE", null));

        assertThat(datosEnviados(usuario)).doesNotContainKey("orderId");
    }
}
