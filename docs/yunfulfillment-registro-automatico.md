# Registro del pedido de almacén en Yunfulfillment (el cron NO envía)

El backend detecta, por cada pedido de cliente **y cada grupo de salida suyo** (ver el apartado
siguiente), cuándo su pedido de reempaquetado/división/consolidación está listo para el almacén de YunExpress en Dongguan (Yunfulfillment) y lo deja **PENDIENTE en el panel**. **El
cron nunca envía nada al almacén**: un administrador pulsa **Enviar** (crea la orden por API) o
**Cancelar** (la descarta y, si ya estaba en el almacén, la anula allí). Si algo lleva días pendiente se
avisa en el panel y por correo, porque un bulto sin orden registrada se destruye a los 30 días sin
compensación. El .xls de `POST /api/admin/purchases/pack-sheet` sigue como respaldo manual.

## Un pedido de almacén por grupo de salida (v200, 13-dic-2026)

Cada pedido se reparte en bultos de 2 kg como máximo y cada bulto lleva SU guía YT. El almacén solo admite
**un servicio por pedido de almacén**: `更换包装` (un paquete → una YT, sin nota), `一个快递多个YT单`
(un paquete → varias YT, admite nota) o `多个快递一个YT单` (varios paquetes → una YT, admite nota).
«Varios paquetes → varias YT» está cerrado, así que el pedido se parte en **grupos de salida**
(`DispatchGroups`):

- Grafo con dos clases de nodos: las compras al proveedor (`supplier_purchase`, un paquete de entrada cada una)
  y los bultos (`order_shipment`, una guía cada uno). Hay arista entre un bulto y cada compra de la que lleva
  alguna línea (`order_shipment_item.order_item_id` → `supplier_purchase_item`). **Cada componente conexo es un
  pedido de almacén.** Se numera por el primer bulto (grupo 1 = el del bulto 1).
- 1 compra y 1 YT → `REPACKAGING`, sin nota (como siempre).
- 1 compra y varias YT → `SPLIT`, con todas las YT y una **nota** que dice qué va en cada una:
  `YT1: SKU-A×2, SKU-B×1; YT2: SKU-A×3` (SKU = `order_item.sku_snapshot`, sumado por bulto, ordenado). La
  documentación del almacén (`docs/yunexpress/yunfulfillment-2026-12-03/api-consolidacion.txt`) declara
  `comment` como «Option» y **no da ningún límite de longitud**; por prudencia la nota se corta a 500
  caracteres, resumiéndola antes en «YT1: 40 uds; YT2: 12 uds».
- Varias compras y 1 YT → `CONSOLIDATE` con la nota «Consolidar en un solo envío».
- Varias compras y varias YT en el mismo componente (no debería salir del repartidor; pedidos antiguos) → **no
  se registra solo**: aparece como problema en `plan()`/`readiness()` con un mensaje claro para el admin.
- Un pedido **sin `order_shipment` o con uno solo** se comporta exactamente como antes: un grupo (el 1) con la
  guía del pedido.
- Si los bultos no cubren todo lo comprado (una guía sin emitir, o un pedido antiguo cuyos bultos no guardaron
  su contenido) tampoco se registra: no se inventa el reparto.

La tabla tiene **una fila por (pedido, grupo)**: `grupo` (v200, `NOT NULL DEFAULT 1`) e índice único
`(order_id, grupo)`. `yt_number` pasó a `text` (lleva todas las guías del grupo separadas por comas). Los
registros se reparten así: el cron crea un `PENDING` por grupo listo; **Enviar** crea la orden de cada grupo
pendiente (comprueba todo antes de llamar al almacén); **Cancelar** recorre los grupos (con uno en curso no
toca ninguno); **Borrar** quita los grupos cancelados. El panel (endpoints por pedido) enseña el registro que
más atención pide (dudoso, fallido, en vuelo, pendiente...); la bandeja `GET /pack-orders` trae uno por grupo
y el DTO lleva `grupo`. La aclaración de una creación dudosa compara **conjuntos** de guías, no el texto.

El pedido solo se da por **salido del almacén** (se fuerza la lectura de la guía del transportista) cuando han
salido todos sus grupos no cancelados. El reempaquetado de un grupo solo marca las compras de ese grupo (por
su seguimiento nacional). El .xls exporta una fila por grupo y marca como exportadas solo las compras de esas
filas.

## Configuración

