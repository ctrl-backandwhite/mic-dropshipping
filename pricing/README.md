# pricing

El precio de venta: margen, reglas, promociones, cupones, subsidios y mayoreo.

- **Usa:** `customs` y lo que ese módulo usa.
- **Ofrece:** `PricingService`, `MarginService`, `PromotionService` y `ProductSubsidyService`.
- **Pide a otros** (interfaces de `application/port`): nada.
- **Antes de tocar un precio:** `.claude/rules/precio-y-margen.md`.

Probarlo solo: `mvn test -pl pricing -am -Dtest='com.nx036.dropshipping.pricing.**' -Dsurefire.failIfNoSpecifiedTests=false`
