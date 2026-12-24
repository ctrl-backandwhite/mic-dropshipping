# catalog

Producto, variantes, categorías, proveedor, imágenes, traducción, índice de búsqueda y bus de catálogo.

- **Usa:** `common`, `currency`, `identity`, `messaging`.
- **Ofrece:** `ProductEntity` y sus repositorios, `CatalogUseCase`, `PricedAmount`.
- **Pide a otros** (interfaces de `application/port`): `ProductPricing` (precio de venta) y `PriceInvalidation` (avisar de que un precio ha cambiado).
- **Recursos:** `opensearch/products-index.json`.

Probarlo solo: `mvn test -pl catalog -am -Dtest='com.nx036.dropshipping.catalog.**' -Dsurefire.failIfNoSpecifiedTests=false`
