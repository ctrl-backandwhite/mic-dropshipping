package com.nx036.dropshipping.messaging.application.notifications;

import java.util.UUID;

/**
 * Ha entrado un aviso nuevo en el buzón de alguien.
 *
 * <p>Se publica al GUARDARLO y lo recoge quien reparte los avisos del sistema operativo. Va por
 * evento y no por llamada directa porque el buzón se escribe desde muchos sitios distintos —mensajes
 * de administración, tickets de soporte, suscripciones, pedidos, campañas, afiliados— y engancharlo en cada
 * uno garantizaba que el siguiente se olvidara.
 *
 * @param avisoId     para que la aplicación pueda abrirlo al tocar la notificación
 * @param eventType   qué ha pasado; de él se deduce la categoría de push (MARKETING / PEDIDO)
 * @param orderId     el pedido al que se refiere el aviso (el {@code payload.orderId} del buzón), o {@code null};
 *                    viaja en el push como {@code data.orderId} para que tocarlo abra el pedido
 * @param target      {@code data.target} del push, ya resuelto (ver {@link NoticeTarget.Target})
 * @param productSlug {@code data.productSlug}, solo con {@code target=PRODUCT}; si no, {@code null}
 */
public record NoticeCreated(UUID userId, UUID noticeId, String titulo, String body, String eventType, String orderId,
        String target, String productSlug) {
}
