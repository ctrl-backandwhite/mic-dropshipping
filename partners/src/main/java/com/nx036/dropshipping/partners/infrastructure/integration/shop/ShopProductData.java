package com.nx036.dropshipping.partners.infrastructure.integration.shop;

import java.math.BigDecimal;

/**
 * Lo único que un conector puede mandar a la tienda de un cliente. Es un tipo propio, y no la entidad del
 * producto, para que el coste, los textos en chino, la fábrica y las direcciones del proveedor no estén ni a
 * mano: la entidad entera acabó publicada así en tiendas ajenas.
 *
 * @param price precio de VENTA, en la divisa de la tienda de destino
 */
public record ShopProductData(String title, String description, String shortDescription, BigDecimal price) {
}
