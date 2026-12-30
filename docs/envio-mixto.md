# Envío mixto: peso volumétrico en el reparto y un canal por clase de bulto

Decisión del titular, 19-dic-2026 (`0.1.0-alpha.6`). Resuelve `SIN_CANAL_ADMISIBLE` en carritos que mezclan mercancía
general y mercancía con batería.

> **Cambiado el 30-dic-2026 (`0.1.0-alpha.36`).** El volumen ya no se calcula apilando alturas, y un pedido que cabe junto no se ofrece
> partido. Manda el apartado «Reparto desde el 30-dic-2026»; el resto se conserva como historia de la decisión del 19-dic.

## Reparto desde el 30-dic-2026

Decisión del titular: un pedido sale en el menor número posible de paquetes de hasta 2 kg.

1. **Peso real:** hasta 2.000 g por paquete (`carrier_channel_limit.max_weight_grams`).
2. **Volumen:** la suma del de cada artículo, con `ParcelBox`. La base es la del artículo mayor; si el alto pasa de 35 cm, la base crece solo
   lo necesario, hasta 60 × 40 cm. Si el alto lo impone un solo artículo, el lado largo encoge (la prenda se dobla). Se tarifa el mayor entre el peso real y el volumétrico.
3. **Peso facturable máximo por destino:** `carrier_shipping_zone.max_billable_grams`. Con 2.000 (el valor inicial) también parte el volumen;
   con más, el volumen solo se cobra. Si hay varias zonas habilitadas para un país, cuenta la menor. Solo se sube cuando `carrier_rate`
   tiene tarifa hasta ese peso en todas las líneas que cotizan ese país: sin tarifa, el destino se quedaría sin envío.
4. **Junto antes que separado:** `FulfillmentRouter.quoteMixed` no ofrece la combinada por batería si junto sale en menos paquetes.
5. Se sigue partiendo por peso, por valor por paquete, y para no mezclar parte del paquete de un proveedor con otro.

La cotización, la aduana, el pedido y la emisión toman el divisor y el tope de `CarrierChannelLimitService.volumeCap(país)`.

Vuelta atrás, sin desplegar: `UPDATE carrier_shipping_zone SET max_billable_grams = 2000;`

## Una sola compra (30-dic-2026, `0.1.0-alpha.37`)

Decisión del titular: el pedido se divide solo cuando es obligatorio, y el comprador no ve la división.

| Quién | Qué recibe |
|---|---|
| Comprador, carrito y pago | Peso, envío, arancel y total. Ni número de paquetes ni `MIXTA`: la opción combinada llega como `CON_BATERIA`, con su código compuesto |
| Comprador, seguimiento | Un solo seguimiento (`BuyerTimeline`): una fase cuando la alcanzan todas las cajas, y la guía de la más retrasada (`OrderWaybills.forBuyer`) |
| Comprador, llegada parcial | «Ya ha llegado parte de tu pedido; el resto está en camino», por correo, aviso y seguimiento |
| Administrador | Cada envío por separado desde que se paga (`AdminOrderChannelService`), con su contenido y el motivo (`SplitReason`). Los previstos salen de `FulfillmentProvider.plannedParcels`, el reparto con el que se emite |

El cobro, la factura, la cancelación y el reembolso son siempre de la compra entera.

## El problema (medido en PRE el 19-dic-2026)

Dos bolsos (HS 420222, 350 g, 280×200×110 mm, sin batería) y dos relojes (HS 910211, 60 g, 120×100×80 mm, con pila) a
España devolvían `SIN_CANAL_ADMISIBLE`:

- Los relojes solo pueden ir por la línea con batería (`THZXR`, `admite_bateria = true`); los bolsos admiten además las
  generales (`ZBZXRPH`, `THPHR`, `DHZXRPH`, más baratas por kilo: 74 ¥/kg frente a 99 ¥/kg).
- El bulto se cotiza con las medidas apiladas (mayor largo × mayor ancho × suma de alturas): 280×200×300 mm / 8000 =
  2.100 g facturables. La tarifa guardada (`carrier_rate`) solo llega a 2.000 g y el reparto en bultos de 2 kg miraba SOLO
  el peso real (760 g), así que no partía.

## Qué cambia

### 1. El reparto cuenta el peso volumétrico (B1)

`ParcelSplitter.Limits` tiene un quinto componente, `volumetricDivisor` (0 = no aplica = comportamiento anterior; los
constructores de 3 y 4 argumentos lo dejan en 0). El peso que se compara con `maxWeightGrams` al colocar una unidad
(`fits`), juntar un grupo (`cabeEntero`) o decidir que viaja sola (`exceedsAlone`) es el **facturable del bulto resultante**:
`max(Σ peso real, ⌈largoMax × anchoMax × Σalto / divisor⌉)`, con la misma geometría que `binOf` (solo cuentan las unidades con
las tres medidas > 0).

