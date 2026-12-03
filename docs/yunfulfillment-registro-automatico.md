# Registro automático del pedido de almacén en Yunfulfillment

Desde la v191 el backend registra por API, en el almacén de YunExpress en Dongguan (Yunfulfillment),
el pedido de reempaquetado o consolidación de cada pedido de cliente. Antes lo hacía una persona
subiendo a mano el .xls de `POST /api/admin/purchases/pack-sheet`. **Por qué importa**: un bulto que
llega al almacén sin orden registrada se destruye a los 30 días sin compensación.

El .xls sigue existiendo como **respaldo manual**.

## Configuración

Todo cuelga de `nexadrop.yunfulfillment.*` (bloque en `application.yml`). **Apagado por defecto**: sin el
interruptor no hay ninguna llamada al almacén, tampoco desde el botón del admin.

| Variable | Propiedad | Por defecto | Qué hace |
|---|---|---|---|
| `YUNFULFILLMENT_ENABLED` | `enabled` | `false` | Interruptor general (cron y botón) |
| `YUNFULFILLMENT_BASE_URL` | `base-url` | vacío | `https://yfoms01.yunexpress.com` (el servicio cuelga de `/default/svc/web-service`) |
| `YUNFULFILLMENT_APP_TOKEN` | `app-token` | vacío | `appToken` de 个人中心. **Secreto**, solo por entorno |
| `YUNFULFILLMENT_APP_KEY` | `app-key` | vacío | `appKey` de 个人中心. **Secreto**, solo por entorno |
| `YUNFULFILLMENT_VERIFY` | `verify` | `true` | `true` = `verify=1` (a revisión del almacén, ya no editable). `false` = `verify=0`, **borrador**: es el modo para certificar |
| `YUNFULFILLMENT_SYNC_INTERVAL_MS` | `sync-interval-ms` | `300000` | Cada cuánto corre el cron (5 min) |
| `YUNFULFILLMENT_SYNC_INITIAL_DELAY_MS` | `sync-initial-delay-ms` | `60000` | Espera tras el arranque |

El almacén sale del bulto (`CNCHASHAN`) y el código de cliente es `nexadrop.fulfillment.customer-code`
(`FULFILLMENT_CUSTOMER_CODE`).

## Cuándo se registra (el disparador)

Un cron (`PackOrderRegistrationScheduler`, con cerrojo ShedLock) evalúa cada 5 minutos los pedidos con
la **misma definición de «listo» que el .xls** (`PackOrderExportService.readiness()`):

1. el pedido viaja con YunExpress,
2. **todos** sus bultos vigentes tienen seguimiento nacional (`domestic_tracking`),
3. el pedido ya tiene su **YT** (`orders.tracking_number`), que se emite al despachar con todos los
   bultos camino del almacén,
4. ninguna compra tiene ya orden de re-empaquetado.

No hace falta un evento: cada paso previo ocurre en una pantalla distinta y el cron converge solo.
Servicio: un bulto → `更换包装` (2 CNY); varios → `多个快递一个YT单` (5 CNY, con nota). Los números
nacionales y los YT van separados por comas.

## Estados (tabla `yunfulfillment_pack_order`, una fila por pedido, por NOMBRE)

| Estado | Significado | ¿Reintento? | ¿Bloquea el .xls? |
|---|---|---|---|
| `SUBMITTING` | Llamada en vuelo (reserva) | no | sí |
| `DRAFT` | Creada con `verify=0`: existe pero sin revisión | no | sí |
| `REGISTERED` | Creada y enviada a revisión; las compras llevan `pack_order_no` | no | sí |
| `FAILED` | El almacén rechazó o no se pudo conectar | sí, 5 min x2 hasta 6 h, 8 intentos | no |
| `UNCERTAIN` | Se cortó tras enviar: puede que exista | consulta la lista del almacén cada 2 min | sí |
| `GAVE_UP` | 8 intentos agotados | solo manual | no |

## Idempotencia

- `order_id` es **único**: el `INSERT` reserva el pedido; para reintentar hay que ganar un `UPDATE`
  condicional (`claim`). Solo quien reserva llama al almacén: ni dos réplicas ni cron + botón duplican.
- Un corte **después** de enviar la petición no se reintenta a ciegas: se busca el YT en
  `getConsolidationOrderList` (ventana desde la reserva) y solo se recrea si no está. Si la propia
  consulta falla, se queda como estaba.
- Registrada por API, el .xls no vuelve a incluir el pedido (lo excluye el estado y `exported_at`), y el
  aviso de bultos en riesgo de destrucción lo ignora (`pack_order_no` presente).
- Registrar no cambia el estado físico de la compra (sigue `IN_TRANSIT`/`AT_WAREHOUSE`).
- Un fallo **nunca** rompe el pedido: queda en `last_error` y se reintenta.

## Contrato admin (rol ADMIN, `/api/admin/purchases`)

- Cada compra de `GET /api/admin/purchases`, `/order/{orderId}` y `/at-risk` trae el campo nuevo
  `yunfulfillment` (null si no hay registro): `{orderId, status, orderCode, serviceType, ytNumber,
  domesticNumbers, draft, attempts, error, nextAttemptAt, registeredAt, updatedAt, needsAttention}`.
  `needsAttention` es cierto en `FAILED`, `UNCERTAIN` y `GAVE_UP`.
- `GET /order/{orderId}/pack-order` → el registro, o **204** si no hay.
- `POST /order/{orderId}/pack-order/register` → fuerza el registro ya (salta la espera y reabre
  `GAVE_UP`; en `UNCERTAIN` aclara primero). Errores con código: `PACK_ORDER_API_DISABLED` (HTTP 422, como todo `BusinessException`;
  igual los demás), `PACK_ORDER_NOT_READY` (con los motivos en `detail`), `PACK_ORDER_ALREADY_REGISTERED`,
  `PACK_ORDER_IN_PROGRESS`. Un `Failure` del almacén NO es un error HTTP: vuelve en el registro (`FAILED`).
- `DELETE /order/{orderId}/pack-order` → 204. Borra el registro para repetirlo desde cero (p. ej. si la
  orden se anuló en el portal). No vale con `SUBMITTING`.
- `GET /pack-sheet/preview` añade `apiRegistrationEnabled`.

## API del almacén (SOAP)

`POST {base}/default/svc/web-service`, `text/xml`; sobre `ns1:callService` con `paramsJson` (JSON
escapado XML), `appToken`, `appKey`, `service`. Respuesta: `<response>` con JSON; `ask` =
`Success`/`Failure`; en fallo `Error.errCode` (numérico) y `Error.errMessage`. Cliente:
`YunFulfillmentClient`. Documentación: `docs/yunexpress/yunfulfillment-2026-12-03/api-consolidacion.txt`.
Un servicio inexistente **no responde** (timeout de lectura): el cliente corta a los 30 s.

## Certificar en PRE

1. Variables en PRE: `YUNFULFILLMENT_ENABLED=true`, `YUNFULFILLMENT_VERIFY=false`, URL y credenciales.
2. Un pedido de prueba con compras con seguimiento nacional y YT: aparece una fila `DRAFT` con
   `order_code`; comprobar la orden en el portal (`yfoms01`, estado 待审核/borrador) y cancelarla ahí.
3. Para repetir: `DELETE .../pack-order`. Para pasar a producción: `YUNFULFILLMENT_VERIFY=true`.
