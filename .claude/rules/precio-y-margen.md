---
description: Cómo se forma un precio en NX036 — el modelo de negocio, que no se deduce del código y cambió varias veces
globs: ["src/main/java/**/service/*Pricing*", "src/main/java/**/service/*Margin*", "src/main/java/**/service/*Customs*", "src/main/java/**/service/*Discount*", "src/main/java/**/money/**", "src/main/java/**/usecase/impl/*Order*", "src/main/java/**/usecase/impl/*Cart*"]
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
- **Con MOQ > 1 se aplica un porcentaje configurable del margen** (por defecto, la mitad).

## El porcentaje más inmediato MANDA, no se suma

**Regla del titular (28-sep-2026):** si un tramo de cantidad declara su porcentaje, ese es **EL**
porcentaje de ese tramo y **sustituye** a los del producto —margen interno **y** recargo—. No se
acumula. Antes se cobraban los dos: unas chanclas con 300 % de producto y 200 % de tramo cobraban
ambos.

El porcentaje del tramo se escribe en `surcharge_pct`, que es el que manda.

## Las dos bolsas de subvención

`shipping_user_cny` descuenta del **porte** y `duty_user_cny` del **arancel**. Son **estancas**: lo
que sobre de una NO cubre la otra; el sobrante queda como ganancia. Se cuentan **una vez por
producto, no por unidad** — el proveedor manda un solo bulto tenga el cliente una unidad o cinco.

## Rebajas, campañas y cupones

- **El porcentaje de una campaña son PUNTOS DE MARGEN**, no un porcentaje del precio final. El suelo
  es el precio base.
- **La rebaja del escaparate SÍ alcanza a los tramos** (27-sep-2026); los cupones y el referido
  **no** alcanzan al mayoreo.
- **La rebaja se aplica al precio base y NO toca las dos bolsas de subvención.**

## Aduana

- **El derecho de la UE de 3 EUR se cobra por partida arancelaria y por bulto**, no por producto ni
  por unidad. Por eso un producto **sin país de origen abre su propia línea** y cuesta 3 EUR más: el
  origen forma parte de la terna que decide si dos productos comparten línea.
- El arancel se calcula **íntegro** y la subvención se descuenta después: **lo declarado no baja
  nunca** con la subvención. Abarata lo que el cliente paga, no lo que se declara.

## Dos cosas que sorprenden

- **Las 30 reglas de margen están DESACTIVADAS** desde el 30-ago-2026. Quien cobra el margen es el
  recargo. Si buscas por qué una regla «no se aplica», es que ninguna se aplica.
- **El desglose del admin enseña la Ganancia** = lo cobrado − las dos bolsas − lo que se paga en
  China. No es el margen.

## Antes de tocar un cálculo

Todo precio y todo formateo **se calculan en el backend**; el front no recalcula nada. Y mira la
fecha de la regla: media docena de estas cambiaron entre agosto y octubre de 2026, y las pruebas
viejas que sigan verdes pueden estar comprobando el modelo anterior.
