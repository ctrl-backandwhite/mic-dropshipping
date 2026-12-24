# storefront

Lo que ve quien visita la tienda: ficha y listado públicos, buscador, reseñas, favoritos, vistos y campañas de novedades.

- **Usa:** `shipping` y lo que ese módulo usa.
- **Ofrece:** `CatalogStorefrontReadService` y `ProductSearchService`.
- **Pide a otros** (interfaces de `application/port`): `CartMath` (las cuentas de la cesta, hechas por el mismo cálculo que el pago).

Probarlo solo: `mvn test -pl storefront -am -Dtest='com.nx036.dropshipping.storefront.**' -Dsurefire.failIfNoSpecifiedTests=false`
