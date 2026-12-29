# Valor declarado al transportista (19-dic-2026)

## El problema

YunExpress liquida el IVA de la UE (prepago V1) y el 33,5 % de México **solo sobre el valor declarado**. Hasta la alpha.4
se declaraba la mercancía a precio de lista (sin descuento), mientras que al comprador se le cobra el impuesto sobre
mercancía neta + porte cobrado + derechos cobrados (5 EUR por partida arancelaria y bulto en la UE).

Comprobado en el OMS el 19-dic-2026 con NX-1796735158-7081 (botas a España): subtotal 795, descuento 0,
`shipping_cents` 2142 (= porte 1599 + derechos 543); YunExpress cobró 增值税 1,67 $ = 21 % de 7,95.

## La regla (decisión del titular, art. 78 de la Directiva del IVA)

El valor declarado es lo que paga el comprador **sin el propio impuesto**: `subtotal − descuento + shipping_cents`
(= `total − tax`), repartido por bulto y por partida. Implementado en `OrderDeclaredValue` (función pura):

| Concepto | Reparto |
|---|---|
| Mercancía | descuento prorrateado entre unidades por su valor; cada bulto lleva la mercancía neta de sus unidades |
| Derechos (`arancel_cobrado`) | a partes iguales entre TODAS las partidas de todos los bultos; cada partida lo suma a SU línea |
| Porte (`porte_cobrado`) | entre bultos en proporción a la tarifa de cada uno (tabla guardada del canal) y, sin tarifa, por peso; dentro del bulto, entre líneas por su mercancía |
| Unitario | total de línea / unidades, **redondeado hacia arriba** al céntimo (nunca se declara menos de lo cobrado) |

Botas: 795 + 1599 + 543 = **2937** declarado.

Solo donde el transportista cobra sobre lo declarado: `CustomsValuationService.reglaDeDeclarado(país)` →
UE con `vat_prepay_service_code = 'V1'` y **México**. En el resto, mercancía neta de descuento sin añadidos.

### AE, SA y CA: no incluidos

`schema-v149` dice que prepagan Emiratos (5 % «del valor declarado», tope 270 USD), Arabia Saudí (15 % + 34 RMB, valor
5–260 USD) y Canadá (18 % «del valor declarado», tope 99 USD), pero solo para México hay cita literal del contrato
(«依据客户申报的产品价值收取33.5%的税金») y para los otros tres no hay tope por paquete fiable. Declarar de más donde no
hace falta sobrepaga impuesto y, con topes como los 99 USD de Canadá, partiría bultos sin motivo. **Pendiente de confirmar
con YunExpress**; si lo confirman basta añadirlos en `reglaDeDeclarado` con su tope.

## El tope por bulto y la circularidad

El transportista rechaza un bulto cuyo valor declarado alcanza su tope (UE: `min(150 EUR, 155 USD)` desde
`country_customs_rule.carrier_max_*`; México: 300 USD, constante `TOPE_MEXICO_USD_CENTS`). Con porte y derechos añadidos un bulto
puede llegar al tope aunque la mercancía no: se **parte** (nunca se bloquea la compra) y el bulto extra paga su porte y sus 5 EUR.

El valor declarado de un bulto depende del porte y los derechos, y estos del número de bultos:

* `SplitByDeclaredCap.aplica(bultosPorPeso, tope, descuento, porteCobrado, arancelCobrado)` es pura y parte SIEMPRE del
  reparto por peso. El porte se atribuye por peso (la tarifa por bulto solo se conoce al cotizar) y los derechos por partidas.
* **Checkout** (`CheckoutTotalsService.computeConTope`, usado por el cobro y por la vista previa): itera «reparte con los totales
  conocidos → recotiza los bultos resultantes → recalcula derechos» hasta que el reparto no cambia (tope de 5 vueltas).
  Guarda en el pedido los totales de la última vuelta.
* **Emisión** (`YunExpressFulfillmentService.splitOrder`): aplica la misma función con `porte_cobrado_cents` y
  `arancel_cobrado_cents` guardados → reproduce el reparto cobrado.

Residuo conocido: el test del tope usa el porte por peso, y la declaración final el porte por tarifa; si divergieran, un bulto podría
quedar unos céntimos por encima/debajo del tope. En ese caso el transportista lo rechazaría en la creación de guía (falla
permanente visible en el panel), no se pierde dinero en silencio.

