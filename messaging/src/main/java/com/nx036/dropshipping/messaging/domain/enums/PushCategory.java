package com.nx036.dropshipping.messaging.domain.enums;

/**
 * A qué interruptor de la app pertenece un aviso: «ofertas y novedades» ({@link #MARKETING}) o «mis pedidos»
 * ({@link #PEDIDO}). Se DEDUCE del tipo de evento del aviso, así que no hay columna que mantener ni forma de
 * que un aviso guardado y su categoría se desincronicen.
 *
 * <p>Lo que no es ni lo uno ni lo otro (respuestas de soporte, planes, mensajes dirigidos) devuelve
 * {@code null}: no depende de ningún interruptor y sale siempre. Los correos de seguridad (bienvenida, acceso,
 * contraseña, baja) ni siquiera entran en el buzón.
 */
public enum PushCategory {

    MARKETING,
    PEDIDO;

    private static final String ORDER_PREFIX = "ORDER_";
    private static final String AFFILIATE_PREFIX = "AFFILIATE_";

    /**
     * La categoría de un tipo de evento, o {@code null} si no pertenece a ninguna.
     *
     * <p>{@code ADMIN_BROADCAST} es marketing: es el envío masivo del panel, y mandarlo como push a quien dio de
     * baja la publicidad infringiría su baja. {@code ADMIN_MESSAGE} (a una sola persona) no lo es.
     */
    public static PushCategory ofType(String eventType) {
        if (eventType == null || eventType.isBlank()) {
            return null;
        }
        if (eventType.startsWith(ORDER_PREFIX)) {
            return PEDIDO;
        }
        if (eventType.startsWith(AFFILIATE_PREFIX)) {
            return MARKETING;
        }
        return switch (eventType) {
            case "NEW_PRODUCTS", "VIEWED_PRODUCTS", "PROMOTION_STARTED", "ADMIN_BROADCAST" -> MARKETING;
            default -> null;
        };
    }
}
