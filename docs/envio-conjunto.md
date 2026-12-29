# Envío conjunto: varios pedidos del mismo comprador en un paquete

Decisión del titular, 29-dic-2026 (`0.1.0-alpha.34`). YunExpress cobra por guía: un fijo más el peso. Juntar pedidos ahorra ese fijo, y el
ahorro se queda en la tienda. Cobros, facturas e importes de los pedidos no cambian.

## Un pedido, un paquete

`ParcelSplitter` junta en un bulto artículos de proveedores distintos si caben. `YunExpressOrderSplitTest` lo fija con un vaquero, unos
zapatos y un anillo de tres proveedores: un bulto, una guía y tres partidas. Un pedido solo se parte por:

| Motivo (`SplitReason`) | Cuándo |
|---|---|
| `BUYER_CHOICE` | El comprador eligió el envío dividido en el pago |
| `WEIGHT` | Pasa del peso facturable por bulto (2 kg) |
| `VALUE` | Pasa del valor declarado máximo del destino |
| `UNITS` | Pasa de las unidades máximas de la línea |

El panel avisa de esos pedidos aunque el interruptor esté apagado.

## Cuándo se propone juntar

Todas a la vez; si falta un dato, no se propone:

- Mismo comprador y misma dirección completa, normalizada.
- Pagados, sin guía y sin cancelación ni reembolso en curso, con YunExpress como transportista. **4PX queda fuera.**
- Una línea admite todos los artículos y todo cabe en **un** bulto.
- Cuesta menos que por separado, contando guías, arancel y almacén.

## La espera

- Cuenta desde que la mercancía del primer pedido va camino del almacén, y dura `JOINT_SHIPMENT_WAIT` (48 h).
- Termina al juntar, al enviar por separado o al vencer. Vencida, cada pedido sale solo.
- Juntados, la guía se emite cuando **todas** las compras están en camino. Si a las 48 h falta alguna, la unión se deshace.

## Estados (`joint_shipment.status`)

`JOINED` (esperando la guía) → `ISSUED` (guía común), o `DISSOLVED` con su motivo. `SEPARATE` recuerda que se decidió no juntar. Un
índice único impide que un pedido esté en dos uniones activas, y las decisiones se toman con los pedidos bloqueados en la base.

## Emisión, almacén y seguimiento

- La guía cuelga del pedido principal; `order_shipment_item` guarda los artículos de todos. Si el reparto no da exactamente un bulto, no se emite.
- Un solo registro de almacén, con todos los números nacionales.
- El seguimiento se consulta una vez y se copia a los demás. Un correo por hito.
- Cancelar un pedido antes de emitir deshace la unión. Después, los demás conservan la guía.

## API (solo administradores)

- `GET /api/admin/purchases/joint-shipments?orderIds=…`: propuestas, uniones y pedidos partidos.
- `POST /api/admin/purchases/joint-shipments/join` y `/separate`, con `{orderIds}`. Responden 409 si ya no se puede.

## Antes de encenderlo en PRO

Falta que YunExpress confirme qué número de pedido y qué pago se declaran cuando una guía lleva dos pedidos, y que la aduana de la UE lo
acepta como un solo envío con el valor sumado. La primera guía conjunta real la autoriza el titular.

Pruebas: `JointShipmentServiceTest`, `YunExpressOrderSplitTest` y `JointShipmentIT` (con un YunExpress local que solo captura).