## El descuento por la compra (v211, 19-dic-2026)

La subvención del arancel (`duty_user_eur`) va dentro del precio de cada unidad; la aduana cobra 5 EUR por partida y bulto.
Lo que sobra de la bolsa tras pagar el arancel real (`CheckoutTotals.descuentoCompraCents`) se descuenta antes del IVA y se
**suma a `discount_cents`** (además se guarda en `descuento_compra_cents` para desglosarlo). Como el valor declarado reparte el
descuento del pedido entre las unidades, lo declarado sigue siendo lo que paga el comprador sin impuestos. En
`computeConTope` el descuento por la compra entra en el reparto por tope igual que el porte y el arancel supuestos, de modo
que no se parte un bulto que, con el descuento, queda por debajo del tope. La primera vuelta supone la bolsa entera como
descuento (y porte y arancel a cero), así que lo declarado arranca por debajo del real y el reparto sigue siendo monótono.
El umbral de 150 EUR del checkout se mide sobre la mercancía con el descuento ya restado, como la declaración.

## Pedidos anteriores a la v210

`porte_cobrado_cents` y `arancel_cobrado_cents` son NULL: `arancel = min(customs_duty_cents, shipping_cents)`,
`porte = shipping_cents − arancel`.

## 4PX

No se toca (apagado en producción). Sigue usando `lineasDeBulto(order, bin)` sin valor repartido. Tiene un fallo de índice de
líneas conocido (`FourPxFulfillmentService` ~793-808 y ~1335-1350) que no se corrige aquí.

## Pedido dividido por clase (19-dic-2026)

Cuando el pedido viaja DIVIDIDO (bolsos por una línea general y relojes con pila por la de batería, `docs/envio-mixto.md`), el
valor declarado y el reparto del porte se calculan **bulto a bulto con el mismo reparto por clase** (`SplitByClass`), y el
porte de cada bulto se tarifa con el canal de SU clase (`order_shipping_group`). Las reglas de arriba no cambian: lo que cambia es
qué bultos hay y qué tarifa lleva cada uno.

## Los topes se miden en NETO (19-dic-2026, 0.1.0-alpha.8)

Petición del titular: «los 150 euros se deben contar considerando el Descuento por tu compra, para hacer el cálculo y dividir
los paquetes». El valor de cada bulto contra el que se mide la franquicia del derecho fijo, el tope del contrato del transportista
y el tope de valor declarado es **lo que el comprador paga por la mercancía**: precio de lista menos su parte del descuento total
del pedido (cupón o referido + descuento por la compra, que ya va sumado en `discount_cents`).

- **Una sola función:** `OrderDeclaredValue.unidadesNetas(unidades, descuento)` prorratea el descuento entre las unidades con
  el mismo resto mayor que la declaración. `CustomsDutyLinesService.parcelsOf(..., descuento, ...)` (cobro) y
  `OrderDeclaration.unitsOf(order)` (emisión, con `order.getDiscountCents()`) la aplican, así que cobro y emisión reparten
  igual. Quien recibe unidades ya netas pasa descuento 0 a lo que descuenta por su cuenta (`SplitByDeclaredCap.aplica`,
  `OrderDeclaration.valorDeclarado`): restarlo dos veces declararía de menos.
- **Ejemplo:** diez relojes de 15,50 con 5,00 de subvención por unidad a España. Bruto 155 (> 150) pero neto 110: la partida se
  cuenta, el arancel es 5 y el descuento por la compra 45 (antes: arancel 0 y descuento 50).
- **Convergencia.** El descuento por la compra depende de si la partida se cuenta, y esto de cuánto es el neto. `computeConTope`
  itera hasta que ni el reparto ni el descuento cambian: el descuento supuesto es el real. Hay oscilación solo si la iteración
  vuelve a un ESTADO DE ENTRADA ya visto (descuento supuesto, porte, arancel y bultos cotizados); un cambio de reparto con el mismo
  descuento sigue iterando (el porte y los derechos suponen otra cosa en la vuelta siguiente), que es lo que parte un bulto al
  llegar al tope. **Lo cobrado es siempre un estado convergido**: si oscila (197 de lista y 50 de bolsa: contar la partida deja
  152 > 150 y no contarla 147) o no converge en 8 vueltas, el pedido no se cobra. La oscilación se rechaza con el error de la
  franquicia (`CUSTOMS_THRESHOLD_EXCEEDED`, «reduce el carrito por debajo de ese importe»), que es lo que el comprador puede hacer;
  no converger se rechaza con `SHIPPING_NOT_AVAILABLE`. Antes se cobraba el estado «con la partida contada» guardando otro
  descuento, y la emisión repartía con ese otro.
