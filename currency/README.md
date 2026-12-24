# currency

Divisas, su cambio diario y la moneda en que se enseña un precio.

- **Usa:** `common`.
- **Ofrece:** `CurrencyRateService` y los tipos de `domain/money`.
- **Pide a otros** (interfaces de `application/port`): nada.

Probarlo solo: `mvn test -pl currency -am -Dtest='com.nx036.dropshipping.currency.**' -Dsurefire.failIfNoSpecifiedTests=false`
