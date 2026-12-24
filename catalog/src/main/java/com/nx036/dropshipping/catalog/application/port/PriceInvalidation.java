package com.nx036.dropshipping.catalog.application.port;

import java.util.Collection;
import java.util.UUID;

/** Avisa de que ha cambiado algo que va dentro de un precio o de una ficha. Lo atiende el módulo de precios. */
public interface PriceInvalidation {

    /** Tira ya todos los precios guardados, aquí y en las demás réplicas. */
    void invalidateEverywhere();

    /** Tras el commit avisa a las demás réplicas de que han cambiado todos los precios. */
    void publishAfterCommit();

    /** Para quien edita un producto: tras el commit tira sus precios, y las fichas y listados. */
    void invalidateProductAfterCommit(UUID productId);

    /** Para lo que va en la ficha sin ser un precio, como la dirección de una imagen. */
    void invalidateProductSheets();

    /** Para los lotes: solo anota qué ha cambiado; el aviso sale agrupado. */
    void recordPriceChange(Collection<UUID> products);
}
