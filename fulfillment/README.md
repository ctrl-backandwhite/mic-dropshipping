# fulfillment

Compra al proveedor, almacén de Yunfulfillment, emisión de guías, seguimiento e incidencias, con el panel de pedidos.

- **Usa:** `orders` y lo que ese módulo usa.
- **Ofrece:** `FulfillmentService`, `SupplierPurchaseService`, `ShipmentChannel` y `FulfillmentProviderSelector`.
- **Cumple para otros:** `SupplierPurchases` y `OrderCarriers`, de `orders`.
- **PRE habla con el YunExpress de verdad.** Ninguna prueba debe emitir una guía: se simula el transportista.

Probarlo solo: `mvn test -pl fulfillment -am -Dtest='com.nx036.dropshipping.fulfillment.**' -Dsurefire.failIfNoSpecifiedTests=false`