Todo cuelga de `nexadrop.yunfulfillment.*` (bloque en `application.yml`). **Apagado por defecto**: sin el
interruptor no hay ninguna llamada al almacén, tampoco desde el botón del admin.

| Variable | Propiedad | Por defecto | Qué hace |
|---|---|---|---|
| `YUNFULFILLMENT_ENABLED` | `enabled` | `false` | Interruptor general (detección, Enviar y Cancelar de órdenes del almacén) |
| `YUNFULFILLMENT_BASE_URL` | `base-url` | vacío | `https://yfoms01.yunexpress.com` (el servicio cuelga de `/default/svc/web-service`) |
| `YUNFULFILLMENT_APP_TOKEN` | `app-token` | vacío | `appToken` de 个人中心. **Secreto**, solo por entorno |
| `YUNFULFILLMENT_APP_KEY` | `app-key` | vacío | `appKey` de 个人中心. **Secreto**, solo por entorno |
| `YUNFULFILLMENT_VERIFY` | `verify` | `true` | `true` = `verify=1` (a revisión del almacén, ya no editable). `false` = `verify=0`, **borrador**: es el modo para certificar |
| `YUNFULFILLMENT_SYNC_INTERVAL_MS` | `sync-interval-ms` | `300000` | Cada cuánto el cron detecta pendientes y aclara dudosos (5 min) |
| `YUNFULFILLMENT_SYNC_INITIAL_DELAY_MS` | `sync-initial-delay-ms` | `60000` | Espera tras el arranque |
| `YUNFULFILLMENT_ALERT_CRON` | `alert-cron` | `0 0 9 * * *` | Aviso diario por correo a los ADMIN (zona Europe/Madrid) |
| `YUNFULFILLMENT_PENDING_ALERT_DAYS` | `pending-alert-days` | `3` | Un PENDING con MÁS días que esto se marca y entra en el correo |

El almacén sale del bulto (`CNCHASHAN`) y el código de cliente es `nexadrop.fulfillment.customer-code`
(`FULFILLMENT_CUSTOMER_CODE`).

## Cuándo se detecta (el cron)

`PackOrderRegistrationScheduler` (ShedLock, cada 5 min) evalúa los pedidos con la **misma definición de
«listo» que el .xls** (`PackOrderExportService.readiness()`): viaja con YunExpress, **todos** sus bultos
vigentes tienen seguimiento nacional, el pedido tiene su **YT** y ninguna compra tiene orden. Solo:

1. inserta una fila `PENDING` (con `pending_since`) por cada pedido listo sin registro,
2. refresca los números de los `PENDING` (un bulto nuevo cambia el servicio),
3. borra los `PENDING` que dejaron de estar listos,
4. aclara los `UNCERTAIN` consultando `getConsolidationOrderList` (solo lectura).

No llama a ninguna operación de escritura del almacén (test con `verifyNoInteractions`).
Servicio al enviar: ver «Un pedido de almacén por grupo de salida» (2 CNY reempaquetar o dividir, 5 CNY consolidar).

## Estados (tabla `yunfulfillment_pack_order`, una fila por pedido y grupo, por NOMBRE)

| Estado | Significado | Quién lo pone | ¿Bloquea el .xls? |
|---|---|---|---|
| `PENDING` | Listo, a la espera del admin. Nada en el almacén | cron | no |
| `SUBMITTING` | Llamada en vuelo tras pulsar Enviar | botón | sí |
| `DRAFT` | Creada con `verify=0` (solo con `YUNFULFILLMENT_VERIFY=false`) | botón | sí |
| `REGISTERED` | Creada con `verify=1`; las compras llevan `pack_order_no` | botón | sí |
| `FAILED` | Rechazada o error de red. **No se reintenta sola** | botón | no |
| `UNCERTAIN` | Corte tras enviar; se aclara solo (lectura) | sistema | sí |
| `CANCELLED` | Descartada por el admin (y anulada en el almacén si existía) | botón | no |

## Reglas e idempotencia

- `(order_id, grupo)` único + `claim` (UPDATE condicional PENDING/FAILED → SUBMITTING): solo quien lo gana llama al
  almacén. Dos clics o dos réplicas no duplican.
- **Enviar** solo desde `PENDING`/`FAILED`; recalcula `readiness()` en ese momento (manda los números
  actuales) y se niega con `PACK_ORDER_ALREADY_REGISTERED` si alguna compra vigente ya tiene
  `pack_order_no` o `exported_at` (subida a mano por .xls: sería el mismo YT dos veces).
