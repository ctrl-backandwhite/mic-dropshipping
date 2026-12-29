---
description: Cómo se forma un precio en NX036 — el modelo de negocio, que no se deduce del código y cambió varias veces
globs: ["**/src/main/java/**/service/*Pricing*", "**/src/main/java/**/service/*Margin*", "**/src/main/java/**/service/*Customs*", "**/src/main/java/**/service/*Discount*", "**/src/main/java/**/money/**", "**/src/main/java/**/usecase/impl/*Order*", "**/src/main/java/**/usecase/impl/*Cart*"]
---

# Precio y margen

Esto es **modelo de negocio decidido por el titular**, no diseño técnico: no se deduce leyendo el
código y ha cambiado varias veces. Un cálculo que «no cuadra» con lo que recuerdas suele ser que
cambió la regla, no que haya un fallo.

## Sobre qué se aplica el margen

- **El margen grava el DESEMBOLSO COMPLETO al proveedor** (25-ago-2026), no solo el precio del
  artículo. Antes, todo lo que se pagaba por encima del precio de lista —recargos, extras— se vendía
  a coste. Los cálculos anteriores a esa fecha **usan otra base y no son comparables**.
- **El margen va por el país de REGISTRO del comprador, no por el destino del paquete**
  (18-ago-2026). Quien se registra en México paga precio de México aunque envíe a España. El IVA y
  el arancel sí van por el país de ENTREGA, porque los fija la aduana del destino. El país llega en
  la cabecera `X-Country`.
- **Quién decide ese país** (`PricingCountryFilter`): para un usuario con sesión, `users.country`; si no,
  la cabecera de geolocalización del CDN (solo con el secreto `X-Nexadrop-Edge`); y por último `X-Country`,
  que por tanto solo vale para invitados. **Excepción del ADMIN (17-dic-2026):** con `ROLE_ADMIN` y un
  `X-Country` ISO-2 válido (`[A-Z]{2}`, normalizado a mayúsculas) manda ESE país sobre su ficha, para que el
  selector del escaparate le enseñe los precios reales de otro país. Cabecera inválida → se ignora. La
  clave de la caché `pricing` ya incluye el país (`CacheConfig`).
- **Con MOQ > 1 se aplica un porcentaje configurable del margen** (por defecto, la mitad).

## El porcentaje más inmediato MANDA, no se suma

**Regla del titular (28-sep-2026):** si un tramo de cantidad declara su porcentaje, ese es **EL**
porcentaje de ese tramo y **sustituye** a los del producto —margen interno **y** recargo—. No se
acumula. Antes se cobraban los dos: unas chanclas con 300 % de producto y 200 % de tramo cobraban
ambos.

El porcentaje del tramo se escribe en `surcharge_pct`, que es el que manda.

## El IVA va dentro del precio (28-dic-2026)

**Regla del titular**: el comprador ve el precio con el IVA de su país ya sumado, y nada lo vuelve a sumar.

- **Tres casos** (`SaleTaxService`, en `customs`): `INCLUDED` en destinos activos con DDP; `ON_DELIVERY` donde el impuesto se paga al
  recibir (hoy, Colombia): precio sin IVA y una estimación **fuera del total**; `NONE` donde no se envía o el tipo es cero.
- **Por dentro todo sigue SIN IVA**: `retailUsd`, líneas del pedido, cupones, suelo de rebajas, ganancia, límite de 150 € y valor declarado.
  Lo pone `SaleTax.grossCents` al final, una sola vez. Un importe nuevo que lea el comprador pasa por ahí; uno interno, nunca.
- **El catálogo usa el país del comprador; el checkout, el de entrega** y el régimen del transportista elegido. En Canadá, la provincia
  solo se aplica con dirección.
- Total = suma de lo que se ve (`OrderAmounts`); `tax_cents` = total − neto. `customer_order.prices_include_tax` distingue los pedidos
  anteriores, que conservan su línea de impuestos.
- **El arancel es la excepción** (29-dic-2026, titular): se enseña a 5,00 €, sin IVA. El suyo va en el precio de cada unidad cuyo
  subsidio no lo cubre entero (`PricedAmount.uncoveredDutyCents`, `order_item.uncovered_duty_cents`), con el país de ENTREGA en el
  checkout. Como el arancel se cobra por partida y bulto, `OrderAmounts` devuelve el IVA que sobra dentro del «descuento por tu
  compra». El total es el mismo que con el IVA en el arancel. Para enseñar un arancel, `SaleTax.NONE`.
- **Solo el escaparate** (`STOREFRONT`): las tiendas conectadas reciben el precio sin IVA y ponen el suyo.
- El comprador no ve importe ni porcentaje, solo «IVA incluido»; el panel de administración, sí.

## Las dos bolsas de subvención

