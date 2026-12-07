package com.nexaplatform.dropshipping.infrastructure.integration.bus;

import java.time.Instant;

/**
 * Un producto que el entorno de destino RECHAZÓ y que preproducción debe saber.
 *
 * <p>Va al tema de descartes con el identificador de origen y el motivo, que es lo único que hace falta
 * para anotarlo en el producto. Hasta ahora en ese tema solo caía una copia cruda de los mensajes que
 * agotaban sus reintentos, sin que nadie la leyera: 146 productos verificados y marcados como anunciados
 * en preproducción no existían en producción, y ningún sitio lo decía.
 *
 * @param externalId identificador de ORIGEN del producto: es lo único que significa lo mismo en los dos entornos
 * @param motivo     por qué se rechazó, con un prefijo estable ({@code ADUANA_INCOMPLETA: …})
 */
public record ProductoDescartado(int version, String evento, String ocurrido, String externalId, String motivo) {

    public static ProductoDescartado de(String externalId, String motivo) {
        return new ProductoDescartado(EventoBus.VERSION, "producto.descartado", Instant.now().toString(), externalId,
                motivo);
    }
}