- **Cancelar** (motivo 3-200 caracteres): `PENDING`/`FAILED` → `CANCELLED` solo local; `DRAFT`/`REGISTERED`
  → `cancelConsolidationOrder(order_code, reason)` y, si el almacén acepta, `CANCELLED` y se limpian en las
  compras `pack_order_no`, `pack_service_type`, `pack_submitted_at` y `exported_at`. Si el almacén lo
  rechaza (p. ej. ya la procesó) → 422 `PACK_ORDER_CANCEL_REJECTED` con su mensaje y el estado NO cambia.
  `SUBMITTING`/`UNCERTAIN` → 422 `PACK_ORDER_IN_PROGRESS`.
- **Borrar** (`DELETE`) solo en `CANCELLED`: el cron lo vuelve a detectar como `PENDING`.
- Registrar no cambia el estado físico de la compra (sigue `IN_TRANSIT`/`AT_WAREHOUSE`). El aviso de bultos
  en riesgo de destrucción ignora los que tienen `pack_order_no`.
- Un fallo nunca rompe el pedido: queda `FAILED` con `last_error`.

## Avisos

- **Panel**: `needsAttention` es cierto en `PENDING` con más de `pending-alert-days` días, `FAILED` y
  `UNCERTAIN`; `daysPending` cuenta desde `pending_since`.
- **Correo** (`PackOrderAlertScheduler`, ShedLock, 09:00 Madrid): un solo resumen por ADMIN con los PENDING
  vencidos, los FAILED y `SupplierPurchaseService.atRiskOfDestruction()` (20 días en el almacén sin orden).
  Nada si no hay nada. Plantilla `emails/notification` (`_marca.html`, `EmailColor`).

## Seguimiento automático del estado en el almacén (v195, 9-dic-2026)

Yunfulfillment **no tiene webhook**: hay que consultar. `WarehouseTrackingScheduler` (cron
`nexadrop.yunfulfillment.track-cron`, por defecto cada 20 min; ShedLock `seguir-ordenes-del-almacen`; solo con
`nexadrop.yunfulfillment.enabled=true`) recorre las órdenes `REGISTERED` con `outbound_at` nulo y llama a
`getConsolidationOrderByCode` (`YunFulfillmentClient.consultarOrden`) vía
`YunfulfillmentPackOrderService.seguirOrden`. Es de solo lectura y **solo avanza**, de forma idempotente:

- **Llegada** (`arrival_details[].arrival_time` no nulo): la compra del pedido con ese `domestic_tracking`, si
  está `PURCHASED`/`IN_TRANSIT`, pasa a `AT_WAREHOUSE` (`markReceived`) y se llama a
  `SourcingStageNotifier.avisaSiAvanza` (un aviso por pedido y etapa). Con varios bultos solo el llegado.
- **Reempaquetado** (`date_packed`, o salida): las compras vigentes no `PACKED` pasan a `PACKED`
  (`markPacked`); si alguna aún no constaba como llegada pasa antes por `AT_WAREHOUSE`. Se guarda `packed_at`.
- **Salida** (`date_outbound` o estado `ENVIADA`): se guarda `outbound_at`, la orden deja de consultarse y se
  fuerza `FulfillmentSyncScheduler.syncOrderById(pedido, true)` para leer ya la guía YT de ese pedido.
- **Incidencia** (`INCIDENCIA` o `exceptions` no vacío): se guarda `exception_info` y se avisa por correo a los
  ADMIN **una vez por texto de incidencia** (si cambia, vuelve a avisar; si se resuelve, se limpia).
- **Anulada** (`ANULADA`): aviso al personal una vez; **no cancela nada**.
- Se guardan siempre `warehouse_status` (nombre del enum `WarehouseStatus`: `EN_REVISION`(0),
  `PENDIENTE_DE_ENVIO`(1), `ENVIO_PARCIAL`(5), `ENVIADA`(2), `INCIDENCIA`(3), `ANULADA`(4)),
  `arrived_count`/`expected_count`, `warehouse_fee_cny_cents` (suma de tarifas `CNY`/`RMB`; otras monedas se
  ignoran) y `checked_at`. Un código de estado desconocido deja `warehouse_status` a nulo sin romper.
