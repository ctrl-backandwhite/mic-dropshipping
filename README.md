# NX036 — Backend (`mic-dropshipping`)

La API y toda la lógica de negocio: catálogo, precios, aduana, pedidos, cobro y envío.

**Spring Boot 4.1.3 · Java 25 (JRE ≥ 25.0.5.1) · PostgreSQL · Liquibase**

> Las **normas para escribir aquí** están en [`CLAUDE.md`](CLAUDE.md), y mandan sobre cualquier
> costumbre: pruebas obligatorias, convenciones de Java, errores en ocho idiomas. Léelo antes de
> tocar código. Este fichero explica qué es el servicio y cómo se arranca; aquel, cómo se escribe.

---

## Arrancar en local

El servicio no se levanta suelto: necesita su base de datos, su caché y su buscador. Todo eso está
en el compose de la raíz del proyecto.

```bash
cd ../infra/docker && docker compose up -d     # postgres, redis, opensearch, redpanda, mongo
```

La API queda en **`localhost:18082`**. Liquibase aplica las migraciones al arrancar.

**Tras cada cambio de código hay que reconstruir**, porque el contenedor monta un jar:

```bash
mvn package -DskipTests
cp app/target/dropshipping-backend-*.jar ../infra/docker/jar/app.jar
docker restart nexadrop-backend
```

Saltarse esto es la causa más frecuente de perseguir en el navegador un fallo que solo era un jar
viejo.

## Pruebas

```bash
scripts/modules.py   # solo las unitarias de los módulos a los que alcanza tu cambio
mvn test             # todas las unitarias (surefire)
mvn verify           # añade los *IT, que levantan Postgres con Testcontainers
```

Los tests de integración terminan en `*IT` y **solo corren con `mvn verify`**, nunca con `-Dtest=`.

## Formato

```bash
mvn formatter:format impsort:sort      # formatea Y ordena imports
```

