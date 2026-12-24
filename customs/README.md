# customs

Reglas aduaneras por país, IVA, partidas declaradas y servicios de almacén que entran en el precio.

- **Usa:** `catalog` y lo que ese módulo usa.
- **Ofrece:** `CustomsValuationService`, `CountryTaxService`, `DeclarationLine` (con qué clave y descripción se declara algo) y `DutyParcel`.
- **Pide a otros** (interfaces de `application/port`): nada propio; avisa de un cambio de precio con `PriceInvalidation`, de `catalog`.

Probarlo solo: `mvn test -pl customs -am -Dtest='com.nx036.dropshipping.customs.**' -Dsurefire.failIfNoSpecifiedTests=false`