- Las fechas del OMS son hora de China (`Asia/Shanghai`); `0000-00-00 00:00:00` o vacío = no ocurrido.
- **El almacén no responde** (SOAP Fault, HTTP 5xx, corte, `Failure`): `WarehouseUnreachableException`. No cambia ningún
  estado; se anota `check_error` y `check_failing_since` (solo la primera vez, mide cuánto lleva mudo). Se
  limpian en la primera consulta buena. Medido el 9-dic-2026: tanto `getConsolidationOrderByCode` como
  `getConsolidationOrderList` devuelven HTTP 500 «Allowed memory size of 134217728 bytes exhausted» (fallo de
  su servidor).
- Los botones manuales (recibido/reempaquetado) siguen funcionando; si el admin se adelanta, el cron no repite
  ni retrocede. Un fallo en una orden no corta las demás.
- El aviso diario añade las órdenes con incidencia y las que llevan más de 6 h sin respuesta.

## Contrato admin (rol ADMIN, `/api/admin/purchases`)

- **DTO `PackOrderRegistrationDtoOut`**: `orderId`, `orderNumber` (null en el nested de compras salvo
  que se conozca), `status`, `orderCode`, `grupo` (1 en adelante), `serviceType` (`REPACKAGING`|`SPLIT`|`CONSOLIDATE`), `ytNumber` (todas las guías del grupo, con comas),
  `domesticNumbers` (coma), `draft`, `attempts`, `error`, `nextAttemptAt`, `pendingSince`, `daysPending`
  (solo PENDING), `cancelReason`, `registeredAt`, `updatedAt`, `needsAttention`, y los del seguimiento: `warehouseStatus`,
  `arrivedCount`, `expectedCount`, `packedAt`, `outboundAt`, `exceptionInfo`, `warehouseFeeCnyCents`,
  `checkedAt`, `checkFailingSince`, `checkError` (todos anulables; ver `docs/api/INTEGRATION.md` §5.7 quater).
- Cada compra de `GET /api/admin/purchases`, `/order/{orderId}` y `/at-risk` trae `yunfulfillment` (ese
  DTO, o null).
- `GET /pack-orders?status=PENDING,FAILED&page=0&size=20` → `PageResponse` (`items`, `page`, `size`,
  `totalElements`, `totalPages`), lo más antiguo primero. Sin `status` = todos.
- `GET /order/{orderId}/pack-order` → el registro, o 204.
- `POST /order/{orderId}/pack-order/send` → Enviar / Reintentar. Un `Failure` del almacén vuelve como
  registro `FAILED`, no como error HTTP.
- `POST /order/{orderId}/pack-order/cancel` con `{"reason": "..."}` (3-200).
- `DELETE /order/{orderId}/pack-order` → 204, solo `CANCELLED`.
- `GET /pack-sheet/preview` añade `apiRegistrationEnabled`.
- Errores (HTTP 422, `BusinessException`): `PACK_ORDER_API_DISABLED`, `PACK_ORDER_NOT_READY` (motivos en
  `detail`), `PACK_ORDER_ALREADY_REGISTERED`, `PACK_ORDER_IN_PROGRESS`, `PACK_ORDER_NOT_PENDING`,
  `PACK_ORDER_CANCEL_REJECTED`.

## API del almacén (SOAP)

`POST {base}/default/svc/web-service`, `text/xml`; sobre `ns1:callService` con `paramsJson` (JSON
escapado XML), `appToken`, `appKey`, `service`. Respuesta: `<response>` con JSON; `ask` =
`Success`/`Failure`; en fallo `Error.errCode` (numérico) y `Error.errMessage`. Cliente:
`YunFulfillmentClient`. Documentación: `docs/yunexpress/yunfulfillment-2026-12-03/api-consolidacion.txt`.
`getConsolidationOrderByCode` devuelve el estado de una orden (§7 del PDF). Un servicio inexistente **no responde** (timeout de lectura): el cliente corta a los 30 s.

## Certificar en PRE

1. Variables en PRE: `YUNFULFILLMENT_ENABLED=true`, `YUNFULFILLMENT_VERIFY=false`, URL y credenciales.
2. Pedido de prueba con seguimiento nacional y YT: el cron lo deja `PENDING`; en el portal (`yfoms01`) no
   hay nada. **Enviar** → `DRAFT` con `order_code` (borrador en el portal). **Cancelar** con motivo →
   `CANCELLED` y anulada en el portal.
3. Con `YUNFULFILLMENT_PENDING_ALERT_DAYS=0` y un `PENDING`, el aviso diario manda el correo.
4. Dejar PRE limpio. A PRO, solo con orden del dueño y `YUNFULFILLMENT_VERIFY=true`.
