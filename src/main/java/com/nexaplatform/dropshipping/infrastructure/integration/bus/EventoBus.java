package com.nexaplatform.dropshipping.infrastructure.integration.bus;

/**
 * Temas del bus de integración y versión de sus mensajes.
 *
 * <p>El bus es una cuarta instancia de Redpanda, aparte de las tres de entorno.
 * Aquí publica preproducción el catálogo ya certificado, y de aquí consumen
 * producción y —más adelante— el repartidor de webhooks hacia los clientes con
 * plan de pago.
 *
 * <p>Ningún entorno consume del Kafka interno de otro: eso rompería el
 * aislamiento que hace que una prueba en preproducción no pueda tocar la tienda.
 */
public final class EventoBus {

    /** Categorías, antes que los productos: un producto sin su categoría llega huérfano. */
    public static final String CATEGORIA_PUBLICADA = "catalogo.categoria.publicada";
    /** Un producto marcado como verificado en preproducción. */
    public static final String PRODUCTO_CERTIFICADO = "catalogo.producto.certificado";
    /** Un producto que deja de estar certificado o se retira del catálogo. */
    public static final String PRODUCTO_RETIRADO = "catalogo.producto.retirado";
    /**
     * Donde acaban los mensajes que no se han podido aplicar tras varios intentos.
     *
     * <p>Sin él, un solo mensaje ilegible o un producto que siempre falla bloquearían la partición
     * para siempre: el consumidor lo reintentaría sin fin y ningún producto posterior llegaría a la
     * tienda. Apartándolo aquí, la propagación sigue y el mensaje queda entero para repescarlo.
     */
    public static final String DESCARTES = "catalogo.descartes";

    /**
     * Versión del formato de los mensajes.
     *
     * <p>Viaja dentro de cada evento. Un consumidor que reciba una versión que no
     * entiende debe rechazarla y avisar, nunca adivinar: el catálogo mal
     * interpretado se traduce en productos mal publicados en la tienda.
     */
    /**
     * Versión del contrato. 3 desde el 25-sep-2026: el recargo dejó de viajar como {@code surchargeCny}
     * (importe en yuanes) y pasa a viajar como {@code surchargePct} (porcentaje sobre el coste), tanto
     * el del producto como el de cada tramo. La 2 fue el mismo cambio para el margen interno, que dejó
     * de ser {@code ivaCny}.
     *
     * <p><b>Versión 4 (19-nov-2026):</b> la ficha del producto es el estado COMPLETO de preproducción y por
     * eso manda entera: un campo aduanero o un peso vacío vacía el de destino, un {@code NONE} de batería no se
     * sustituye por el perfil de la categoría, cada variante lleva su {@code active} y el producto
     * PAUSED/ARCHIVED sale como retirada. Lo que el destino no recibe en el mensaje (reseñas de compradores,
     * listados de tienda, stock de almacén, señales) ya no se borra al re-anunciar. Para leer un mensaje
     * de la 3 o anterior el consumidor sigue el comportamiento antiguo ({@code OrigenDeFicha.BUS_ANTERIOR}):
     * por eso SÍ mira la versión, pero solo para eso.
     *
     * <p>El consumidor no RECHAZA ninguna versión, y es a propósito: aplica la ficha con el importador de la carga
     * masiva, que entiende los campos viejos y los nuevos y convierte el importe a porcentaje contra el
     * precio de la propia fila. Así los eventos de las versiones anteriores que siguen en el tema —30
     * días de retención— se consumen sin tocar nada y sin mover ningún precio. La versión está para que
     * quede escrito cuándo cambió la forma, no para rechazar nada.
     */
    public static final int VERSION = 4;

    private EventoBus() {
    }
}
