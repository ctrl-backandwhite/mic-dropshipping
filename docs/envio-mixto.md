# Envío mixto: peso volumétrico en el reparto y un canal por clase de bulto

Decisión del titular, 19-dic-2026 (`0.1.0-alpha.6`). Resuelve `SIN_CANAL_ADMISIBLE` en carritos que mezclan mercancía
general y mercancía con batería.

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
`max(Σ peso real, ⌈largoMax × anchoMax × Σalto / divisor⌉)`, con la misma geometría que `binDe` (solo cuentan las unidades con
las tres medidas > 0).

| Quién reparte | Divisor |
|---|---|
| Cotización (`ShippingQuoteService`, `OrderUseCaseImpl`) | `nexadrop.envio.divisor-volumetrico-por-bulto` (8000: el más restrictivo de las líneas contratadas) |
| Aduana (`CustomsDutyLinesService.parcelsOf`) y emisión (`YunExpressFulfillmentService.splitOrder`) | El del canal: `CarrierChannelLimitService.resolve(...).divisorDeReparto()` |
| `CartSuggestionService`, 4PX | Sin divisor (0) |

`divisorDeReparto()` es el divisor del canal **si está sembrado** en `carrier_channel_limit`; con el escalar de reserva
(`Origen.GLOBAL`, 6000) devuelve 0, porque ese valor no describe ninguna línea contratada y partir con él cambiaría pedidos
que hoy salen bien (el `BPA` del sandbox). Si el canal elegido parte distinto que la cotización, `computeConTope` recotiza
(ya lo hacía por el tope de valor declarado).

Con solo esto, 2 bolsos + 2 relojes salen en 2 bultos (`[2 bolsos]`, `[2 relojes]`) que `THZXR` cotiza.

### 2. Reparto por clase (B2) — `RepartoPorClase`

Función pura: separa las unidades con batería y sin ella, aplica `ParcelSplitter.split` a cada clase (con los límites de SU
canal) y devuelve primero los bultos generales y después los de batería. Orden fijo = `sequenceNo` estable entre reintentos.
La clase de un bulto es `BATERIA` si `spec.withBattery()`. Se usa igual en cotización (`ParcelAggregator.bultosPorClase`),
aduana (`parcelsOf` con plan) y emisión (`splitOrder` con plan), y solo cuando el plan del pedido es dividido.

### 3. Cotización (B3) — `FulfillmentRouter.cotizarMixto`

Para un carrito que **mezcla** las dos clases (`ParcelAggregator.hayMezcla()`), la cotización ofrece dos familias:

- **Junto** (como siempre): una línea común a todos los bultos repartidos juntos. Con el volumétrico será `THZXR`.
- **Dividido**: cada línea general G (tras `sinLineasDeBateriaSiHayOtra`) combinada con la opción con batería más barata B del
  **mismo transportista** → opción con código compuesto `G+B` (`THPHR+THZXR`), importe = suma, plazo = el del bulto más lento,
  `lineType = MIXTA` y `componentes = [G, B]`. Solo para transportistas que declaran `admiteEnvioDividido()` (hoy YunExpress;
  4PX emite con un solo canal por pedido y no recibe combinadas). Nunca se combina una línea consigo misma.

Las combinadas se construyen antes del recorte y se deduplican por plazo **aparte** de las comunes (una combinada que prometa
el mismo plazo que una común es otra cosa: dos guías). El recorte por precio (`max-shipping-options`) garantiza que sobreviva
al menos una de cada familia. Un carrito sin mezcla no pasa por aquí: comportamiento idéntico al anterior.

### 4. El pedido guarda su plan (B4)

Liquibase `v212`: tabla `order_shipping_group(id, order_id, clase GENERAL|BATERIA, carrier, channel_code, channel_name,
amount_cents, created_at)`, única por `(order_id, clase)`, solo con filas en pedidos divididos. `Order.shippingChannelCode` /
`shippingChannelName` quedan con el canal del grupo GENERAL y `shippingCarrier` con el transportista común: todo lo que solo
mira el pedido sigue funcionando. `ShippingOptionResolver` casa por código y transportista, así que acepta el código
compuesto sin cambios. `OrderUseCaseImpl.anotaElEnvio` guarda los grupos (código, nombre e importe de cada componente).