| Quién reparte | Divisor |
|---|---|
| Cotización (`ShippingQuoteService`, `OrderUseCaseImpl`) | `nexadrop.envio.divisor-volumetrico-por-bulto` (8000: el más restrictivo de las líneas contratadas) |
| Aduana (`CustomsDutyLinesService.parcelsOf`) y emisión (`YunExpressFulfillmentService.splitOrder`) | El del canal: `CarrierChannelLimitService.resolve(...).divisorDeReparto()` |
| `CartSuggestionService`, 4PX | Sin divisor (0) |

**Desde el 30-dic-2026 todos usan `volumeCap(país)`**: el divisor de `nexadrop.envio.divisor-volumetrico-por-bulto` y el tope del destino.

`divisorDeReparto()` es **el mismo divisor con el que se tarifa** el bulto (`YunExpressFulfillmentService.chargeableWeightGrams`): el
del canal si tiene fila en `carrier_channel_limit` y, si no la tiene (`Origen.GLOBAL`: hoy THZXR, ZBZXRPH y DHZXRPH), el escalar de
configuración (`volumetric-divisor`, 6000). Antes devolvía 0 en GLOBAL y se repartía sin volumétrico lo que luego se tarifaba con él.
4PX reparte con el mismo divisor en la emisión que la aduana y el cobro (`FourPxFulfillmentService.splitOrder`). Si el canal elegido
parte distinto que la cotización, `computeConTope` recotiza (ya lo hacía por el tope de valor declarado).

Con solo esto, 2 bolsos + 2 relojes salen en 2 bultos (`[2 bolsos]`, `[2 relojes]`) que `THZXR` cotiza.

### 2. Reparto por clase (B2) — `SplitByClass`

Función pura: separa las unidades con batería y sin ella, aplica `ParcelSplitter.split` a cada clase (con los límites de SU
canal) y devuelve primero los bultos generales y después los de batería. Orden fijo = `sequenceNo` estable entre reintentos.
La clase de un bulto es `BATERIA` si `spec.withBattery()`. Se usa igual en cotización (`ParcelAggregator.bultosPorClase`),
aduana (`parcelsOf` con plan) y emisión (`splitOrder` con plan), y solo cuando el plan del pedido es dividido.

### 3. Cotización (B3) — `FulfillmentRouter.cotizarMixto`

Para un carrito que **mezcla** las dos clases (`ParcelAggregator.hayMezcla()`), la cotización ofrece dos familias:

- **Junto** (como siempre): una línea común a todos los bultos repartidos juntos. Con el volumétrico será `THZXR`.
- **Dividido**: cada línea general G (tras `sinLineasDeBateriaSiHayOtra`) combinada con la opción con batería más barata B del
  **mismo transportista** → opción con código compuesto `G+B` (`THPHR+THZXR`), importe = suma, plazo = el del bulto más lento,
  `lineType = MIXTA` y `componentes = [G, B]`. Solo para transportistas que declaran `allowsSplitShipment()` (hoy YunExpress;
  4PX emite con un solo canal por pedido y no recibe combinadas). Nunca se combina una línea consigo misma.

Las combinadas se construyen antes del recorte y se deduplican por plazo **aparte** de las comunes (una combinada que prometa
el mismo plazo que una común es otra cosa: dos guías). El recorte por precio (`max-shipping-options`) garantiza que sobreviva
al menos una de cada familia. Un carrito sin mezcla no pasa por aquí: comportamiento idéntico al anterior.

### 4. El pedido guarda su plan (B4)

Liquibase `v212`: tabla `order_shipping_group(id, order_id, clase GENERAL|BATERIA, carrier, channel_code, channel_name,
amount_cents, created_at)`, única por `(order_id, clase)`, solo con filas en pedidos divididos. `Order.shippingChannelCode` /
`shippingChannelName` quedan con el canal del grupo GENERAL y `shippingCarrier` con el transportista común: todo lo que solo
mira el pedido sigue funcionando. `ShippingOptionResolver` casa por código y transportista, así que acepta el código
compuesto sin cambios. `OrderUseCaseImpl.recordShipping` guarda los grupos (código, nombre e importe de cada componente).

### 5. Cobro (B5) — `CheckoutTotalsService`

`Envio` lleva el `ShippingPlan` (transportista + canal general + canal de batería; nulo = junto). `computeConTope`:

- reparte con `SplitByClass` cuando hay plan (y pide a la aduana los límites de cada canal);
- comprueba `rechazoPorValor` con la línea de CADA grupo (`CarrierContractService.rechazoPorValor` también entiende el código
  compuesto);
- recotiza si el reparto cambia, y casa la opción por código compuesto (`optionOf`).

El régimen fiscal no cambia (mismo transportista). Derechos de 5 € por partida y bulto, como hoy. Vista previa
(`CheckoutPreviewService`) y cobro (`OrderUseCaseImpl`) pasan por las mismas funciones.