- **Contrato del transportista.** El tope es POR BULTO y en NETO, y se comprueban TODOS los bultos (máximos y mínimos: 4PX US 1,
  MA 5, ZA 5), como hace la emisión (`ShipmentChannel.verifica`). El filtro previo de opciones
  (`CheckoutTotalsService.opcionesQueNoAdmitenElValorPorBulto`, en cobro, vista previa y recotización) reparte con el descuento ya
  conocido (cupón o referido) y mide cada bulto, SIN restar la bolsa del arancel: el descuento por la compra solo se sabe al
  calcular los totales. Puede por eso dejar pasar una opción cuyo bulto pequeño incumple un mínimo una vez descontada la bolsa, y
  entonces `compute` bloquea el pedido ANTES de cobrar; no se reintenta con otra opción (variante mínima aceptada: nunca se cobra
  lo que la emisión rechazaría).
- **4PX** declara por bulto y por línea con `valorDeclarado`/`lineasDeBulto`, como YunExpress (solo la mercancía neta, sin porte ni
  derechos: 4PX no cobra sobre lo declarado).
- **Distintivo del catálogo.** Sus líneas llevan valor 0 a propósito (no hay carrito con precios), así que la franquicia no
  interviene y no cambia.

## División por valor (29-dic-2026, 0.1.0-alpha.35)

Sustituye a lo dicho arriba sobre cómo se parte y cuándo se bloquea.

- **Más de 150 EUR a la UE se divide** (`OverThresholdPolicy.SPLIT`). La franquicia se mide en el paquete que más vale, no en el pedido.
  Lo decidió el titular sabiendo que la norma mide por envío y que la aduana puede sumar los paquetes de un mismo pedido. Para
  deshacerlo basta devolver `over_threshold_policy` a `BLOCK`.
- **Solo se bloquea** el pedido con un artículo que él solo llega al tope con su porte y su arancel (`customsBlockedByItem`).
- **Cómo se reparte:** `SplitByDeclaredCap` vuelve a repartir TODO el pedido con un límite de mercancía por bulto y lo baja hasta que
  ninguno llega al tope declarado. Respeta proveedor, clase y peso.
- **Convergencia:** en el checkout ese límite solo baja, nunca sube, y si los estados se repiten se aprieta 1/50. Se guarda en
  `customer_order.max_parcel_value_cents` (0 = sin límite; nulo = pedido anterior a la v224, que se deduce como antes).
- **Emisión:** YunExpress y 4PX piden los bultos a `OrderDeclaration.chargedParcels`, que reparte con el límite guardado.
- **Comprobado** con 30.000 carritos simulados: ninguna unidad perdida, ningún bulto al tope ni con más de 2 kg, y lo declarado suma
  lo cobrado.
- **El descuento por la compra paga primero el arancel**, pero solo al enseñarlo (`OrderAmounts`): lo guardado y lo declarado no cambian.

## Certificación de las guías desde el checkout (20-dic-2026)

`WaybillsFromCheckoutIT` recorre checkout real → pedido PAGADO → `forward` admin → `FulfillmentService.createShipment` con
la clase real `YunExpressFulfillmentService` y el `YunExpressClient` real contra un servidor HTTP local que captura el
cuerpo de `/v1/order/package/create` (la URL base es 127.0.0.1; nunca llega a YunExpress). Cubre: subvención con bruto > 150 y
neto < 150 (1 guía), 2 bultos por peso, 2 bultos por tope de valor, mixto G+B (una guía por canal de clase) y México. Afirma
nº de guías = bultos cobrados, canal, valor declarado por bulto y en suma (= `total − IVA`, a lo sumo 1 céntimo por unidad de más
por el redondeo hacia arriba), cantidades por partida, IVA liquidable sobre lo declarado = IVA cobrado, V1 en la UE y no en México,
peso, dirección con piso, PID.

Nota: la franquicia de 150 EUR (política BLOCK) se mide sobre el pedido ENTERO, así que el reparto por valor solo se da cuando el neto
queda bajo 150 EUR y el neto + porte + derechos pasa de 155 USD.