### 5. Cobro (B5) — `CheckoutTotalsService`

`Envio` lleva el `PlanDeEnvio` (transportista + canal general + canal de batería; nulo = junto). `computeConTope`:

- reparte con `RepartoPorClase` cuando hay plan (y pide a la aduana los límites de cada canal);
- comprueba `rechazoPorValor` con la línea de CADA grupo (`CarrierContractService.rechazoPorValor` también entiende el código
  compuesto);
- recotiza si el reparto cambia, y casa la opción por código compuesto (`opcionDe`).

El régimen fiscal no cambia (mismo transportista). Derechos de 5 € por partida y bulto, como hoy. Vista previa
(`CheckoutPreviewService`) y cobro (`OrderUseCaseImpl`) pasan por las mismas funciones.

### 6. Emisión (B6) — `YunExpressFulfillmentService`

Con plan dividido, `splitOrder` usa `RepartoPorClase` con los límites de cada canal; `channelFor(order, bin)` da el canal de la
clase del bulto (en `product_code` de la guía y de `order_shipment`); `tarifasDeLosBultos` tarifa cada bulto por el suyo;
`CanalDelEnvio.exige/verifica(pedido, emisor, bulto, canal)` comprueba cada bulto contra SU canal; `verificaPedido` mira cada
clase contra su grupo. El plazo del pedido es el del bulto más lento (`FulfillmentService`). `AdminOrderCanalService` ya no marca
como discrepancia que el bulto de batería salga por la línea del grupo de batería, y `CanalDelEnvio.tipoDeLinea` devuelve
`MIXTA` para un pedido dividido.

## Contrato de la API

- `lineType` de una opción puede ser **`MIXTA`** (nuevo valor del enum `TipoDeLinea`). El front debe traducirlo («Dos líneas:
  general + batería») a los ocho idiomas.
- El `code` de una opción mixta es compuesto, `GENERAL+BATERIA` (`THPHR+THZXR`). El cliente lo devuelve tal cual en
  `shippingOptionCode` junto con `shippingCarrier`; no hay que interpretarlo.
- El pedido sigue mostrando `shippingChannelCode`/`shippingChannelName` (los del grupo general). Las guías (`shipments[]`) llevan
  `productCode` de cada bulto: es ahí donde se ve qué línea llevó cada uno.

## Configuración

| Propiedad | Defecto | Qué es |
|---|---|---|
| `nexadrop.envio.divisor-volumetrico-por-bulto` | `8000` | Divisor con el que la cotización parte por volumen. 0 = sin volumétrico (como antes) |

## Pruebas

`ParcelSplitterTest` (volumen), `RepartoPorClaseTest`, `FulfillmentRouterTest` (mixto), `ShippingQuoteServiceTest`,
`CheckoutTotalsPlanDivididoTest`, `YunExpressPedidoDivididoTest`, `CanalDelEnvioTest`, `GruposDeSalidaMixtoTest` y la IT
`EnvioMixtoIT` (cotización → pedido → `order_shipping_group` por HTTP y con Postgres real; clase propia porque necesita un
transportista doble con canales reales, que `CheckoutFlowIT` —con el simulado— no tiene).

## Limitaciones abiertas

- **Pedido de almacén `mixto`.** Con un proveedor que cruza las dos clases (A: bolso + reloj) y otro con solo mercancía general
  (B: bolso), el reparto por clase junta los bolsos y deja el reloj aparte: dos paquetes de entrada y dos guías ligados por A, que
  `GruposDeSalida` marca `mixto` (el almacén no hace «varios → varios»). Con un solo proveedor, o con uno por clase, sale limpio
  (`SPLIT` / `REPACKAGING`). Caracterizado en `GruposDeSalidaMixtoTest`; sin arreglar, decisión pendiente.
- 4PX no recibe combinadas (`admiteEnvioDividido()` falso): emite con un único canal por pedido.
- El panel de pedidos no pinta aún los grupos (`order_shipping_group`); las guías sí llevan su `productCode`.
