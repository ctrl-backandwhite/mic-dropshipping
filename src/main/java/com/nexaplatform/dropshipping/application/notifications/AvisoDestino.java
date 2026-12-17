package com.nexaplatform.dropshipping.application.notifications;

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
public record AvisoDestino(Target target, String productSlug) {

    /** Los destinos admitidos; el nombre es el contrato. */
    public enum Target {
        PRODUCT, VIEWED_HISTORY, NEW_PRODUCTS, ORDER, APP_UPDATE, INBOX
    }

    private static final AvisoDestino BUZON = new AvisoDestino(Target.INBOX, null);

    /** El destino de un aviso a partir de su payload. */
    public static AvisoDestino de(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            return BUZON;
        }
        Object declarado = payload.get("target");
        Target target = declarado == null ? null : parse(declarado.toString());
        if (target == null) {
            return tienePedido(payload) ? new AvisoDestino(Target.ORDER, null) : BUZON;
        }
        return switch (target) {
            case PRODUCT -> {
                Object slug = payload.get("productSlug");
                yield slug == null || slug.toString().isBlank()
                        ? BUZON
                        : new AvisoDestino(Target.PRODUCT, slug.toString().trim());
            }
            case ORDER -> tienePedido(payload) ? new AvisoDestino(Target.ORDER, null) : BUZON;
            default -> new AvisoDestino(target, null);
        };
    }

    private static boolean tienePedido(Map<String, Object> payload) {
        Object pedido = payload.get("orderId");
        return pedido != null && !pedido.toString().isBlank();
    }

    private static Target parse(String valor) {
        try {
            return Target.valueOf(valor.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
