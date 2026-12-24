package com.nexaplatform.dropshipping.api.dto.out;

import lombok.Builder;
import lombok.Value;

/** El paquete del carrito tal y como va: lo que factura el transportista, el sitio que queda y lo que se paga de envío. */
@Value
@Builder
public class CartParcelDtoOut {

    /** Peso facturable de todos los paquetes (el real o el volumétrico, según la línea). */
    int weightGrams;

    /** En cuántos paquetes sale. */
    int parcels;

    /** Gramos que caben en el paquete con más sitio. */
    int freeGrams;

    /** Lo que admite un paquete. */
    int capacityGrams;

    boolean freeShipping;

    /** Lo que se paga de envío, ya con la subvención. Estimado para el país de quien compra. */
    String shippingFormatted;

    /** Gramos que se pueden añadir por el mismo precio. Nulo donde cada gramo cuenta o el envío ya es gratis. */
    Integer sameCostGrams;
}