### 6. Emisión (B6) — `YunExpressFulfillmentService`

Con plan dividido, `splitOrder` usa `SplitByClass` con los límites de cada canal; `channelFor(order, bin)` da el canal de la
clase del bulto (en `product_code` de la guía y de `order_shipment`); `tarifasDeLosBultos` tarifa cada bulto por el suyo;
`ShipmentChannel.exige/verifica(pedido, emisor, bulto, canal)` comprueba cada bulto contra SU canal; `verificaPedido` mira cada
clase contra su grupo. El plazo del pedido es el del bulto más lento (`FulfillmentService`). `AdminOrderChannelService` ya no marca
como discrepancia que el bulto de batería salga por la línea del grupo de batería, y `ShipmentChannel.lineType` devuelve
`MIXTA` para un pedido dividido.

## Contrato de la API

- `MIXTA` es un valor interno y del panel. Al comprador la opción le llega como `CON_BATERIA` (desde `0.1.0-alpha.37`).
- El `code` de una opción mixta es compuesto, `GENERAL+BATERIA` (`THPHR+THZXR`). El cliente lo devuelve tal cual en
  `shippingOptionCode` junto con `shippingCarrier`; no hay que interpretarlo.
- El pedido sigue mostrando `shippingChannelCode`/`shippingChannelName` (los del grupo general). Las guías (`shipments[]`) llevan
  `productCode` de cada bulto: es ahí donde se ve qué línea llevó cada uno.

## Configuración

| Propiedad | Defecto | Qué es |
|---|---|---|
| `nexadrop.envio.divisor-volumetrico-por-bulto` | `8000` | Divisor con el que la cotización parte por volumen. 0 = sin volumétrico (como antes) |

## Pruebas

`ParcelSplitterTest` (volumen), `SplitByClassTest`, `FulfillmentRouterTest` (mixto), `ShippingQuoteServiceTest`,
`CheckoutTotalsSplitPlanTest`, `YunExpressSplitOrderTest`, `ShipmentChannelTest`, `MixedDispatchGroupsTest` y la IT
`MixedShippingIT` (cotización → pedido → `order_shipping_group` por HTTP y con Postgres real; clase propia porque necesita un
transportista doble con canales reales, que `CheckoutFlowIT` —con el simulado— no tiene).

## Revisión de seguridad (19-dic-2026)

- **Proveedor que cruza las dos clases → no se ofrece la división** (decisión del titular). Con un proveedor que cruza las clases
  (A: bolso + reloj) y otro con solo mercancía general (B: bolso), el reparto por clase dejaría un pedido de almacén `mixto`
  («varios paquetes → varias guías», que el almacén no prepara). `SplitByClass.dejaPedidoMixto` lo detecta reutilizando
  `DispatchGroups.agrupa` (un paquete de entrada por proveedor, `Unit.grupo`); `ParcelAggregator.allowsSplit` lo aplica en la
  cotización (no se generan combinadas: solo el envío junto) y `ShippingOptionResolver.exigeLaCombinadaPedida` en el cobro y en la
  vista previa: un código compuesto que la cotización no ofrece se rechaza con `SHIPPING_NOT_AVAILABLE`, no cae a otra opción.
- **`computeConTope` falla cerrado:** si al recotizar desaparece la opción elegida, ya no se cae a «la más barata». Se exige el mismo
  código y transportista (y, en una combinada, los mismos componentes); si no, `SHIPPING_NOT_AVAILABLE`.
- **La vista previa conserva la otra familia** de opciones (combinadas / envío junto) cuando la recotización solo trae la elegida.
- **`coincideConElCanal`** compara el bulto con el canal del grupo de SU clase (la clase sale de lo que lleva: `ShipmentChannel.claseDeLineas`).
- **Margen conocido del tope de valor declarado.** `SplitByDeclaredCap.aplica` atribuye el porte a cada bulto por su PESO (la
  tarifa por bulto solo se conoce al cotizar, y la función tiene que ser idéntica en el cobro y en la emisión); el valor declarado
  final de la guía lo reparte por tarifa de su canal. Un bulto puede quedar, por esa diferencia, algo por encima o por debajo del
  tope respecto de lo que decidió el reparto. No se cambia el contrato de la función: sería pasarle tarifas que el cobro no tiene
  en la primera vuelta. Pendiente, si el titular quiere afinarlo.

## Limitaciones abiertas

- **Pedido de almacén `mixto` en el envío junto.** El reparto de siempre (sin clases) no se ha tocado; el caso cruzado solo se evita
  en la combinada. Caracterizado en `MixedDispatchGroupsTest`.
- 4PX no recibe combinadas (`allowsSplitShipment()` falso): emite con un único canal por pedido.
- El panel de pedidos no pinta aún los grupos (`order_shipping_group`); las guías sí llevan su `productCode`.
