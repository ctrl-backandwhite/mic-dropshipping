# Arquitectura del backend

Una **sola aplicación** de Spring Boot, por módulos —no microservicios, aunque el repositorio se llame
`mic-dropshipping`— con unos 1.396 ficheros Java repartidos en cuatro capas.

## Módulos

Un repositorio Maven con un módulo por dominio y **un solo jar**, el de `app`.

| Módulo | Qué contiene |
|---|---|
| `test-support` | Solo para pruebas: Postgres de Testcontainers y `SourceTree`. No viaja en el jar |
| `common` | Lo que usan todos: errores, idiomas, entidades base, bandeja de eventos, cifrado |
| `currency` | Divisas y cambio |
| `identity` | Usuarios, acceso, sesión, direcciones, captcha |
| `messaging` | Correo, avisos, push, soporte, chat |
| `catalog` | Producto, categorías, proveedor, imágenes, traducción, índice de búsqueda, bus |
| `customs` | Reglas aduaneras, IVA, partidas, servicios de almacén |
| `pricing` | Margen, reglas, promociones, cupones, subsidios |
| `shipping` | Cobertura, tarifas y cotización de los transportistas, bultos |
| `storefront` | Ficha y listado públicos, buscador, reseñas, favoritos, campañas |
| `orders` | Carrito, cobro, pedido, factura, reembolso, monedero |
| `fulfillment` | Compra al proveedor, almacén, guías, seguimiento, panel de pedidos |
| `partners` | API de socios, planes, tiendas conectadas, afiliados |
| `extras` | Academia, mentores, diseño a medida, búsqueda de proveedor, métricas |
| `app` | Arranque, configuración, migraciones, manejo de errores y pruebas de recorrido. Produce el jar |

- **Cada módulo solo usa los que tiene encima.** Un ciclo no compila.
- El paquete lleva el módulo delante: `com.nx036.dropshipping.common.domain…`. Dentro se mantienen las capas de abajo.
- Si un módulo necesita algo de otro que va por debajo, declara una interfaz en su `application/port` y la implementa quien
  tiene el dato. La llamada sigue siendo directa y en la misma transacción.
- Cada módulo tiene su `README.md`: qué hace, qué ofrece y cómo probarlo solo.
- Los recursos van con el módulo que los lee. `application*.yml`, `db/` e `i18n/` se quedan en `app`; una prueba de módulo que
  necesite la configuración la lee con `SourceTree.configuration("application.yml")`.
- Las bibliotecas y sus versiones se declaran en el `pom.xml` de la raíz, y los módulos las heredan.
- Las migraciones de Liquibase se quedan en `app` y **no cambian de ruta**: forma parte de su identidad y se volverían a
  ejecutar.
- Módulo nuevo: carpeta con su `pom.xml`, su línea en `<modules>`, la dependencia en quien lo use y su `COPY` en el
  `Dockerfile`, que falla si falta en el jar.

### Probar solo lo que toca

`scripts/modules.py` compara con `origin/develop` y elige:

| Qué se ha tocado | Qué se prueba |
|---|---|
| Clases que ningún otro módulo usa | Solo ese módulo |
| Clases que otro módulo usa, o de las que hereda algo que usa | Ese y los que las usan |
| `<módulo>/pom.xml` | Ese y todos los de abajo |
| `pom.xml` raíz, `test-support`, `application*.yml` o `db/` | Todo |

- `--ver` enseña la lista y el motivo sin ejecutar nada; `--todo` fuerza todo; `--modulos a,b` elige a mano.
- Los módulos de los que depende uno se compilan —de forma incremental— pero sus pruebas no se compilan ni se pasan.
- `--it` añade las de integración etiquetadas (`@Tag`) con esos módulos. Todas viven en `app`: necesitan el esquema completo, y
  Liquibase está ahí.
- **Lo que no ve:** un cambio de conducta que no toque una clase usada desde fuera, ni el SQL que lee tablas de otro módulo. Por eso
  el CI pasa siempre todas las unitarias, repartidas en tres trabajos a la vez, y antes de cada entrega se pasa `mvn verify`.

### Lo que vigila la arquitectura

`ModuleArchitectureTest`, en `app`: cada clase vive en el paquete de su módulo, ningún módulo usa los `impl` de otro, el dominio no
conoce otras capas y las clases de `application` que usan `infrastructure` (125) o `api` (76) no aumentan. Esos dos números son
una deuda anterior: se bajan cuando se quita una, nunca se suben.

## Las cuatro capas, y hacia dónde apuntan

```
api  ──▶  application  ──▶  domain  ◀──  infrastructure
```

| Capa | Qué hay | Cuánto |
|---|---|---|
| `api/` | Controladores, DTOs, mapeadores y el manejo de errores. Es el **contrato**. | ~420 |
| `application/` | Casos de uso y servicios: es donde vive la regla de negocio. | ~253 |
| `domain/` | Entidades, enumerados, puertos de repositorio y los tipos de dinero. Sin Spring. | ~201 |
| `infrastructure/` | Todo lo que habla con el exterior: base, buscador, mensajería, pasarelas. | ~513 |

