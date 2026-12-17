package com.nexaplatform.dropshipping.infrastructure.integration.push;

import com.nexaplatform.dropshipping.application.notifications.AvisoCreado;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.UserEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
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
class RepartidorDeAvisosPushTest {

    private final FcmPushSender sender = mock(FcmPushSender.class);
    private final UserRepository usuarios = mock(UserRepository.class);
    private final RepartidorDeAvisosPush repartidor = new RepartidorDeAvisosPush(sender, usuarios);
    private final UUID usuario = UUID.randomUUID();

    private void usuarioConPreferencias(boolean optOutCorreo, boolean pushMarketing, boolean pushPedidos) {
        UserEntity u = UserEntity.builder().email("a@test").marketingOptOut(optOutCorreo).pushMarketing(pushMarketing)
                .pushOrders(pushPedidos).build();
        when(usuarios.findById(usuario)).thenReturn(Optional.of(u));
    }

    private AvisoCreado aviso(String tipo, String pedido, String target, String slug) {
        return new AvisoCreado(usuario, UUID.randomUUID(), "t", "b", tipo, pedido, target, slug);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> datosEnviados() {
        ArgumentCaptor<Map<String, Object>> datos = ArgumentCaptor.forClass(Map.class);
        verify(sender).reparte(eq(usuario), any(), any(), datos.capture());
        return datos.getValue();
    }

    @Test
    void elPushDeUnAvisoDePedidoLlevaElPedidoElTipoYElDestino() {
        usuarioConPreferencias(false, true, true);
        UUID pedido = UUID.randomUUID();
        AvisoCreado a = aviso("ORDER_OUT_FOR_DELIVERY", pedido.toString(), "ORDER", null);

        repartidor.alEntrarUnAviso(a);

        assertThat(datosEnviados()).containsEntry("orderId", pedido.toString())
                .containsEntry("eventType", "ORDER_OUT_FOR_DELIVERY").containsEntry("avisoId", a.avisoId().toString())
                .containsEntry("target", "ORDER").doesNotContainKey("productSlug");
    }

    @Test
    void unAvisoSinPedidoNoInventaUnOrderIdYVaAlBuzon() {
        usuarioConPreferencias(false, true, true);

        repartidor.alEntrarUnAviso(aviso("ADMIN_MESSAGE", null, "INBOX", null));

        assertThat(datosEnviados()).doesNotContainKey("orderId").containsEntry("target", "INBOX");
    }

    @Test
    void unProductoLlevaSuSlug() {
        usuarioConPreferencias(false, true, true);

        repartidor.alEntrarUnAviso(aviso("NEW_PRODUCTS", null, "PRODUCT", "camiseta"));

        assertThat(datosEnviados()).containsEntry("target", "PRODUCT").containsEntry("productSlug", "camiseta");
    }

    @Test
    void marketingConLaBajaDelCorreoNoSaleComoPush() {
        usuarioConPreferencias(true, true, true);

        repartidor.alEntrarUnAviso(aviso("NEW_PRODUCTS", null, "NEW_PRODUCTS", null));

        verify(sender, never()).reparte(any(), any(), any(), any());
    }

    @Test
    void marketingConElInterruptorApagadoNoSaleComoPush() {
        usuarioConPreferencias(false, false, true);

        repartidor.alEntrarUnAviso(aviso("VIEWED_PRODUCTS", null, "VIEWED_HISTORY", null));

        verify(sender, never()).reparte(any(), any(), any(), any());
    }

    @Test
    void pedidoConElInterruptorDePedidosApagadoNoSaleComoPush() {
        usuarioConPreferencias(false, true, false);

        repartidor.alEntrarUnAviso(aviso("ORDER_PAID", UUID.randomUUID().toString(), "ORDER", null));

        verify(sender, never()).reparte(any(), any(), any(), any());
    }

    /** Los dos interruptores son independientes: apagar marketing no silencia el pedido, ni la baja del correo. */
    @Test
    void unPedidoSaleAunqueMarketingEsteApagadoYElCorreoDadoDeBaja() {
        usuarioConPreferencias(true, false, true);

        repartidor.alEntrarUnAviso(aviso("ORDER_REFUNDED", UUID.randomUUID().toString(), "ORDER", null));

        verify(sender).reparte(eq(usuario), any(), any(), any());
    }

    @Test
    void marketingEncendidoSale() {
        usuarioConPreferencias(false, true, false);

        repartidor.alEntrarUnAviso(aviso("PROMOTION_STARTED", null, "INBOX", null));

        verify(sender).reparte(eq(usuario), any(), any(), any());
    }

    /** Soporte y demás sin categoría no dependen de ningún interruptor. */
    @Test
    void unAvisoSinCategoriaSaleSiempre() {
        usuarioConPreferencias(true, false, false);

        repartidor.alEntrarUnAviso(aviso("SUPPORT_REPLY", null, "INBOX", null));

        verify(sender).reparte(eq(usuario), any(), any(), any());
    }

    /** Un usuario que ya no existe no puede ser filtrado: se prefiere avisar a perder un aviso de pedido. */
    @Test
    void siElUsuarioNoSeEncuentraSeEnviaConLosValoresPorDefecto() {
        when(usuarios.findById(usuario)).thenReturn(Optional.empty());

        repartidor.alEntrarUnAviso(aviso("ORDER_PAID", UUID.randomUUID().toString(), "ORDER", null));

        verify(sender).reparte(eq(usuario), any(), any(), any());
    }
}