`shipping_user_cny` (CNY) descuenta del **porte** y `duty_user_eur` del **arancel**. Esta va en **EUROS
fijos** desde la v198 (13-dic-2026), porque cubre el cargo fijo de 5 EUR por partida. Son **estancas**: lo
que sobre de una NO cubre la otra; el sobrante queda como ganancia. Se cuentan **POR UNIDAD**
(13-dic-2026): el subsidio va dentro del precio de cada unidad, así que la bolsa suma el de cada una.
Hasta entonces se contaba una vez por producto, y cinco unidades iguales pagaban 36,64 EUR de envío
por un bulto de 14,43 EUR. El porte, en cambio, se calcula UNA vez sobre el peso total del carrito.

## Servicios de almacén (27-nov-2026)

**Etiquetado y reempaquetado** son importes fijos en CNY **por unidad vendida**: global (nace a 0) y por
producto (nulo = hereda; cero = cero propio). Van como líneas propias, **sin factor de margen y sin escalar
con el tramo**, dentro del precio base (el suelo) y restados de la ganancia. Contrato:
`docs/precio/CONTRATO-SERVICIOS-DE-ALMACEN-2026-11-27.md`.

**Un cambio de precio llega a todas las réplicas por Redis pub/sub** (`CrossReplicaPriceInvalidation`,
28-nov-2026): las cachés de precio son locales a cada réplica y un `@CacheEvict` solo limpia la que atendió
la petición. Quien cambie un precio y evicte `pricing` debe llamar a `publicarTrasCommit()`, o la otra
réplica sirve el precio viejo hasta 20 minutos sin ningún error. Quien cambie el MARGEN (reglas o ajuste MOQ) usa
`invalidarEnTodasTrasCommit()`, que además hace olvidar a cada réplica las reglas que `MarginService` guarda
5 minutos en memoria (17-dic-2026; antes una regla nueva tardó 7 minutos en llegar a la otra réplica).
**Se tira solo lo que ha cambiado** (23-dic-2026): rehacer los precios de todo el catálogo cuesta mucho, y tirarlos
por cada edición o cada foto dejó el filtro de precio en 54-68 s en PRE. Quien edita UN producto (variantes, tramos,
edición rápida, alta manual) usa `invalidarProductoTrasCommit(id)`; quien cambia una foto, `invalidarFichas()`; los
**lotes** (bus, carga masiva), `anotaCambioDePrecio(ids)`, que un `@Scheduled` de 15 s vuelca en UN aviso (con más de
200 productos, `invalidarEnTodas()`). Editar la aduana de un país avisa a todas: su regla vive en memoria de cada
réplica. **Nada que se lea una vez por producto puede ir a Redis ni a la base.** Y una **rebaja que empieza o acaba sola** no la dispara nadie: `PromotionWatcher`
pregunta cada minuto, en cada réplica, si alguna promoción cruzó `starts_at`/`ends_at` y vacía solo las cachés
de esa réplica (`vaciaSoloLasDeAqui()`). Una escritura de precio nueva sin una de estas tres llamadas deja
catálogo y favoritos con el precio viejo hasta 20 minutos; el cobro, que no usa caché, ya aplica el nuevo.

## Rebajas, campañas y cupones

- **El porcentaje de una campaña son PUNTOS DE MARGEN**, no un porcentaje del precio final. El suelo
  es el precio base.
- **La rebaja del escaparate SÍ alcanza a los tramos** (27-sep-2026); los cupones y el referido
  **no** alcanzan al mayoreo.
- **La rebaja se aplica al precio base y NO toca las dos bolsas de subvención.**

## Aduana

- **En la UE se cobran 5 EUR por partida arancelaria y por bulto** (v187, 12-nov-2026), no por
  producto ni por unidad: 3 del derecho fijo de la Unión más 2 de la tasa de gestión de paquetes, que
  es lo que los dos transportistas nos precobran desde el 1-nov-2026. Hasta la v187 se cobraban 3. El
  importe es DATO (`country_customs_rule.per_article_fee_amount`), editable desde el panel. Por eso
  un producto **sin país de origen abre su propia línea** y cuesta 5 EUR más: el origen forma parte
  de la terna que decide si dos productos comparten línea.
- **Se multiplica en euros y se convierte UNA vez** (13-dic-2026): convertir una partida y multiplicar
  arrastraba el redondeo y tres partidas salían 14,99 EUR en vez de 15,00.
- El arancel se calcula **íntegro** y la subvención se descuenta después: **lo declarado no baja
  nunca** con la subvención. Abarata lo que el cliente paga, no lo que se declara.

## El peso sale del proveedor, no de la categoría (23-dic-2026)

