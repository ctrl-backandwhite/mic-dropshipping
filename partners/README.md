# partners

API de socios, planes de pago, tiendas conectadas, avisos a sistemas externos y programa de afiliados.

- **Usa:** `fulfillment` y lo que ese módulo usa.
- **Ofrece:** `CustomerSubscriptionUseCase`, `PlanLimitService`, `WebhookDispatcherService` y `AffiliateProgramService`.
- **Cumple para otros:** `OrderWebhooks`, `ReferralProgram`, `BuyerShops` y `SubscriptionEvents`, de `orders`.
- **Su API es pública** (`/api/v1/partner/**`): cambiar un campo rompe a quien ya integró. Contrato en `docs/api/INTEGRATION.md`.

Probarlo solo: `mvn test -pl partners -am -Dtest='com.nx036.dropshipping.partners.**' -Dsurefire.failIfNoSpecifiedTests=false`