Son dos plugins y hacen falta los dos; el porqué, en [`CLAUDE.md`](CLAUDE.md#formateo).
**Aviso:** el repositorio no está formateado del todo, así que una pasada global mueve cientos de
ficheros ajenos a tu cambio. Formatea solo lo tuyo.

---

## Qué hace este servicio

### Precio

Es lo más delicado del sistema y **se calcula aquí, nunca en el cliente**. La cadena canónica:

```
precio del proveedor (CNY)  →  coste en USD  →  + margen  →  precio mostrado en la moneda del cliente
```

Sobre esa base se aplican, en este orden: el **margen interno** (un porcentaje del coste; se llamó
«IVA chino» por error y nunca lo fue), el **porte del proveedor**, un **recargo** por producto o por
tramo de cantidad —**en porcentaje desde el 25-sep-2026**, igual que el margen interno—, y las dos
**bolsas de subvención** (envío y arancel). `PricingService` es el único sitio donde esto se compone;
si necesitas un precio, pásale por ahí.

Cinco reglas que ya costaron dinero cuando no se respetaron:

- El **margen se decide por el país donde el comprador se registró**, nunca por el de envío.
- Los **tramos por cantidad se cobran de verdad** desde el 23-sep-2026, aplicados como proporción
  sobre el precio de la variante.
- El **redondeo se hace una sola vez, al final**. Multiplicar un unitario ya redondeado llegó a
  cobrar un 1,45 % de más.
- Todo **porcentaje —margen y rebaja— se calcula sobre el precio base**: base + envío + margen
  interno + recargo. Las **dos bolsas de subvención quedan fuera** (27-sep-2026): son dinero que el
  comprador adelanta y que se gasta entero en el porte y el arancel de su pedido, así que rebajarlas
  es cobrar menos de lo que después hay que pagar.
- El **desglose se abre en cinco líneas** (27-sep-2026). Las cuatro primeras NO llevan margen y su
  suma es el **precio base**; el margen comercial va aparte, encima:

  ```
  Base + Envío + Margen interno + Recargo  =  PRECIO BASE   ← el suelo
                             + Margen de ganancia
                             =  precio de venta
  ```

- **Registro automático del pedido de almacén en Yunfulfillment** (v191). El backend registra por API SOAP, en
  el almacén de Dongguan, la orden de reempaquetado/consolidación de cada pedido cuando todos sus bultos
  tienen seguimiento nacional y el pedido tiene su YT; el .xls de `pack-sheet` queda de respaldo. Apagado por
  defecto (`YUNFULFILLMENT_ENABLED`), `YUNFULFILLMENT_VERIFY=false` lo deja en borrador. Estados, idempotencia
  y endpoints admin: `docs/yunfulfillment-registro-automatico.md`.
- **Crear guías y seguirlas son dos interruptores** (10-dic-2026, `FulfillmentSyncScheduler`, cada minuto):
  `FULFILLMENT_SYNC_ENABLED` decide si se **crean solas** las guías de los pedidos despachados (cada una es
  real y se cobra) y `FULFILLMENT_TRACK_ENABLED` (por defecto `true`) si se **siguen** las que ya existen,
  avanzando el pedido a «En camino»/«Entregado» con sus avisos. PRE tiene el primero apagado para no emitir
  guías reales solas; hasta este cambio eso apagaba también el seguimiento, sin ningún aviso. Al arrancar,
  el registro dice cuál está encendido («Envíos: crear guías solas: … · seguir guías: …»).
- **Servicios de almacén: etiquetado y reempaquetado** (27-nov-2026, v190). Lo que cobra el almacén de
  YunExpress, en **CNY por unidad vendida**. Hay un **importe global** de cada uno (nace a 0; tabla
  `warehouse_service_setting`, `GET/PUT /api/admin/pricing/warehouse-services`, solo ADMIN) y cada
  producto puede llevar el **suyo** (`product.etiquetado_cny` / `reempaquetado_cny`): **nulo = hereda el
  global, cero = un cero propio que lo anula**. Cada uno es una línea propia del desglose, **sin factor de
  margen y sin escalar con el tramo** (se suma igual en todos), entra en el cobrado y en el **precio base**
  —el suelo de campañas y cupones— y se **resta de la ganancia**. Con los dos a 0 el precio es idéntico al
  de antes. Por producto viajan por el **bus PRE→PRO** (nulo viaja como nulo); el global no, cada entorno
  tiene el suyo. Edición por producto: `etiquetadoCny` / `heredaEtiquetado` (y los de reempaquetado) en el
  PUT de edición rápida. Una carga manual que no los trae **conserva** el valor del administrador. El
  contrato completo, con la parte que consume la web: `docs/precio/CONTRATO-SERVICIOS-DE-ALMACEN-2026-11-27.md`.
  **Al cambiar el global** (y en `quickEdit`, `bulkUpdateSurcharge`, `bulkUpdateSubsidy`, las promociones,
  las **reglas de margen** y el **ajuste MOQ**) la réplica que recibe la petición vacía sus cachés de precio
  y **avisa a las demás por Redis pub/sub** (canal `nexadrop:precio:invalidado`,
  `CrossReplicaPriceInvalidation`, después del commit): cada réplica vacía `pricing`, `pdp`, `summary`,
  `product-list` y `home-sections`, olvida las reglas de margen que `MarginService` guarda en memoria y
  recarga el global, en segundos. Hasta el 17-dic-2026 las reglas de margen y el MOQ no avisaban: una regla
  nueva tardó unos 7 minutos en verse en la otra réplica de PRE, y el MOQ ni siquiera vaciaba los precios de
  la suya. No
  se usó el topic Kafka `cache.invalidation`: su grupo de consumo es compartido y cada mensaje lo recibiría
  UNA réplica. Si Redis falla, el cambio se guarda igual y las otras réplicas caen en la caducidad de su
  caché `pricing` (5 min en memoria; 20 con caché distribuida). Los endpoints de administración responden
  `Cache-Control: no-store`, así que el navegador no congela la ficha del admin.
  Los cambios por lote (bus, carga masiva) se anotan con `anotaCambioDePrecio(ids)` y se vuelcan como mucho cada
  15 s; una rebaja que empieza o acaba sola la detecta `PromotionWatcher` cada minuto en cada réplica
  (17-dic-2026).
- **Manda el porcentaje MÁS INMEDIATO** (28-sep-2026): si un tramo declara el suyo, ese sustituye a
  los del producto —margen interno y recargo—, no se suma. Antes se sumaban, y un tramo escrito al
  200 % sobre un producto al 300 % costaba más que comprar una sola unidad. Nulo = hereda; un cero
  escrito anula todos los porcentajes de ese tramo.
- El **porcentaje de una campaña son PUNTOS DE MARGEN**, no un tanto por ciento del precio: margen
  30 % con campaña de 30 puntos vende al precio base; margen 80 % con campaña de 50 deja el margen en
  el 30 %. La cuenta sale de que **el margen es exactamente `precio − suelo`**. De aquí salen dos
  garantías sin validar nada en el formulario: un producto sin margen no admite campaña, y ninguna
  promoción puede vender a pérdida.
- **Cada promoción va a la web, a la app o a ambas** (`promotion.audience`, 16-dic-2026). La combinación no cambia: entre las
  automáticas gana la que más descuenta y nunca se suman. Un cupón con código nunca rebaja el catálogo sin teclearlo (el
  `kind` se normaliza a `COUPON`). Contrato en `docs/api/INTEGRATION.md`.
- La **etiqueta del escaparate anuncia el ahorro REAL**, no los puntos: treinta puntos sobre un 30 %
  de margen bajan el precio un 23 %.
- La **rebaja del escaparate alcanza a todos los tramos**, también al mayoreo (27-sep-2026). Los
  **cupones y el descuento de referido no**: se aplican al pedido entero y se cortan en el checkout.

### Aduana

En la Unión se cobran 5 EUR **por línea de declaración** (3 del derecho fijo más 2 de la tasa de
gestión de paquetes), no por producto. Los productos que
comparten partida, material y uso se agrupan en una sola línea, y esa agrupación la aprueba una
persona a mano en `/admin/declaration-groups`: aprobar es firmar lo que se declara ante 27 aduanas.

### Envío

**YunExpress** es el único transportista, detrás del puerto `FulfillmentProvider`. El proveedor
chino entrega en el almacén **CNCHASHAN** (Dongguan, Guangdong), cliente `CNHC459832`.

Cambiarlo sería añadir un adaptador, no reescribir el pedido. Cainiao y CJ Dropshipping se probaron
y se descartaron: no queda nada suyo vivo.

**Prohibido el simulacro en preproducción y producción.** Si el transportista falla, el pedido va a
la bandeja de incidencias; nunca se inventa una guía.

### Catálogo

Los productos entran por el **importador masivo**: `POST /api/admin/catalog/products/bulk`. La
extracción desde 1688 **ya no vive en este proyecto** —se movió a su propio repositorio el
25-sep-2026—, así que este servicio solo recibe.

Ojo con el importador: es un *upsert* que **reconstruye**. Borra y recrea variantes, imágenes,
atributos y tramos, y deja a nulo los escalares que no mandes. Para cambiar cuatro columnas de un
producto ya cargado, SQL directo; para cambiar la ficha, se reenvía entera.

---

## Documentación

| Qué | Dónde |
|---|---|
| Normas para escribir código aquí | [`CLAUDE.md`](CLAUDE.md) |
| Contrato de la API para socios | [`docs/api/INTEGRATION.md`](docs/api/INTEGRATION.md) |
| Seguridad y pentest | [`certificacion/`](certificacion/) |
| Por qué se decidió algo | `../docs/superpowers/specs/` |
| Averías con post mortem | [`docs/rendimiento/`](docs/rendimiento/) |

## Configuración

Los secretos van con el prefijo **`nexadrop`**; el porqué, en [`CLAUDE.md`](CLAUDE.md).
En local se leen de `../infra/docker/.env`; en el clúster, de External Secrets.
