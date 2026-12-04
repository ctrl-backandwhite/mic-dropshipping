# Declaración aduanera: identificadores de producto de la UE (PID)

Desde el **1-nov-2026** la aduana de la UE exige identificadores de producto en los envíos B2C de hasta
150 EUR. YunExpress los recibe dentro de **cada elemento de `declaration_info[]`** de
`POST /v1/order/package/create`: `mpid`, `nspid`, `spid` (string, 0-2350 caracteres, varios valores
separados por coma ASCII, cada uno de 70 como máximo, sin valores de relleno). El esquema no los marca
como obligatorios, pero sin ellos la aduana retiene el paquete. Guía: `docs/yunexpress/pid-ue-2026/`.

## Qué se manda

Lo calcula `application/service/IdentificadoresDeProducto` (puro) a partir del producto y la variante:

| Campo | Valor | Fuente |
|---|---|---|
| `mpid` | `NX036-<externalId>[-<variante.externalId>]` | `product.external_id`, `product_variant.external_id` |
| `nspid` | `1688-<externalId>[-<supplierSkuId>]` (si el origen no es 1688: `<ORIGEN>-...` en mayúsculas ASCII) | `product.source`, `product_variant.supplier_sku_id` |
| `spid` | el `barcode` de la variante, **solo** si es GTIN-8/12/13/14 con dígito de control módulo 10 | `product_variant.barcode` |
| `sales_url` | `${nexadrop.storefront.base-url}/catalog/<slug>`; vacía si no hay slug; **nunca la URL de 1688** | `product.slug` |

Saneado: ASCII `[A-Za-z0-9._-]`, máximo 70 caracteres por valor, y se descartan los valores de relleno
(un solo carácter, `N/A`, solo ceros, el mismo carácter repetido). Una pieza de variante de relleno se
omite; si lo que es de relleno es el `externalId` del producto, el PID queda vacío.

## Fusión de líneas

`DeclaracionDelPedido` fusiona artículos por partida + descripción + origen (la misma clave del derecho de
3 EUR). Al fusionar, `mpid`/`nspid`/`spid` concatenan los valores **distintos**, en orden, separados por
coma. Si un campo pasara de **2350 caracteres**, la línea fusionada se parte en tantas como haga falta;
cada trozo conserva su cantidad y su valor (el total declarado no cambia).

`Linea.urlVenta` sigue siendo la URL del proveedor y solo la usa 4PX (que no entra en la UE y no se toca);
`Linea.salesUrl` es la ficha de la tienda y es la que viaja en YunExpress.

## Declaración por bulto

Cada guía declara **lo que lleva ese bulto**: `DeclaracionDelPedido.lineasDeBulto(order, bin)` construye las
líneas desde las unidades del bulto (cantidad = unidades del artículo en él, valor = su precio × unidades,
PID = los de esos artículos), fusionadas con la misma clave que `lineasDe`. Antes se recortaban las líneas
fusionadas del pedido indexándolas con el índice de artículo de las unidades; si una fusión (o la partida
por 2350) cambiaba el número de líneas, el bulto declaraba cantidades de otro artículo. `lineasDe(order)`
sigue siendo la declaración del pedido entero (comprobaciones previas, 4PX). Los derechos de 5 EUR salen
de `CustomsDutyLinesService.parcelsOf`, que cuenta claves distintas por bulto con la misma clave: coincide
con las líneas declaradas (solo una partición por 2350, caso extremo, añadiría una línea).

## Bloqueo antes de emitir

`YunExpressFulfillmentService.requireCompleteCustoms` corta con **fallo PERMANENTE** un envío a un país de
la UE (`UnionEuropea`) cuyas líneas no lleven `mpid` o `nspid`, con el motivo «sin identificador M-PID
(mpid), obligatorio en la UE: <sku>». Es la red de seguridad: con `externalId` obligatorio no debería
ocurrir.

## Copia archivada

`FulfillmentProvider.DeclaredLine` lleva `mpid`, `nspid`, `spid` y `salesUrl`; se guardan en
`order_shipment.declaration_json` (jsonb, sin migración). Los envíos anteriores no los tienen (nulos).

## Ejemplo de `declaration_info[]` (producto 1688 típico, destino ES)

Con variante y `supplierSkuId`:

```json
{"name_en":"Men's quartz watch","name_local":"男士石英手表","quantity":1,"unit_price":12.5,
 "unit_weight":0.3,"currency":"EUR","hs_code":"9102190000","material":"alloy","purpose":"daily use",
 "sales_url":"https://nx036.com/catalog/reloj-cuarzo-1000019252366","sku_code":"SKU-1",
 "mpid":"NX036-1000019252366-6115376535433","nspid":"1688-1000019252366-6115376535433"}
```

Variante sin `supplierSkuId`: `"nspid":"1688-1000019252366"`. Sin GTIN válido no aparece `spid`.

## Pruebas

`IdentificadoresDeProductoTest`, `YunExpressRequestsTest`, `YunExpressDeclarationSourcesTest`,
`YunExpressDeclaracionAgrupadaTest`, `YunExpressCustomsBloqueoTest`, `ShipmentDeclarationPersistenceIT`.
