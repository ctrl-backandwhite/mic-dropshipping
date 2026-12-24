package com.nx036.dropshipping.messaging.application.notifications;

import java.util.Map;

/**
 * Adónde lleva tocar un aviso: el valor de {@code data.target} del push. CONTRATO FIJO con la app y el panel.
 *
 * <p>El destino lo declara quien crea el aviso en {@code payload.target} (y {@code payload.productSlug}); si no
 * lo declara, se deduce del pedido. Un destino inventado o incompleto —{@code PRODUCT} sin slug,
 * {@code ORDER} sin pedido— cae a {@link Target#INBOX}: la app abre el buzón en vez de una pantalla rota.
 *
 * @param target      a dónde ir
 * @param productSlug solo con {@link Target#PRODUCT}
 */
public record NoticeTarget(Target target, String productSlug) {

    /** Los destinos admitidos; el nombre es el contrato. */
    public enum Target {
        PRODUCT,
        VIEWED_HISTORY,
        NEW_PRODUCTS,
        ORDER,
        APP_UPDATE,
        INBOX
    }

    private static final NoticeTarget MAILBOX = new NoticeTarget(Target.INBOX, null);

    /** El destino de un aviso a partir de su payload. */
    public static NoticeTarget de(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            return MAILBOX;
        }
        Object declared = payload.get("target");
        Target target = declared == null ? null : parse(declared.toString());
        if (target == null) {
            return hasOrder(payload) ? new NoticeTarget(Target.ORDER, null) : MAILBOX;
        }
        return switch (target) {
            case PRODUCT -> {
                Object slug = payload.get("productSlug");
                yield slug == null || slug.toString().isBlank()
                        ? MAILBOX
                        : new NoticeTarget(Target.PRODUCT, slug.toString().trim());
            }
            case ORDER -> hasOrder(payload) ? new NoticeTarget(Target.ORDER, null) : MAILBOX;
            default -> new NoticeTarget(target, null);
        };
    }

    private static boolean hasOrder(Map<String, Object> payload) {
        Object order = payload.get("orderId");
        return order != null && !order.toString().isBlank();
    }

    private static Target parse(String value) {
        try {
            return Target.valueOf(value.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