La estimación del 28-oct-2026 selló cada producto con la mediana de su categoría (1.344 zapatillas a 900 g), y el peso arrastra
el precio a través de `shipping_user_cny`. `scripts/pesos_realistas.py` lo corrige con lo que declara 1688 por variante y, si no
es creíble, con productos semejantes. **Decisión del titular: solo baja, nunca sube** ningún peso ni precio; lo que queda por
debajo de su peso real sale en `por-debajo-de-su-peso.csv` y no se toca.

- **Cambiar el peso no cambia el precio**: después hay que ejecutar `subsidio_de_envio.py <entorno> --solo-bajar --productos
  cambiados.txt`, y otra vez con `--partida 42 --solo-peso` para los bolsos.
- **Las referencias se calculan en PRE y PRO las recibe** (`--referencias`): con 646 productos, PRO comparaba 28 chaquetas
  acolchadas entre sí y las bajaba de 1.150 a 396 g.
- 1688 se queda corto en calzado de adulto: unas botas declaradas en 500 g dieron 613 en la báscula. Lo medido manda (`MEDIDOS`).
- El calzado infantil se reconoce por título y tallas, no por la categoría, que es lo que estaba mal.

## Qué canal puede llevar el pedido

**No todas las líneas admiten de todo, y la que sobra cuesta dinero.** `FZZXR` —la línea de ropa— es
la más barata donde llega, y se decide por la **partida arancelaria**, no por la categoría del
catálogo: capítulos **61** (punto), **62** (excepto punto) y **65** (sombrerería), más el calzado de tela o
sintético (**6401, 6402, 6404, 640520**).

- **El pedido manda sobre el producto**: basta una línea fuera de esos capítulos para que la bolsa
  entera tenga que irse por otro canal.
- **El calzado entró el 16-oct-2026** y faltaba desde el principio: unas zapatillas se cobraban por
  `THPHR` a 96,14 RMB cuando `FZZXR` cotizaba 82,58 para el mismo bulto. 1,81 EUR de más por par,
  sobre 3.497 referencias.
- **Pero la piel auténtica NO** (v197, 13-dic-2026). El 16-oct entró el capítulo 64 entero, y el almacén
  interceptó unas botas 640391: las condiciones de FZZXR solo admiten calzado de tela o sintético. La
  cotización lo aceptaba; quien manda es el almacén, que mira la mercancía. 6403, 640510, 640590 y 6406
  van por mercancía general.
- **El divisor volumétrico sale de la pareja `(canal, país)`** en `carrier_channel_limit`, y un canal
  sin fila cae al global de 6000, que no es el de ninguno. Hoy: `FZZXR` ninguno, `THPHR` y `THZXR`
  8000, `ZBZXRPH` 12000, `DHZXRPH` 18000. Añadir un canal a
  `YUNEXPRESS_ALLOWED_PRODUCT_CODES` **sin sembrar su fila** deja el peso facturable inflado.
- Eso sí, **el precio cotizado no depende de ese divisor**: a `price-trial` se le mandan también las
  dimensiones, así que el volumétrico lo aplica el transportista. El divisor nuestro decide el
  reparto en bultos — y cada bulto son 5 EUR por línea en la UE.

## Cada pedido va en bultos de 2 kg como máximo (13-dic-2026)

**Decisión del titular**: aunque los canales admitan 20-30 kg, cada bulto pesa 2 kg o menos y lleva SU guía.
Así la tarifa guardada (medida hasta 2 kg) cotiza siempre y ninguna compra se bloquea por peso.

- **Un solo reparto** (`ParcelSplitter`) para cotizar (`ShippingQuoteService` → `FulfillmentRouter.cotizarBultos`,
  que suma la tarifa de cada bulto), cobrar (`OrderUseCaseImpl`), declarar (`CustomsDutyLinesService`) y emitir.
- **Respeta el paquete del proveedor**, porque el almacén solo sabe dividir UN paquete en varias guías o juntar
  varios enteros en una: un proveedor de más de 2 kg se divide solo con lo suyo; los que caben se juntan.
- Entre repartos válidos gana el de **menos bultos** (cada uno paga su registro) y luego el de **menos partidas
  por bulto** (cada una paga 5 EUR). El tope es dato: `carrier_channel_limit.max_weight_grams` (v199) y
  `nexadrop.yunexpress.max-parcel-weight-grams`.
- El almacén recibe **un pedido de almacén por grupo de salida** (ver memoria `pedido-de-almacen-por-grupo-de-salida`).

## La tarifa está GUARDADA, y no es una recta en todas partes

Desde el 16-oct-2026 el flete no se pregunta en cada cotización: sale de `carrier_rate`, que un cron
refresca **cada tres horas**. Funciona porque la tarifa del transportista es lineal **a tramos**:

```
flete = registro + precio_por_kg x max(redondeaArriba(peso, escalón), mínimo)
```

