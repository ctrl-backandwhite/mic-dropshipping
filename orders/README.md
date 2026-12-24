# orders

Carrito, resumen de compra, cobro, pedido, factura, reembolso y monedero.

- **Usa:** `storefront` y lo que ese módulo usa.
- **Ofrece:** `OrderUseCase`, `PaymentUseCase`, `WalletUseCase`, `CheckoutTotalsService`, `InvoiceService` y `StripeService`.
- **Pide a otros** (interfaces de `application/port`): `SupplierPurchases` (compra al proveedor), `OrderCarriers` (régimen fiscal del
  transportista), `OrderWebhooks`, `ReferralProgram`, `BuyerShops` y `SubscriptionEvents`.
- **Se llaman dentro de la transacción del pedido.** Si la compra al proveedor no se puede apuntar, el cobro tampoco se confirma: no
  se deben pasar a eventos.

Probarlo solo: `mvn test -pl orders -am -Dtest='com.nx036.dropshipping.orders.**' -Dsurefire.failIfNoSpecifiedTests=false`
