# shipping

Cobertura, tarifas, límites y cotización de los transportistas, reparto en bultos y sus clientes HTTP.

- **Usa:** `pricing` y lo que ese módulo usa.
- **Ofrece:** `ShippingQuoteService`, `FulfillmentRouter`, `ParcelSplitter` y `CustomsDutyLinesService`.
- **Pide a otros** (interfaces de `application/port`): `ShippingCarrier` (a dónde llega y cuánto cobra un transportista).
- **Aquí solo se cotiza.** Emitir y seguir envíos es cosa de quien implementa `FulfillmentProvider`.

Probarlo solo: `mvn test -pl shipping -am -Dtest='com.nx036.dropshipping.shipping.**' -Dsurefire.failIfNoSpecifiedTests=false`
