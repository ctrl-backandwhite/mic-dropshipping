package com.nx036.dropshipping.catalog.api.dto.in;

import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

/**
 * Las imágenes que se quitan de una vez.
 *
 * <p>Existe porque quitarlas de una en una no escala: el borrado individual reindexa el producto
 * ENTERO en cada llamada, y el panel mandaba además una petición HTTP por foto, en serie. Vaciar la
 * tira de detalle de una ficha con doce imágenes eran doce viajes y doce reindexados del mismo
 * producto. Con una lista basta un viaje, un vaciado de la colección y UN reindex al final.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DeleteProductImagesDtoIn {

    @NotEmpty
    private List<UUID> imageIds;
}
