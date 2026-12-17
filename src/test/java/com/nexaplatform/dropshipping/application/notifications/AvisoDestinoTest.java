package com.nexaplatform.dropshipping.application.notifications;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contrato fijo con la app y el panel: {@code data.target} es uno de PRODUCT, VIEWED_HISTORY, NEW_PRODUCTS,
 * ORDER, APP_UPDATE, INBOX. Un destino inventado o a medias (PRODUCT sin slug) haría que tocar el aviso
 * abriera una pantalla rota; por eso lo inválido cae a INBOX.
 */
@DisplayName("Destino del toque de un aviso (data.target)")
class AvisoDestinoTest {

    private static Map<String, Object> payload(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void unAvisoDePedidoAbreElPedido() {
        AvisoDestino d = AvisoDestino.de(payload("orderId", "abc"));
        assertThat(d.target()).isEqualTo(AvisoDestino.Target.ORDER);
        assertThat(d.productSlug()).isNull();
    }

    @Test
    void elDestinoDelPayloadManda() {
        assertThat(AvisoDestino.de(payload("target", "NEW_PRODUCTS")).target())
                .isEqualTo(AvisoDestino.Target.NEW_PRODUCTS);
        assertThat(AvisoDestino.de(payload("target", "VIEWED_HISTORY")).target())
                .isEqualTo(AvisoDestino.Target.VIEWED_HISTORY);
    }

    @Test
    void productoLlevaSuSlug() {
        AvisoDestino d = AvisoDestino.de(payload("target", "PRODUCT", "productSlug", "camiseta"));
        assertThat(d.target()).isEqualTo(AvisoDestino.Target.PRODUCT);
        assertThat(d.productSlug()).isEqualTo("camiseta");
    }

    @Test
    void productoSinSlugCaeAlBuzon() {
        assertThat(AvisoDestino.de(payload("target", "PRODUCT")).target()).isEqualTo(AvisoDestino.Target.INBOX);
        assertThat(AvisoDestino.de(payload("target", "PRODUCT", "productSlug", " ")).target())
                .isEqualTo(AvisoDestino.Target.INBOX);
    }

    @Test
    void pedidoDeclaradoSinPedidoCaeAlBuzon() {
        assertThat(AvisoDestino.de(payload("target", "ORDER")).target()).isEqualTo(AvisoDestino.Target.INBOX);
    }

    @Test
    void destinoInventadoOSinPayloadCaeAlBuzon() {
        assertThat(AvisoDestino.de(payload("target", "MARTE")).target()).isEqualTo(AvisoDestino.Target.INBOX);
        assertThat(AvisoDestino.de(null).target()).isEqualTo(AvisoDestino.Target.INBOX);
        assertThat(AvisoDestino.de(Map.of()).target()).isEqualTo(AvisoDestino.Target.INBOX);
    }
}