`domain` no conoce a nadie. `infrastructure` implementa sus puertos. Un caso de uso que importe algo
de `infrastructure` directamente está saltándose el diseño.

## Con qué habla

- **PostgreSQL** por JPA, con el esquema versionado en **Liquibase** (`resources/db/changelog`).
  Las migraciones tienen trampas propias: `.claude/rules/migraciones.md`.
- **OpenSearch** como motor de búsqueda, con un índice versionado por esquema. El listado NO pasa
  por él —va por SQL—, así que un índice roto no vacía el catálogo: solo rompe el buscador.
- **Redis** para caché y para la sesión.
- **Kafka** para el bus de catálogo entre entornos (ver «El bus de catálogo» más abajo). Ojo: un consumidor que falla **no avisa**.
- **MinIO** para las imágenes espejadas.
- **Stripe** y **PayPal** para el cobro; **YunExpress** para el envío.

Cada integración vive en `infrastructure/integration/<nombre>` de su módulo: `search`, `payment`, `fulfillment`,
`storage`, `translation`, `currency`, `bus`, `crawler`, `chat`, `push`, `shop`, `pricing`, `locale`.

## El bus de catálogo (PRE -> PRO)

PRO es una **réplica de lo verificado en PRE**, y su catálogo se alimenta solo de aquí. Código:
`infrastructure/integration/bus`, en `catalog`. Contrato del mensaje: versión **4** (`BusEvent.VERSION`).

- **Publica PRE, consume PRO.** Interruptores por entorno: `publicar`, `consumir` y `consumir-descartes`
  (PRE lee SOLO descartes; PRO lee SOLO productos y categorías).
- **Marcado.** Cualquier cambio de un producto verificado lo deja `PENDIENTE` en `bus_estado`: el alta
  masiva (`CatalogFillWriter`, único punto de JSON/NDJSON/manual), el estado, las variantes, imágenes,
  tramos y `quickEdit`. `BusAnnouncementScheduler` (cada 5 s, lotes de 50) construye y publica. Lo que cambió por
  SQL directo no pasa por la aplicación: `POST /api/admin/catalog/bus/reanunciar`.
- **Puerta de origen.** Un verificado con la aduana incompleta (`CustomsDataCheck.faltantesDe`) no se
  anuncia: queda `FALLIDO` con `ADUANA_INCOMPLETA: …` en `bus_error`. Verificar con huecos sigue permitido.
  PAUSED/ARCHIVED sale como retirada.
- **Puerta de destino.** `CatalogBusConsumer` -> `CatalogUseCase.aplicarFichaDelBus`: sin partida, origen o
  peso la ficha se rechaza **antes de escribir** y va a `catalogo.descartes` como `RejectedProduct`.
  `RejectionsBusConsumer` (PRE) lo anota en el producto: `bus_estado = RECHAZADO_EN_DESTINO` + `bus_error`.
- **Lo recibido manda (v4).** `SheetOrigin`: por el bus un campo aduanero o peso vacío vacía el de destino y
  no se rellena con el perfil de la categoría; un mensaje v3 conserva el comportamiento anterior. La carga
  masiva manual no cambia.
- **No destructivo.** Por el bus solo se reconstruye lo que viaja (tramos, fichas técnicas, atributos, reseñas
  de proveedor). Reseñas de compradores, listados de tienda, stock de almacén y señales no se tocan.
- **Variantes.** Casan por SKU y, sin él, por la firma de sus opciones (`VariantSignature`); el id de la
  variante existente se conserva y las que ya no viajan se desactivan, nunca se borran.
- **Compatibilidad de despliegue.** Un consumidor anterior a la v4 rechaza el campo nuevo `variants[].active`
  (lectura estricta): desplegar PRO antes que PRE.

## Lo que conviene saber antes de buscar

- **El precio se calcula ENTERO aquí.** El escaparate no recalcula nada: recibe el importe ya
  formateado. El modelo —que ha cambiado varias veces— está en `.claude/rules/precio-y-margen.md`.
- **El catálogo entra por alta masiva**, y esa operación **borra lo que no mandas**:
  `.claude/rules/catalogo.md`.
- **El contrato de la API es público** para socios: `docs/api/INTEGRATION.md`. Cambiarlo rompe a
  quien ya integró.
- **Los secretos llevan el prefijo `nexadrop`** y, sin él, el arranque aborta a propósito.

## Dónde NO buscar

- **No hay microservicios.** Si buscas otro servicio, no existe: está todo aquí.
- **Las bases de datos y el resto de servicios con estado no corren en el clúster**, sino en Compose
  sobre el host. Un despliegue no los toca.
- **El stock no existe como tal**: es dropshipping y no se agota.
