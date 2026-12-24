package com.nx036.dropshipping.messaging.application.notifications;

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
class NoticeTargetTest {

    private static Map<String, Object> payload(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void anOrderNoticeOpensTheOrder() {
        NoticeTarget d = NoticeTarget.de(payload("orderId", "abc"));
        assertThat(d.target()).isEqualTo(NoticeTarget.Target.ORDER);
        assertThat(d.productSlug()).isNull();
    }

    @Test
    void thePayloadTargetWins() {
        assertThat(NoticeTarget.de(payload("target", "NEW_PRODUCTS")).target())
                .isEqualTo(NoticeTarget.Target.NEW_PRODUCTS);
        assertThat(NoticeTarget.de(payload("target", "VIEWED_HISTORY")).target())
                .isEqualTo(NoticeTarget.Target.VIEWED_HISTORY);
    }

    @Test
    void productCarriesItsSlug() {
        NoticeTarget d = NoticeTarget.de(payload("target", "PRODUCT", "productSlug", "camiseta"));
        assertThat(d.target()).isEqualTo(NoticeTarget.Target.PRODUCT);
        assertThat(d.productSlug()).isEqualTo("camiseta");
    }

    @Test
    void productWithoutSlugFallsBackToInbox() {
        assertThat(NoticeTarget.de(payload("target", "PRODUCT")).target()).isEqualTo(NoticeTarget.Target.INBOX);
        assertThat(NoticeTarget.de(payload("target", "PRODUCT", "productSlug", " ")).target())
                .isEqualTo(NoticeTarget.Target.INBOX);
    }

    @Test
    void declaredOrderWithoutOrderFallsBackToInbox() {
        assertThat(NoticeTarget.de(payload("target", "ORDER")).target()).isEqualTo(NoticeTarget.Target.INBOX);
    }

    @Test
    void anInventedTargetOrNoPayloadFallsBackToInbox() {
        assertThat(NoticeTarget.de(payload("target", "MARTE")).target()).isEqualTo(NoticeTarget.Target.INBOX);
        assertThat(NoticeTarget.de(null).target()).isEqualTo(NoticeTarget.Target.INBOX);
        assertThat(NoticeTarget.de(Map.of()).target()).isEqualTo(NoticeTarget.Target.INBOX);
    }
}