- **La tabla guarda los parámetros de cada tramo, no precios por peso.** De ahí sale cualquier peso,
  y por eso se puede enseñar el porte en un listado sin una llamada por producto.
- **No supongas que lo medido en un país vale para los demás.** Costó dos vueltas: el modelo de una
  sola recta encajaba al céntimo en España y fallaba en 27 de los 52 destinos. Se sondean dieciséis
  pesos por destino y se guarda un tramo entre cada par.
- **Hay destinos que tarifan en ESCALERA, y en DOS tamaños.** Emiratos redondea a **100 g** —cobra
  lo mismo de 110 a 200, e interpolar ahí cotizaba 3,65 RMB por debajo de lo que pasa el carrier— y
  Jordania a **10 g**, donde se cobraba 0,60 RMB de MENOS en todo bulto cuyo peso no fuera múltiplo
  de diez.
- **Un desvío que NO crece con el peso es un escalón, no una pendiente mal ajustada.** Es la señal
  que delató Jordania: 0,60 RMB clavados en siete pesos y tres canales. Su pendiente son 0,119 RMB
  por gramo, y 0,60/0,119 son los cinco gramos que le faltaban a cada peso para llegar a su decena.
- El escalón de 100 se ve comparando el sondeo de 101 g con el de 200. El de **10** no: se ve
  preguntando si el 101 cotiza como la recta en 101 o como la recta en 110. Ninguno cuesta una
  llamada extra, porque el 101 y los apoyos de 100 y 120 ya están medidos.
- El escalón es **una columna por canal y país**, y el detector se equivoca hacia el lado seguro a
  propósito: la mayoría de los destinos NO escalona, y ponerle escalón a quien no lo tiene cobra de
  MÁS, que es el error que no se puede permitir.
- **Sin fila medida se cotiza en vivo**, como siempre. La tabla nunca deja al checkout sin respuesta.
- **Lo que se edita a mano en el panel se pisa en el siguiente refresco.** La fuente de verdad es el
  transportista; para que un valor sobreviva hay que desactivar la fila, no editarla.
- `YUNEXPRESS_RATE_SYNC_ENABLED` gobierna el **cron**, no la capacidad de medir: el botón del panel
  mide aunque esté apagado.
- **Se mide fuera de la transacción y se escribe dentro.** Un destino son 36 llamadas al
  transportista —de 30 a 60 s— y después unas decenas de filas. Con el método entero anotado
  `@Transactional`, la conexión del pool quedaba tomada durante toda esa espera de red: Hikari lo
  denunciaba en PRO como fuga aparente a los 30 s. La transacción sigue envolviendo el destino
  COMPLETO, porque sus tramos se leen juntos y una escritura a medias cotiza plausible y falso.
- La recta se quiebra en algún canal —`THZXR` a los 2 kg, `DHZXRPH` a los 5, donde su registro sube
  de 62 a 75—, y por eso la clave lleva el techo del tramo. Hoy casi todo cae en el primero porque el
  bulto no pasa de 2 kg.

Certificarla es `backend/certificacion/cert_tarifa_guardada.py`, que compara la fórmula contra la
cotización real punto por punto. **Comprueba a propósito un peso que NO se sondea** —150 g—: si la
rejilla que se mide y la que se comprueba coincidieran, daría cero siempre sin demostrar nada. Ese
peso es el que delató las dos veces que el modelo se quedaba corto.

## Dos cosas que sorprenden

- **Las 30 reglas de margen están DESACTIVADAS** desde el 30-ago-2026. Quien cobra el margen es el
  recargo. Si buscas por qué una regla «no se aplica», es que ninguna se aplica.
- **Una regla de margen por CATEGORÍA alcanza a todas sus subcategorías, y manda la del nivel más cercano**
  (17-dic-2026): Calzado 100 % y Calzado › Zapatillas 60 % → la zapatilla cobra 60 % y la bota 100 %. El nivel
  manda antes que el país, el rango de coste o la posición, que solo desempatan dentro de un mismo nivel.
  `MarginService` sube por el árbol en memoria (lo carga con las reglas, cada 5 min o al invalidar). Hasta
  entonces casaba solo con la categoría EXACTA, y como los productos cuelgan del último nivel, una regla sobre
  una categoría de primer nivel no cobraba en ninguno. `CATEGORY_GROUP` sigue casando por la categoría exacta.
- **El desglose del admin enseña la Ganancia** = lo cobrado − las dos bolsas − lo que se paga en
  China. No es el margen.

## Antes de tocar un cálculo

Todo precio y todo formateo **se calculan en el backend**; el front no recalcula nada. Y mira la
fecha de la regla: media docena de estas cambiaron entre agosto y octubre de 2026, y las pruebas
viejas que sigan verdes pueden estar comprobando el modelo anterior.
