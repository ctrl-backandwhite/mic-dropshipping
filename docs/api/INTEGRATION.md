# NexaDrop — Guía de integración para partners

> Última actualización: 2026-12-22. Versión API: `1.1.0`. Token TTL: 12 h.

NexaDrop expone una API B2B (server-to-server) para que tu plataforma de e‑commerce:

1. Lea el catálogo (productos, categorías, variantes, proveedores) con **precio por país de mercado** (cabecera `X-Country`).
2. Cree pedidos dropship por **API directa (JWT)** o por **webhook inbound firmado (HMAC)**.
3. Pague esos pedidos desde su plataforma con **wallet / tarjeta / PayPal / USDT**.
4. Reciba notificaciones de cambios de estado (webhooks salientes).

> **Precios y aduana (importante para la UE):** el precio del catálogo depende del país de mercado
> (canal INTEGRATION, con reglas de margen por país) y los pedidos con destino UE llevan el recargo de
> aduana DDP (5 EUR por partida arancelaria y bulto) plegado en el importe de envío, y ese recargo también
> forma parte de la base del IVA. Ver §4 y §5.4.

Todo el contrato vive en `/swagger-ui.html` (protegido por sesión admin/operator) y `/v3/api-docs/{partner|storefront|admin}`.

---

## 1. Modelo de identidades

| Identidad | Cómo se obtiene | Para qué sirve | TTL |
|---|---|---|---|
| **Cookie de sesión** (solo la web) | `POST /api/auth/login` con `X-Client: web` (§6 quinquies) | UI admin, gestionar shops/API keys/perfil | 24 h sin uso, 7 días en total |
| **JWT de usuario** | `POST /api/auth/login` sin esa cabecera (app y scripts) | Lo mismo, con `Authorization: Bearer` | 1 h, renovable |
| **JWT bearer** | `POST /oauth2/token` con `client_credentials` | Toda llamada a `/api/v1/partner/**` | **12 h** |
| **HMAC shop secret** | `POST /api/me/shops/{id}/inbound-secret/rotate` | Firmar webhooks inbound desde tu tienda | hasta rotación |

El JWT lleva 3 claims relevantes:

```jsonc
{
  "sub": "<client_id>",
  "scope": "catalog.read orders.write shop.sync",
  "plan": "sandbox | paid",           // tier de rate limit
  "plan_code": "FREE | STARTER | PRO | ENTERPRISE | OVERRIDE",
  "owner_user_id": "<uuid>"           // dueño del client si vino del self-service
}
```

---

## 2. Crear credenciales OAuth desde tu cuenta

Como partner logueado, generas tus propias credenciales sin pedírselas al admin:

```http
POST /api/me/api-keys
Cookie: SESSION=...
X-XSRF-TOKEN: ...
Content-Type: application/json

{
  "name": "Mi backend de Shopify",
  "scopes": ["catalog.read", "orders.write", "shop.sync"]
}
```

Respuesta (201):

```json
{
  "clientId":     "pk_a1b2c3d4_R8tK2pXq",
  "clientSecret": "sk_8z…(40 chars)",
  "name":         "Mi backend de Shopify",
  "scopes":       ["catalog.read","orders.write","shop.sync"],
  "createdAt":    "2026-05-21T18:00:00Z",
  "message":      "Guarda ahora el clientSecret: no se volverá a mostrar."
}
```

- Límite: 5 keys activas por usuario.
- `GET /api/me/api-keys` → lista (sin secrets).
- `DELETE /api/me/api-keys/{clientId}` → revocación.

---

## 3. Obtener el JWT

```bash
curl -X POST https://api.tu-host/oauth2/token \
  -u "$CLIENT_ID:$CLIENT_SECRET" \
  -d "grant_type=client_credentials&scope=catalog.read orders.write shop.sync"
```

```json
{ "access_token": "eyJ…", "token_type": "Bearer", "expires_in": 43200 }
```

---

## 4. Catálogo: productos, categorías, variantes (todo con filtros)

Endpoints bajo `/api/v1/partner/catalog/**` (scope `catalog.read`):

| Verbo | Path | Qué hace |
|---|---|---|
| GET | `/products` | Listado con filtros: `q`, `categoryId`, `minPrice`, `maxPrice`, `shipFrom`, `shippingSubsidy`, `selfPickup`, `hasVideo`, `minRating`, `inventoryMin`, `certification`, `sort` |

`shippingSubsidy=true` devuelve solo los productos con **bolsa de subvención del porte**
(`shipping_user_cny > 0`), que es lo que abarata el envío al comprador. Sustituyó el 12-oct-2026 a
`freeShipping`, que filtraba por una marca del producto que está a falso en todo el catálogo.
| GET | `/products/{slug}` | Detalle (incluye variants, priceTiers, imágenes, video) |
| GET | `/products/by-id/{uuid}` | Detalle por UUID |
| GET | `/products/{productId}/variants` | Variantes de un producto (sku, price, stock, options) |
| GET | `/variants/{id}` | Detalle de una variante |
| GET | `/products/{productId}/variants/by-sku/{sku}` | Resolver variante por SKU del partner |
| GET | `/bestsellers?categoryId=…` | Trending por categoría |
| GET | `/categories` | Lista plana |
| GET | `/categories/tree` | Árbol parent→hijos |
| GET | `/categories/{idOrSlug}` | Detalle |
| GET | `/categories/{idOrSlug}/children` | Hijos un nivel |
| GET | `/categories/{idOrSlug}/breadcrumb` | Ruta breadcrumb |
| GET | `/categories/{idOrSlug}/products` | Productos en la categoría |

**Sin datos del proveedor (22-dic-2026).** Una clave de socio se obtiene por autoservicio, así que ninguna respuesta
lleva origen, enlace, identificador externo, proveedor, marca de fábrica, textos en chino ni fotos alojadas fuera de
nuestro almacén (esas salen como `null` o no salen). `source`, `externalId`, `sourceUrl`, `supplier` y `brand` son
siempre `null`. Se retiran para los socios: el filtro `supplierId` (se ignora), `GET /suppliers` (devuelve `[]`),
`GET /suppliers/{id}`, `/suppliers/{id}/products` y `/products/by-external/{source}/{externalId}` (404). Un
administrador las conserva.

### Stock en cada respuesta

`ProductSummaryView` (listados) ahora incluye:

```jsonc
{
  "inventoryCount": 3620,   // rollup del proveedor
  "availableUnits": 3620    // suma de stock por variantes activas
}
```

`ProductDetailView.variants[i].stock` da el stock granular por variante (color/size).

### Sort soportados

`best_match` (default), `price_asc`, `price_desc`, `newest`, `sales`, `rating`, `inventory`, `lists`
(`lists` es alias de `sales`).

### Precio por país de mercado (cabecera `X-Country`)

Los precios del catálogo partner se calculan en el canal **INTEGRATION** y **dependen del país de mercado**:
si existe una regla de margen con `country_code` para ese país, gana sobre la regla global del canal.

- Envía **`X-Currency: <ISO-3>`** (p. ej. `X-Currency: EUR`) para elegir en qué moneda quieres los
  importes. Los campos `displayPrice` y `displayFormatted` salen ya convertidos y formateados con esa
  moneda; sin la cabecera se usa la de por defecto. **Es tan determinante como el país y hasta el
  25-sep-2026 no estaba documentada.**
- Envía **`X-Country: <ISO-2>`** (p. ej. `X-Country: ES`) en las llamadas de catálogo para intentar
  fijar el mercado al que vendes.
- **Pero no siempre gana.** Desde el 26-ago-2026 el orden real es: (1) el país de registro del usuario
  identificado, (2) la cabecera del CDN (`CF-IPCountry`), y (3) `X-Country`, **solo para invitados y solo
  si el CDN no dijo nada**. En producción, detrás de Cloudflare, el CDN manda y tu `X-Country` se
  descarta.
- **Excepción del administrador (17-dic-2026).** Si quien llama es un ADMIN (`ROLE_ADMIN`) y manda
  `X-Country` con un ISO-2 válido (dos letras A-Z; se normaliza a mayúsculas), ese país GANA incluso sobre
  su ficha: es lo que permite al selector de país del escaparate enseñar los precios reales (con el margen
  de ese país) y no solo otra moneda. Una cabecera inválida (`c0l`, `COL`, vacía…) se ignora y manda la
  ficha. Para cualquier otro rol no cambia nada. La caché de precios ya incluye el país en su clave.
- Consecuencia práctica para un integrador: el precio **no es determinista** por mucho que mandes la
  cabecera, porque la geolocalización del CDN gana. Si necesitas un mercado fijo, píde­lo al abrir la
  cuenta en vez de confiar en `X-Country`.
- La razón del cambio es de seguridad: `X-Country` lo pone quien llama, así que era falsificable y el
  margen depende del país.
- Sin país resuelto, se aplican las reglas de margen sin país (comportamiento base del canal INTEGRATION).

> El recargo de **aduana UE** (5 EUR por partida arancelaria y bulto) NO se aplica en el catálogo: se calcula
> al crear el pedido, según el **país de envío** del pedido (no `X-Country`). Ver §5.4.

### Categorías ocultas en la app móvil (cabecera `X-Client: mobile`, v203, 14-dic-2026)

Por las políticas de Google Play, la app móvil **no enseña** ciertas categorías ni sus descendientes. Decisión del
titular del 14-dic-2026: **solo en la app**; la web y los partners no cambian.

- La app manda `X-Client: mobile` en **todas** sus peticiones (la misma cabecera que ya decide el retorno del pago).
  Sin ella, o con un valor desconocido, todo es como siempre. Falsificarla no da nada: solo recorta el catálogo.
- Marca: `category.oculta_en_app` (por defecto `false`). La migración v203 la pone a `true`, por **slug**, en
  `moda-int-04`, `moda-int-14`, `bebe-rc-06` e `ind-fer-07` y en todas sus descendientes; el servidor además expande
  las descendientes en cada lectura (una subcategoría nueva bajo una oculta hereda la marca).
- Con la cabecera, **ninguna** de estas respuestas contiene esos productos o categorías: listado y búsqueda por
  texto (`/api/catalog/products`, camino de OpenSearch y camino de BD), `/api/search`, `/api/catalog/bestsellers`,
  `/trending`, `/newest`, `/home/sections`, `/products/suggest`, relacionados, `/tags/{tag}/products`,
  `/api/me/favorites` y el historial `/api/me/product-views`, y el árbol y la lista de categorías.
- **404** (`NotFoundException`) con la cabecera: la ficha de un producto de esas categorías (por slug, por id y por
  identificador externo) y `GET /api/catalog/categories/{idOrSlug}`, `/children`, `/breadcrumb` y `/products` de una
  categoría oculta.
- **Cachés:** las respuestas con y sin `X-Client: mobile` no comparten entrada. La cabecera `Vary` de las respuestas
  de `/api/catalog/**` incluye ahora `X-Client`: un CDN o proxy debe variar por ella.

### Promociones por canal (v205, 16-dic-2026)

Cada promoción (rebaja automática **y** cupón) se dirige a la **web**, a la **app** o a **ambas**. La app se
identifica con `X-Client: mobile`, igual que en las categorías ocultas; sin cabecera es la web.

- **Admin** `GET/POST/PUT /api/admin/promotions`: campo nuevo `audience` (`"WEB" | "APP" | "BOTH"`) en entrada y salida.
  En blanco o ausente = `BOTH`; un valor desconocido responde 422 (`BR001`, «Canal no válido»). Lo existente quedó en `BOTH`.
- **`kind` sigue a `code`.** Con código, el servidor guarda `COUPON` (o `REFERRAL` si se pidió) aunque llegue
  `SEASONAL`; sin código, `kind` tiene que ser `SEASONAL`, `FLASH` o `CLEARANCE` o responde 422 (`BR001`). El front manda
  `COUPON` si hay código y `SEASONAL` si no. La migración v205 corrigió las filas antiguas con código y kind automático.
- **Precio de escaparate** (listado, ficha, portada): solo cuentan las rebajas automáticas sin código cuya `audience` alcanza
  al cliente. La combinación no cambia: entre las automáticas gana la que más descuenta (sea cual sea su ámbito), nunca se
  suman, el % de campaña son puntos de margen y el precio no baja del precio base. En un empate de precio manda la
  `priority` y, si también empata, el id menor.
- **Cupón** de otro canal: el checkout lo rechaza con «Este cupón no es válido en la app» / «Este cupón no es válido en la web».
- **Cartel** `GET /api/catalog/promotions/live`: solo rebajas automáticas, sin código y del canal del cliente (un cupón no se
  anuncia nunca). Varía por `X-Client`.
- **Cachés:** el precio cacheado y la ficha incluyen app/web en la clave. Crear, editar, pausar o borrar una promoción vacía
  también `home-sections` y avisa a las demás réplicas.

### Lo que se puede ver sin sesión (22-dic-2026)

| Ruta | Sin sesión | Con sesión |
|---|---|---|
| `/api/catalog/bestsellers`, `/products/trending` | solo `page=0`, `size` máx. 100 | `size` máx. 100 |
| `/api/catalog/products/newest`, `/categories/{idOrSlug}/products` | solo `page=0`, `size` máx. 24 | `size` máx. 100 |
| `GET /api/catalog/tags/{tag}/products` | `limit` máx. 24 (ordenados por ventas) | `limit` máx. 100 |
| `POST /api/catalog/products/search-by-image` | máx. 12 resultados, sacados de la primera página | máx. 24 |
| `GET /api/catalog/products/suggest` | `limit` máx. 20 | igual |
| `POST /api/catalog/products/import-url` | **401** | igual que antes |

Un invitado que pide `page` mayor que 0 recibe **401** con código `LOGIN_REQUIRED_TO_SEE_MORE` y el mensaje en su
idioma. Un `size` mayor que el tope no es un error: se recorta. El prerender de la web pagina con la cabecera
`X-Prerender-Token` (el testigo del limitador).

Las respuestas públicas ya no nombran al proveedor: `POST /api/catalog/shipping/quote` y
`GET /api/catalog/shipping/rates` pierden `supplierId`, y `GET /api/catalog/shipping/zones` pierde `supplierId` y
`supplierName`. `GET /api/pod/blank-products` devuelve en `price` el precio de **venta** (antes el coste) y añade
`currency`; `mainImage` es `null` si la foto no está en nuestro almacén.

---

## 5. Conectar tu shop + sync inverso (HMAC)

```http
# 1) Conectar
POST /api/me/shops
{ "platform": "shopify", "shopHandle": "mi-tienda", "accessToken": "shpat_…" }

# El accessToken se cifra con AES-256-GCM antes de guardarse.

# 2) Generar secret HMAC (una sola vez)
POST /api/me/shops/{shopId}/inbound-secret/rotate
→ { "inboundSecret": "<43 chars>", "inboundUrl": "/api/v1/integrations/shops/{shopId}/orders" }
```

### Qué se publica en tu tienda (22-dic-2026)

`sync` y la publicación de un producto mandan a Shopify o WooCommerce el **precio de venta** de NX036 (canal de
integración y país de tu cuenta), en **la divisa que declara tu tienda** (se le pregunta antes de publicar), con
título y descripción en el idioma de tu cuenta (inglés si falta). No viaja ningún dato del proveedor. Solo se publican
productos activos de categorías activas. Si no se puede, el resultado lleva el motivo:
`SHOP_PRODUCT_NOT_AVAILABLE`, `SHOP_PRODUCT_NOT_TRANSLATED` o `SHOP_PRICE_UNAVAILABLE` (divisa no soportada o sin
precio). La respuesta de tu tienda no se copia en el error y se leen como mucho 64 KB de una confirmación.

### Webhooks salientes de socio

Cada evento de pedido (`order.*`) llega **solo al socio que creó el pedido**; los pedidos del escaparate no se avisan a
ningún socio. `test.ping` sigue llegando a todos los que tienen URL.

### Recibir pedidos desde tu tienda → crea orden NexaDrop

```http
POST /api/v1/integrations/shops/{shopId}/orders
X-NX-Signature: <hex_hmac_sha256(body, inboundSecret)>
Idempotency-Key: <tu_order_id>

# acepta shape canónico NexaDrop:
{
  "externalOrderId": "shop-1234",
  "items": [{"productId":"uuid","quantity":2}],
  "shippingAddress": {"fullName":"Ada","line1":"Baker St","houseNumber":"221B","city":"London","country":"GB"}
}

# o shape Shopify-like (el número de casa puede venir como `houseNumber` o `house_number`):
{
  "id": "shop-1234",
  "line_items": [{"sku":"NX-001","quantity":2}],
  "shipping_address": {"name":"Ada","address1":"…","zip":"EC1A1","country_code":"GB"}
}
```

Resolución de productos del payload:
1. `productId` UUID explícito si lo mandas
2. `sku/remoteProductId/product_id` → busca en `shop_product_listing.remote_product_id`
3. Fallback: `Product.externalId` global

Respuesta: `201 + OrderView` (asociado a tu user). Firma inválida → `401`. SKU sin match → `422`.

### 5.4 Crear y consultar pedidos por API directa (JWT, sin webhook)

Alternativa al inbound HMAC: crea el pedido directamente con tu **JWT** (scope `orders.write`). Endpoints bajo
`/api/v1/partner/orders`:

| Verbo | Path | Qué hace |
|---|---|---|
| POST | `/api/v1/partner/orders` | Crea un pedido dropship (scope `orders.write`) |
| GET | `/api/v1/partner/orders` | Lista tus pedidos |
| GET | `/api/v1/partner/orders/{id}` | Detalle de un pedido |

> ⚠️ **`Idempotency-Key` NO se lee en esta ruta.** El controlador de pedidos de socio no declara esa
> cabecera, así que mandarla no protege de nada: **un reintento crea un segundo pedido**. Sí funciona en
> el pago (`/api/v1/partner/payments`) y en el webhook de entrada. Hasta que se corrija, protege tú el
> reintento con `externalOrderId`, que sí es tuyo y se guarda.

```http
POST /api/v1/partner/orders
Authorization: Bearer <JWT>

{
  "externalOrderId": "shop-1234",
  "items": [{ "productId": "uuid", "quantity": 2 }],
  "shippingAddress": { "fullName": "Ada", "line1": "Gran Vía", "houseNumber": "12B", "city": "Madrid", "country": "ES" }
}
```

**Número de casa (`houseNumber`, v192, 7-dic-2026).** Campo opcional (máx. 50 caracteres) de toda dirección
—`shippingAddress`, `billingAddress` y las direcciones guardadas—, aparte de `line1`. Va al transportista en
su campo propio y pegado a la calle en la línea que se imprime en la etiqueta («Gran Vía 12B»). Sin él, `line1`
se usa tal cual. Los detalles de pedido (`/api/me/orders/{id}`, panel de admin) lo devuelven en
`shippingAddress.houseNumber` / `billingAddress.houseNumber`.

**Aduana UE (DDP) al crear el pedido.** El total se calcula con el **país de envío** (`shippingAddress.country`),
no con `X-Country`. Para destinos UE se añade el recargo de aduana: **5 EUR por partida arancelaria y por bulto**
(3 de arancel de la Unión + 2 de tasa de gestión), que se **pliega dentro del importe de envío** del pedido. El DTO
de pedido (`subtotal / shipping / tax / total`) **no** desglosa la aduana como línea aparte: la verás como mayor
`shipping`/`total`.

**Base del impuesto (`tax`), en destinos DDP:** `(subtotal − descuento) + porte cobrado + arancel cobrado`. Desde el
9-dic-2026 el arancel y la tasa **sí** entran en la base: cuando se le cobran al comprador en la venta son
contraprestación (anexo de la Comisión a las notas explicativas del IVA, 6-oct-2026). Lo que cubren las bolsas de
subvención no lo paga el comprador y no grava. En DDU `tax` es 0. En esta API de socios los importes
siguen **sin** IVA y `tax` va aparte; el IVA dentro del precio (28-dic-2026) es solo del escaparate (§5.5). Detalle y fuentes:
`docs/aduana/BASE-IVA-UE-2026-12-09.md` en el repositorio principal.

**Errores relevantes:**

| Situación | Respuesta |
|---|---|
| Valor declarado supera el umbral de minimis del país y su política es `BLOCK` | `422 CUSTOMS_THRESHOLD_EXCEEDED` (se rechaza **antes** de cobrar) |
| Producto/variante sin match | `422` |
| Ningún canal de transporte admite el pedido para ese destino (mercancía, batería, tope de valor) | `422 SHIPPING_NOT_AVAILABLE` (el pedido **no se crea**, ya no nace con envío 0 y sin canal) |
| Algún producto no tiene partida arancelaria | `422 SHIPPING_PRODUCT_WITHOUT_CUSTOMS_CODE` |
| Falta scope `orders.write` | `403` |

> El desglose de aduana es información interna: no viaja en el detalle de producto de un JWT partner
> (`catalog.read`). Lo que sí recibes es el arancel ya resuelto del pedido.

### 5.4 bis Direcciones guardadas: `/api/me/addresses` (v192, 7-dic-2026)

`GET/POST /api/me/addresses` y `PUT/DELETE /api/me/addresses/{id}` (sesión del comprador). Campos de la dirección:

| Campo | Entrada | Notas |
|---|---|---|
| `label` | opcional, ≤60 | «Casa», «Oficina»… |
| `fullName` | obligatorio, ≤120 | destinatario |
| `phone` | opcional, ≤40 | |
| `email` | opcional, email válido, ≤100 | **destinatario**. Si va vacío, el servidor usa el email de la cuenta (al crear y al editar), así que la respuesta siempre lo trae |
| `line1` | obligatorio, ≤200 | calle, sin el número |
| `houseNumber` | opcional, ≤50 | número de casa; más de 50 → `400` |
| `line2` | opcional, ≤200 | piso, puerta… |
| `city`, `state`, `postalCode`, `country` | como siempre | `country` ISO-2; el código postal se valida por país |
| `isDefault` (entrada) / `default` (salida) | bool | dirección por defecto |

En el checkout con `shippingAddressId`, el pedido copia `houseNumber` y `email` de la dirección guardada; si la
dirección no tiene email (anterior a v192), el pedido usa el email de la cuenta del comprador. En los pedidos
antiguos sin email de destinatario, el alta de la guía lo rellena en memoria con el de la cuenta.

### 5.5 Envío: cotizar y elegir canal (storefront)

`POST /api/shipping/quote` cotiza el carrito y devuelve las formas de envío entre las que se puede elegir.
**Un pedido solo se crea si hay un canal que admita su mercancía**: se comprueba al cotizar, al crear el pedido y
otra vez justo antes de emitir cada guía, con la misma función.

Petición (campos nuevos en negrita, ambos opcionales):

| Campo | Qué es |
|---|---|
| `shippingOptionCode` | Código del canal elegido (`options[].code`) |
| **`shippingCarrier`** | Transportista de la opción elegida (`options[].carrier`: `YUNEXPRESS`, `FOURPX`). Con él la opción se casa por (transportista, código); sin él, solo por código, que es lo anterior y puede confundir dos canales que usan el mismo código. El mismo campo se acepta en `POST /api/me/orders/checkout` |

Cada elemento de `options[]`: `code`, `amountUsdCents`, `amountFormatted`, `etaMinDays`, `etaMaxDays`,
`carrierName` (nombre visible), **`carrier`** (identificador interno) y **`lineType`** (`ROPA`, `GENERAL`,
`CON_BATERIA`, `MIXTA`, `DESCONOCIDA`: la clase de línea, derivada de la regla del canal en `carrier_channel_rule`).
**`MIXTA`** (19-dic-2026) es la combinación de dos líneas del mismo transportista —una general para la mercancía sin batería
y una con batería para la que la lleva— que se ofrece a un carrito que mezcla las dos clases, además de la línea común de
siempre; su `code` es compuesto (`THPHR+THZXR`) y se devuelve tal cual en `shippingOptionCode`. Cada bulto sale con su guía por
la línea de su clase. Ver `docs/envio-mixto.md`.
Una opción `CON_BATERIA` solo se ofrece a una cesta SIN batería cuando es la única línea que llega al
destino (hoy, Chile y Malta para mercancía general); si hay otra, se retira.

Desde el 19-nov-2026 cada opción lleva además **`netAmountUsdCents`** y **`netAmountFormatted`**: lo que el
comprador PAGA por ella, es decir, su precio menos la bolsa de envío de la cesta, sin bajar de cero. Es el
precio que enseña el checkout web, tanto en la tarjeta de la opción como en la línea «Envío» del resumen
(el neto de la opción aplicada coincide con `shippingNetFormatted`). `amountUsdCents`/`amountFormatted`
siguen siendo el precio íntegro, y los campos `shippingSubsidy*`/`customsSubsidy*` siguen viajando, pero el
checkout web ya no los pinta: enseña un solo importe por concepto (`shippingNetFormatted`,
`customsNetFormatted`).

**El arancel, sin su IVA (29-dic-2026).** Los campos `customs*Formatted` van a su importe oficial (5,00 EUR por partida) y no llevan IVA:
el suyo va dentro del precio de los productos que no tienen el arancel cubierto. La suma sigue cuadrando: subtotal − descuentos + envío +
arancel = total. `purchaseDiscountUsdCents` y `purchaseDiscountFormatted` incluyen el IVA de los aranceles que no se cobran.

**IVA dentro de los importes (28-dic-2026).** `saleTax` dice qué pasa con el impuesto, en la cotización, en el detalle del
producto (`GET /api/catalog/products/{slug}`) y en el pedido (`GET /api/me/orders/{id}`):

| `saleTax.mode` | Qué significa | Qué enseñar |
|---|---|---|
| `INCLUDED` | Todos los `*Formatted` llevan el IVA dentro y suman el total | «IVA incluido», sin línea. `taxFormatted` llega vacío y `taxRateBps`, a 0 |
| `ON_DELIVERY` | El total NO lleva IVA. `rateBps` es el tipo y `amountFormatted`, la estimación | La estimación, fuera del total |
| `NONE` | No hay impuesto, o es un pedido anterior al cambio | `taxFormatted`, si llega |

Los campos en céntimos de dólar (`subtotalUsdCents`, `amountUsdCents`, `customsHandlingUsdCents`, `discountCents`…) van siempre
**sin** IVA, salvo `totalUsdCents`, que es lo que se cobra.

Campos nuevos de la respuesta: **`selectedShippingCarrier`** (transportista de la opción con la que se calculó el
desglose) y **`shippingBlockedReason`** (`PRODUCTO_SIN_PARTIDA` o `SIN_CANAL_ADMISIBLE` cuando `supported` es
`false` por culpa de la mercancía y no del destino; `null` en el resto).

Reglas que cierran en falso (lo que no se sabe, no pasa):

- Un canal sin regla activa en `carrier_channel_rule` no se ofrece ni se emite.
- `battery_type` vacío o nulo se trata como «con batería»: solo `NONE` explícito va por las líneas 普货.
- Un producto sin partida arancelaria no cotiza por ningún canal.
- La tarifa de reserva por tabla de zonas (sin canal) ya no se ofrece.

### 5.5 bis El peso del carrito y qué añadirle: `POST /api/catalog/cart-suggestions` (24-dic-2026, alpha.20)

Exige sesión y admite 20 peticiones por minuto. **Es orientativo**: con 401, 429 o cualquier error, el carrito se pinta igual y el
bloque no aparece. El país es el de quien compra y la moneda, la de `X-Currency`; el importe definitivo sale al cotizar el envío
con la dirección (5.5).

```json
{ "lang": "es", "items": [ { "productId": "…", "variantId": "…", "quantity": 1 } ] }
```

`parcel` describe el envío tal y como va; no dice en cuántos paquetes (desde `0.1.0-alpha.37`). Es nulo si el carrito está vacío, no se puede enviar o no se pudo cotizar.

| Campo | Qué es |
|---|---|
| `weightGrams` | Lo que factura el transportista por todos los paquetes: el peso real o el volumétrico, según la línea |
| `freeGrams` | Lo que cabe en el paquete con más sitio |
| `capacityGrams` | Lo que admite un paquete (2000) |
| `freeShipping` | La subvención cubre el envío entero |
| `shippingFormatted` | Lo que se paga de envío, ya formateado |
| `sameCostGrams` | Lo que se puede añadir por el mismo precio. Nulo donde cada gramo cuenta (España) o el envío ya es gratis |

`items` trae como mucho tres productos, cada uno comprobado contra el cálculo del pago:

| Campo | Qué es |
|---|---|
| `id`, `slug`, `title`, `image` | El producto |
| `weightGrams` | Lo que pesa su variante más pesada |
| `hasVariants` | Hay que elegir talla o color antes de añadirlo |
| `shippingEffect` | Qué pasa con el envío que se paga: `SIGUE_GRATIS`, `QUEDA_GRATIS`, `IGUAL`, `SUBE` o `BAJA` |
| `shippingDeltaFormatted` | Cuánto sube o baja, sin signo. Nulo si no cambia |
| `dutyDeltaFormatted` | Cuánto sube el arancel que se paga. Nulo si no sube |
| `motivo` | `DUTY` si comparte línea de aduana con el carrito y no suma arancel; `SHIPPING` si no |
| `dutyExtraFormatted` | Cero cuando `motivo` es `DUTY`; nulo si no |
| `shippingExtraFormatted` | Lo que sube la tarifa del transportista, sin contar la subvención |
| `shippingAloneFormatted` | Lo que costaría enviarlo suelto. Solo con `motivo` `SHIPPING` |

`gramosLibres` y `otroBultoFormatted` son de antes y solo vienen donde hay arancel por partida: el sitio libre y lo que costaría de
aduana abrir otro paquete.

### 5.6 Panel de administración: el canal de cada pedido

Contrato de `GET /api/admin/orders` y `GET /api/admin/orders/{id}` (rol admin). Un pedido no emite su guía si su
canal no admite su mercancía: al emitir se revalida el pedido y **cada bulto** con la misma función que cotiza, y
si no pasa se anota un fallo **permanente** en `fulfillmentError` que empieza por `CANAL_NO_ADMISIBLE:`. Tampoco
se emite un pedido sin transportista o sin canal anotados: ya no cae en el transportista por defecto con el canal
de configuración.

Listado (`GET /api/admin/orders`):

| Parámetro / campo | Qué es |
|---|---|
| `canalProblema` (parámetro, opcional) | `true` = solo pedidos vivos y sin guía cuyo canal falta o no admitiría su mercancía; `false` = solo los que lo tienen en regla; ausente = sin filtrar. Se filtra y pagina en el servidor (no usa el índice de búsqueda) |
| `shippingCarrier`, `shippingChannelCode` | Transportista y canal por los que se cobró el envío; vacíos en un pedido sin canal |
| `canalAdmisible`, `canalMotivo` | Si el pedido saldría hoy por su canal, y por qué no (`SIN_TRANSPORTISTA`, `SIN_CANAL`, `TRANSPORTISTA_DISTINTO`, `PRODUCTO_NO_LOCALIZABLE`, `MERCANCIA_NO_ADMITIDA`, `VALOR_FUERA_DEL_TOPE`) |

Ficha (`GET /api/admin/orders/{id}`), además de lo anterior: `shippingCarrierName` (nombre visible),
`shippingChannelCode` y `shippingChannelName` (código **y** nombre del canal; en un pedido dividido, los del grupo general),
`shippingLineType` (`ROPA`, `GENERAL`, `CON_BATERIA`, `MIXTA`, `DESCONOCIDA`), `canalAdmisible` / `canalMotivo` / `canalDetalle` y `shipments[]`: una
entrada por envío con `sequenceNo`, `carrier`, **`productCode`** (el canal con el que realmente se emitió),
`trackingNumber`, `waybillNumber`, `status`, `weightGrams`, `declaredValueCents` y `coincideConElCanal` (falso =
el bulto salió por un canal distinto del cobrado). También lleva **`invoiceAvailable`** (ver 5.8).

Desde `0.1.0-alpha.37`, cada envío lleva además `planned` (cierto = previsto, aún sin guía; solo en pedidos cobrados) e `items[]`
(`title`, `variantName`, `imageUrl`, `quantity`), y la ficha, `splitReason` (`BATTERY`, `WEIGHT`, `VALUE`, `UNITS`; nulo con un solo envío).
El listado trae `shipments[]` solo si hay más de uno; la página se cuenta en pedidos. `q` admite el número con el sufijo del envío
(`NX-…-2`).


### 5.7 Panel de administración: anuncio de productos al bus de catálogo

- `GET /api/admin/catalog/bus/anuncios-fallidos`: añade `estado` a cada fila (`FALLIDO` = este entorno no pudo
  anunciarlo, incluido `error` que empieza por `ADUANA_INCOMPLETA:`; `RECHAZADO_EN_DESTINO` = el destino lo
  rechazó, motivo en `error`). Antes solo salía `FALLIDO`.
- `POST /api/admin/catalog/bus/reanunciar` (nuevo, rol admin). Cuerpo: `{"externalIds": ["…"],
  "cambiadosDesdeElAnuncio": true, "limite": 500}`; máx. 2000 ids y 2000 de límite por llamada. Marca en cola
  los productos **verificados** (el barrido los publica de 50 en 50). Respuesta: `{"marcados": n,
  "noMarcados": ["ids inexistentes o sin verificar"], "quedanMas": bool}`; si `quedanMas`, repetir.
  `cambiadosDesdeElAnuncio` re-anuncia los verificados con `updated_at > bus_anunciado_at`.
- `POST /api/admin/catalog/bus/anuncios-fallidos/reintentar` también reencola los `RECHAZADO_EN_DESTINO`.
- Carga masiva (`/products/bulk`, NDJSON): cada variante admite `active` (opcional; ausente = no se toca).
- **Partida y peso obligatorios** (24-dic-2026) en la carga masiva y en el alta manual. Una fila sin `hsCode` se rechaza,
  salvo que la partida la dé el perfil de su categoría o el producto ya la tuviera; sin peso (`weightGrams` o
  `packageWeightGrams` del producto, o el de TODAS sus variantes) se rechaza siempre. No se escribe nada de esa fila; en el
  lote aparece en `errors` (`Fila 2: … falta partida arancelaria (HSCode), peso unitario (UnitWeight)`) y en el alta manual
  responde el error `INCOMPLETE_CUSTOMS_DATA`. `countryOfOrigin` ausente es `CN`.

---

### 5.7 bis Panel de administración: servicios de almacén (etiquetado y reempaquetado, 27-nov-2026)

Contrato completo: `docs/precio/CONTRATO-SERVICIOS-DE-ALMACEN-2026-11-27.md`. Importes en **CNY por unidad vendida**.

- `GET /api/admin/pricing/warehouse-services` y `PUT` (rol admin). Cuerpo del PUT
  `{"etiquetadoCny": 0.5, "reempaquetadoCny": 2}`; los dos obligatorios, `>= 0` y con hasta 4 decimales, si no
  `400`. Responde los dos importes. Es el valor **global**; nace a 0 y no viaja por el bus.
- `GET /api/admin/catalog/products/{id}`: `ProductDetailView` y cada `variants[].desglose` añaden
  `etiquetadoCny` / `reempaquetadoCny` (valor PROPIO del producto; **`null` = hereda el global**) y
  `etiquetadoFormatted` / `reempaquetadoFormatted` (importe aplicado en la moneda de la petición). En el
  escaparate van a `null`.
- `PUT /api/admin/catalog/products/{id}` (edición rápida): `etiquetadoCny` / `reempaquetadoCny` fijan el valor
  propio (`>= 0`); `heredaEtiquetado: true` / `heredaReempaquetado: true` lo borran (vuelve al global). Campo
  ausente = no cambia.
- Carga masiva y bus: `BulkProductDtoIn.etiquetadoCny` / `reempaquetadoCny`, opcionales. Por el bus (v4) el
  mensaje manda y nulo viaja como nulo; en una carga manual, ausente conserva el valor que había.

### 5.7 bis.0 Panel de administración: peso, medidas y pedido mínimo (24-dic-2026, alpha.21)

- `GET /api/admin/catalog/products/{id}/medidas` (rol admin): `{lengthMm, widthMm, heightMm}` del **paquete** del producto, que son
  las que cotizan el envío. Van aparte para no sacarlas en la ficha pública.
- `PUT /api/admin/catalog/products/{id}/medidas?lang=` (rol admin). Devuelve la ficha entera, como la edición rápida.

```json
{ "paquete": { "lengthMm": 320, "widthMm": 240, "heightMm": 50 },
  "variantes": [ { "id": "…", "weightGrams": 395, "lengthMm": null, "widthMm": null, "heightMm": null } ] }
```

  `paquete` es opcional (ausente = no cambia). Solo se tocan las variantes enviadas (hasta 2000), con sus valores **finales**: una
  medida a `null` se borra; el peso es obligatorio, de 1 a 100.000 g, y las medidas, de 1 a 10.000 mm. Fuera de límites da
  `MEASURES_OUT_OF_RANGE` y una variante ajena o repetida `VARIANT_NOT_OF_PRODUCT`; en ambos casos no se guarda nada.
- `PUT /api/admin/catalog/products/{id}` (edición rápida): `moq` admite de 1 a 10.000; fuera de ahí, `400`. Un mínimo mayor que 1
  activa la regla «Ajuste por pedido mínimo» y puede bajar el precio.

### 5.7 bis.1 Panel de administración: el subsidio de arancel, en euros fijos (v198, 13-dic-2026)

El campo **`dutyUserCny` pasa a llamarse `dutyUserEur`** y su importe es en **EUROS**, no en la moneda del
producto: cubre el cargo de 5 EUR por partida de la UE, que es fijo y en euros. `shippingUserCny` no cambia.

- `GET /api/admin/catalog/products/{id}` y cada `variants[].desglose`: `dutyUserEur` (valor tecleado, en EUR)
  y `dutyUserFormatted` (el mismo importe en la moneda de la petición). En el escaparate van a `null`.
- `PUT /api/admin/catalog/products/{id}` (edición rápida) y `PUT /api/admin/catalog/products/subsidy` (en lote):
  `dutyUserEur`. Ausente = no cambia.
- Carga masiva y bus: `BulkProductDtoIn.dutyUserEur`. **Ausente conserva el valor que había**; el viejo
  `dutyUserCny` se ignora, así que un JSON anterior no borra el subsidio.

### 5.7 bis A Panel de administración: compras por comprador (22-dic-2026, alpha.17)

- `GET /api/admin/purchases?status&search&page&size` (rol admin) va **ordenada por comprador**: primero quien tenga la compra
  más antigua y, dentro, por fecha. Antes era solo por fecha.
- `search` (opcional) casa sin distinguir mayúsculas con el nombre, el correo o el número de pedido. Se combina con `status`.
- Cada compra trae `buyerId`, `buyerName` y `buyerEmail`: la persona que hizo el pedido o, si entró por la API de socios, el
  socio y el correo de su titular. Van a `null` si el pedido no tiene dueño. También en `/order/{orderId}` y `/at-risk`.
- `buyerPurchases`: cuántas compras tiene ese comprador en **toda** la cola con el filtro actual. Si es mayor que las que se
  ven, el resto está en otra página. Solo en la cola paginada; en las demás respuestas, `null`.
- Agrupar es solo de la vista: cada pedido conserva su guía, su dirección y su declaración.

### 5.7 ter Panel de administración: compras canceladas y cómo reabrirlas (4-dic-2026)

- `GET /api/admin/purchases?status=CANCELLED` lista las compras canceladas. **Sin `status`, no salen**: el
  tablero por defecto enseña `PENDING`, `PURCHASED`, `IN_TRANSIT`, `AT_WAREHOUSE` y `PACKED`. El motivo va
  en `notes`.
- `POST /api/admin/purchases/{id}/reopen` (rol admin, sin cuerpo) → `AdminSupplierPurchaseDtoOut`. Devuelve
  la compra a `PENDING` y borra `notes` y la marca de exportación, así que vuelve al siguiente .xls y a la
  detección del almacén. Va a `PENDING` y no al estado previo, que no se guarda.
- Errores 422: `PURCHASE_NOT_CANCELLED` si la compra no está cancelada, y `PURCHASE_ORDER_CLOSED` si el
  pedido está `CANCELLED` o `REFUNDED`, porque reabrir haría comprar algo que nadie ha pagado.
- Para qué sirve hoy: solo para compras canceladas ANTES del 5-dic-2026 cuyo pedido siga cobrado. Desde
  entonces cancelar una compra cancela el pedido (punto siguiente), y reabrir la de un pedido cancelado se
  niega con `PURCHASE_ORDER_CLOSED`.
- **Cancelar una compra CANCELA EL PEDIDO y lo reembolsa** (`POST /api/admin/purchases/{id}/cancel`, regla
  del titular del 5-dic-2026: la compra es la de todo lo que el cliente pidió). Hace lo mismo que
  `POST /api/admin/orders/{id}/cancel` —reembolso al método original, correo con la factura cancelada,
  stock y el resto de compras sin comprar— y deja ESA compra en `CANCELLED` con el motivo del admin. Un
  pedido ya `CANCELLED` o `REFUNDED` no se reembolsa otra vez; por eso se puede llamar también sobre una
  compra ya cancelada cuyo pedido siga cobrado (las anteriores a la regla). Si el reembolso falla, la
  compra no se cancela. `AdminSupplierPurchaseDtoOut` lleva **`orderStatus`** (4-dic-2026): el estado del
  pedido del cliente (`PAID`, `CANCELLED`, `REFUNDED`…), distinto de `status`, que es el de la compra.
  Nulo si el pedido no se encuentra.
- Cada línea (`items[]`) lleva, además de `variantName` (traducida al idioma de la petición),
  **`variantNameZh`** y **`supplierSkuId`** (5-dic-2026). `variantNameZh` es la variante con el texto del
  proveedor tal cual —los valores de `options_json` unidos con « / », sin escapado HTML—, que es como aparece la
  fila en la ficha de 1688; `supplierSkuId` es el identificador de la variante en 1688. Los dos son nulos si la
  línea no tiene variante.
- **Las cuentas de la compra** (6-dic-2026), todas formateadas por el backend en CNY:
  `expectedCostCnyFormatted` (mercancía según el catálogo), **`costCnyFormatted`** (mercancía pagada) y
  **`shippingCnyFormatted`** (envío nacional pagado), que son nuevos; `realCostCnyFormatted` (total pagado =
  mercancía + envío); y `costVarianceCnyFormatted` con `overBudget`. La diferencia compara **mercancía con
  mercancía**: el catálogo no incluye el envío nacional, y restarlo del total pintaba como sobrecoste un envío
  que nadie había previsto. El margen real (`realMarginFormatted`) sigue usando el total pagado.


### 5.7 quater Panel de administración: registro en el almacén y su estado automático (9-dic-2026)

`PackOrderRegistrationDtoOut` (la orden de consolidación del pedido en Yunfulfillment; sale en
`GET /api/admin/purchases/pack-orders`, `GET /order/{orderId}/pack-order`, en los `POST .../send` y
`.../cancel` y como `yunfulfillment` dentro de cada compra). Detalle completo del flujo en
`backend/docs/yunfulfillment-registro-automatico.md`.

**Un pedido puede tener varios registros (v200, 13-dic-2026).** Cada pedido se reparte en bultos de 2 kg y
cada bulto lleva su guía; el almacén solo admite un servicio por orden, así que el pedido se parte en grupos
de salida y cada grupo es un registro. Cambios de contrato: el DTO trae `grupo` (int, 1 en adelante);
`serviceType` puede ser también `SPLIT` (un paquete → varias YT); `ytNumber` lleva **todas** las guías del
grupo separadas por comas. `GET /pack-orders` devuelve una fila por grupo; los endpoints por pedido
(`GET /order/{id}/pack-order`, `send`, `cancel`, `DELETE`) actúan sobre todos sus grupos y devuelven el
registro que más atención pide. `GET /pack-sheet/preview` y el .xls traen una fila por grupo, y `rows` ya no es
una por pedido.

Desde la v195 un cron (cada 20 min, `nexadrop.yunfulfillment.track-cron`) consulta al almacén por las
órdenes `REGISTERED` que aún no han salido; Yunfulfillment no tiene webhook. Campos nuevos, todos anulables
(`null` = aún no consultado o aún no ha ocurrido):

| Campo | Tipo | Significado |
|---|---|---|
| `warehouseStatus` | string | `EN_REVISION`, `PENDIENTE_DE_ENVIO`, `ENVIO_PARCIAL`, `ENVIADA`, `INCIDENCIA` o `ANULADA`; `null` si no se consultó o el código es desconocido |
| `arrivedCount` / `expectedCount` | int | bultos (seguimientos nacionales) que el almacén ya recibió / que espera |
| `packedAt` | instant | cuándo reempaquetó el almacén |
| `outboundAt` | instant | cuándo salió del almacén; con él la orden deja de consultarse |
| `exceptionInfo` | string | incidencia vigente que da el almacén |
| `warehouseFeeCnyCents` | long | lo que cobra el almacén, en céntimos de yuan (solo tarifas en CNY/RMB) |
| `checkedAt` | instant | última consulta que obtuvo respuesta |
| `checkFailingSince` | instant | desde cuándo el almacén no responde; `null` si la última consulta fue bien |
| `checkError` | string | último motivo del fallo de consulta (p. ej. el SOAP Fault del almacén) |

El seguimiento solo avanza: marca `AT_WAREHOUSE` las compras cuyo seguimiento nacional llegó, `PACKED` al
reempaquetar y, al salir, fuerza la lectura de la guía YT de ese pedido. Una incidencia o una anulación
avisan al personal una vez; **no se cancela nada** por una anulación del almacén. El aviso diario por correo
incluye las incidencias y las órdenes con más de 6 h sin respuesta (`checkFailingSince`).

### 5.7 quater «Mis pedidos» paginado y filtrado en el servidor (5-dic-2026)

- `GET /api/me/orders` **sin `page`** no cambia: devuelve el array completo de `MeOrderRowDtoOut` (lo usa la
  app móvil).
- `GET /api/me/orders?page=N` devuelve una página: `{items, page, size, totalElements, totalPages, years}`.
  - `size`: por defecto 50, tope 100 (un valor mayor se recorta; `page` negativo cuenta como 0).
  - Filtros opcionales, combinables: `status` (estado exacto del pedido, sin distinguir mayúsculas), `q`
    (texto en el número de pedido, la referencia externa o el destinatario), `from`/`to` (`yyyy-MM-dd`,
    ambos días incluidos), `year`, `month`, `day` (cada componente por separado: `day=3` = los días 3 de
    cualquier mes).
  - `tz`: zona IANA de quien mira (p. ej. `America/Bogota`). Las fechas se leen en ella: un pedido de las
    23:30 del 3 en Bogotá es «del día 3». Ausente o inválida = UTC, como el panel.
  - Una fecha mal escrita no da 400: no acota.
  - `years`: años con pedidos del usuario (de todos, no de la página), de más reciente a más antiguo.
  - Orden: del más reciente al más antiguo. `paymentMethod` y `cancellable` se calculan solo para la página.
- Los pedidos del usuario se leen por el índice de `user_id` (antes, `findAll()` de la tienda entera).

### 5.8 Factura del pedido: cancelación, estados y verificación pública

**La factura no es una tabla**: se pinta desde el pedido, y un pedido cancelado o reembolsado **conserva su
factura** (mismo número) pero **anulada**.

- **`invoiceAvailable`** (booleano) en `GET /api/me/orders/{id}` (y en `POST /api/me/orders/{id}/cancel`, que
  devuelve el mismo detalle) y en `GET /api/admin/orders/{id}`. Cierto si el pedido está cobrado (`PAID`,
  `FORWARDED`, `SHIPPED`, `DELIVERED`) o si está `CANCELLED`/`REFUNDED` **y se llegó a cobrar**. Un pedido
  cancelado sin cobro no tiene factura. El front **no debe deducirlo del estado**. «Se cobró» = existe un pago del
  pedido en `SUCCEEDED`/`REFUNDED` **o** el cargo de la billetera con clave `order-charge-{orderId}` (el checkout
  con billetera cobra en el acto sin crear fila en `payment`). No está en el listado ni en las filas de admin.
- `GET /api/me/orders/{id}/invoice.pdf` y `GET /api/admin/orders/{id}/invoice.pdf` no cambian de comportamiento:
  generan el PDF de cualquier pedido propio (admin: cualquiera), también sin cobrar (sale «Pendiente» o
  «Cancelada»). La pantalla decide si ofrecer el enlace con `invoiceAvailable`.
- **Insignia del documento**: `Pagada` (PAID/FORWARDED/SHIPPED/DELIVERED), `Pendiente`, `Cancelada` (CANCELLED) o
  `Reembolsada` (REFUNDED), en los 8 idiomas. Si el pedido se cobró lleva la línea «Reembolsado el {fecha} ·
  {importe en la divisa cobrada} · {tarjeta | PayPal | billetera}» (fecha = `cancelledAt`, o la del pago reembolsado).
- **Verificación pública** `GET /api/v1/invoices/{orderNumber}/verify` (destino del QR): además de `valid`,
  `orderNumber`, `status` (estado del pedido), `issuedAt` e `issuer`, devuelve **`invoiceStatus`** (`PAID`,
  `PENDING`, `CANCELLED` o `REFUNDED`) y **`voidedAt`** (fecha de cancelación; nulo si no está anulada o no consta).
  Un pedido cancelado sigue siendo `valid: true` con `invoiceStatus: CANCELLED`.
- **Correos**: el de pago confirmado adjunta `factura-{orderNumber}.pdf` (Pagada) y el de reembolso/cancelación
  adjunta el mismo PDF ya anulado. Si el PDF falla, el correo sale igual sin adjunto y el error queda en el log.
- **`POST /api/me/orders/{id}/cancel` ya no acepta `refundToWallet`**: el reembolso va SIEMPRE al método original
  (tarjeta/PayPal por el proveedor; billetera si se pagó con ella). Era un parámetro de consulta: si llega, se ignora.
- **Un pago reembolsado no vuelve a «cobrado»** (4-dic-2026): si la pasarela confirma —o reenvía la
  confirmación de— un pago que ya está `REFUNDED`, se ignora con un aviso en el log. Antes un webhook de Stripe
  reenviado tras el reembolso lo devolvía a `SUCCEEDED`, volvía a abonar una recarga y mandaba otra vez el correo
  «pago confirmado».
- **Confirmar un pago es idempotente también en concurrencia** (18-dic-2026): `POST .../payments/{id}/confirm`
  (y la confirmación de recarga, PayPal y tarjeta guardada) y los webhooks de Stripe/PayPal/Coinbase bloquean la
  fila del pago (`SELECT ... FOR UPDATE`) antes de decidir. Si webhook y vuelta del comprador llegan a la vez, la
  segunda espera a la primera y devuelve el pago ya `SUCCEEDED` (`200`, mismo cuerpo) sin repetir stock, compra
  al proveedor, abono ni correo. Un evento de fallo tardío no pasa a `FAILED` un pago `SUCCEEDED`/`REFUNDED`.
  El correo con la factura y el aviso del buzón salen DESPUÉS del commit y su fallo no afecta a la respuesta.
  Sin cambio de forma en la API: antes, ese cruce devolvía `500` con el dinero ya cobrado.

- **`sourcingStage`** (cadena o `null`) en `GET /api/me/orders/{id}` (y en `POST /api/me/orders/{id}/cancel`):
  etapa del tramo **proveedor -> almacén**, anterior a las fases del envío de 5.9. Valores: `PENDING` (falta
  comprar), `PURCHASED` (comprado, sin despachar), `TO_WAREHOUSE` («Camino del almacén»: el proveedor ya lo
  envió), `AT_WAREHOUSE` («En el almacén»: recibido; también cuenta el reempaquetado). Es la de la compra **más
  atrasada** del pedido, ignorando las canceladas; `null` si el pedido no tiene compras o todas están canceladas
  (pedidos anteriores al tablero de compras). No está en el listado. Los textos de pantalla los pone el front en
  los 8 idiomas; el valor es el contrato.
- **El tramo proveedor -> almacén ya no genera avisos** (22-dic-2026): `ORDER_TO_WAREHOUSE` y `ORDER_AT_WAREHOUSE`
  se retiraron. La etapa se sigue leyendo en `sourcingStage`.

### 5.9 Seguimiento del envío por fases, avisos e incidencias (24-nov-2026)

Contrato único con la web y la app: `docs/cainiao/CONTRATO-SEGUIMIENTO-2026-11-24.md`. Todo campo nuevo es
**opcional** para el cliente.

**Fase del envío (`ShipmentPhase`)**, por nombre: `EN_ALMACEN`, `EN_TRANSITO`, `EN_ADUANA`, `EN_DESTINO`,
`EN_REPARTO`, `ENTREGADO`, `INCIDENCIA`, `DEVUELTO`; puede venir `null` (pedido anterior a
las fases o hito sin clasificar). **`LISTO_PARA_RECOGER` se retiró el 14-dic-2026** (v201): entregamos siempre a
domicilio y solo la producían dos nodos de la terminal de carga aérea de YunExpress (`PICKUP_CARGO_TERMINAL`,
`READY_FOR_PICKUP`), que ahora son `EN_DESTINO`; las filas guardadas pasaron a `EN_DESTINO`.
`OrderStatus` no cambia. La fase **solo avanza** (salvo `INCIDENCIA`, que se cierra
al seguir el viaje, y `DEVUELTO`, que cierra el viaje). Con 4PX el tramo `D` (135 códigos) cuenta entero como
`EN_REPARTO` y no hay `EN_DESTINO`: sin respuestas reales no se distingue por código.

`GET /api/me/orders/{id}/tracking` y `GET /api/admin/orders/{id}/tracking`, campos nuevos:

| Dónde | Campo | Qué es |
|---|---|---|
| raíz | `phase` | la del bulto **menos avanzado** (si hay uno devuelto, `DEVUELTO`; si hay una incidencia, `INCIDENCIA`) |
| raíz | `trackingUrl` | enlace público de seguimiento del transportista del pedido (`null` si no hay) |
| raíz | `taxesOnDelivery` | `true` si el envío va DDU y el impuesto se paga al recibir (`taxModeFor` del transportista) |
| `shipments[]` | `phase`, `trackingUrl` | por bulto. **Al comprador `shipments[]` le llega siempre vacío** (`0.1.0-alpha.37`); al admin, siempre completo |
| `shipments[]` (solo admin) | `lastTrackedAt`, `labelUrl`, `openIncidents` | última consulta, etiqueta guardada y nº de incidencias abiertas del bulto; `null` para el comprador |
| `events[]` | `phase` | fase que declara el hito |

**Al comprador `events[]` le llega resumido** (22-dic-2026) en la raíz: un paso por fase, con
la fecha en que la alcanzó la última caja, el nombre de la fase en `description` (en el idioma de la petición) y `location` y `source` a
`null`. No incluye `EN_ALMACEN` ni hitos sin fase, y no incluye `ENTREGADO` hasta que ha llegado todo; si
ha llegado una parte, hay un paso sin fase que lo dice. El administrador recibe todos los hitos, como los manda el transportista.

**No se exponen** `proofOfDeliveryUrl` ni `actualFreight` del contrato: `ds.xms.epod.query` y
`ds.xms.order.getFreight` no se han implementado (sin un envío real no se conoce la forma de su respuesta).

**Avisos.** Un aviso por (bulto, fase), nunca por hito, persistido en `shipment_phase_notice` (clave
`(shipment_id, phase)`). Correo (texto propio de la fase en los 8 idiomas, nunca el texto del transportista),
buzón de la app y push con el mismo disparador. **Solo se avisa de lo esencial** (22-dic-2026). `eventType`:
`ORDER_SHIPPED`, `ORDER_OUT_FOR_DELIVERY`, `ORDER_DELIVERED`, `ORDER_PARCEL_DELIVERED`, `ORDER_SHIPMENT_INCIDENT`,
`ORDER_RETURNED`. Se retiraron `ORDER_IN_CUSTOMS`, `ORDER_IN_DESTINATION`, `ORDER_TO_WAREHOUSE` y
`ORDER_AT_WAREHOUSE`, y se borraron del buzón los ya guardados (v219). **`orderId` va en `payload.orderId` del aviso del buzón
(`PlatformNotificationDtoOut.payload`) y en `data.orderId` del push.** `ORDER_SHIPPED` y `ORDER_DELIVERED`
salen una vez por pedido, con su correo de siempre, al cambiar el estado del pedido; el resto, por bulto.
`ORDER_PARCEL_DELIVERED` (14-dic-2026) es el correo y el aviso «Ya ha llegado parte de tu pedido» de un pedido que viaja en
varios bultos, uno por bulto y solo mientras quede alguno en camino (con el último sale `ORDER_DELIVERED`). Si el
pedido aún no ha salido, los avisos de fase del sondeo se mandan DESPUÉS de «va en camino». En DDU los avisos de
enviado y de reparto añaden que el impuesto se paga al recibir. En DDP, el hito «impuestos pendientes»
(`TAXES_PAYABLE`) no se le cuenta al comprador: abre una incidencia de nuestros datos y avisa al equipo. Una incidencia que
solo es de nuestros datos (marca ajena, partida incompleta) **no** se le cuenta al comprador: la ve el equipo. El
push lo reparte el emisor FCM de 5.10 (`nexadrop.push.enabled`, apagado por defecto).

**Admin** (rol ADMIN):

- `GET /api/admin/shipments/incidents?page=&size=&carrier=&status=OPEN|RESOLVED` → `PageResponse`
  (`items`, `page`, `size`, `totalElements`, `totalPages`) de `{id, orderId, orderNumber, shipmentSequenceNo,
  carrier, trackingNumber, code, cause, ourFault, status, openedAt, resolvedAt, resolvedBy, note}`; pagina y filtra
  en servidor, más reciente primero. Una incidencia se abre **una sola vez por (bulto, código)**.
- `POST /api/admin/shipments/incidents/{id}/resolve` `{note}` (cuerpo opcional) → la fila ya cerrada.
- `GET /api/admin/orders/{id}/shipments/{sequenceNo}/label` → `{url}` (guarda `label_url`); 422 si el transportista
  del pedido no ofrece etiqueta por API (hoy solo 4PX).
- `POST /api/admin/orders/{id}/shipments/{sequenceNo}/cancel` → 204; 409 si el transportista no puede anularla
  (4PX solo antes de que salga de su almacén); 422 si no soporta anular.
- `POST /api/admin/orders/{id}/sync-tracking` **salta el freno de 30 minutos** del transportista y completa el
  número de última milla (`estadoDe`) cuando llegó vacío al crear la guía.
- Una **devolución** (`FPX_R`) deja el bulto en `DEVUELTO` y abre una incidencia; **no reembolsa sola**.

### 5.10 Avisos push de la app, preferencias y versión de la app (v208, 17-dic-2026)

**Cómo sale un push.** Todo aviso que entra en el buzón (`NotificationRepository.save`) sale también como push,
**directamente por Firebase Cloud Messaging (HTTP v1)** —ya no hay servicio de Expo de por medio—, en el idioma del
usuario, tras el commit. Solo se filtra el **push**: el aviso del buzón se guarda siempre. Apagado por defecto
(`nexadrop.push.enabled`); sin la credencial de Firebase queda desactivado con un aviso en el registro, sin tumbar
el arranque (ver `DESPLIEGUE.md`).

**El buzón guarda los 300 últimos avisos de cada usuario** (22-dic-2026), contando archivados y papelera: al entrar
uno nuevo se borran los más antiguos. Las `CONTACT_REQUEST` sin resolver ni cuentan ni se borran.

**`title` y `body` salen en el idioma de la petición** (`X-Lang`), no en el que tenía el usuario cuando se mandó, para
`ORDER_*`, `NEW_PRODUCTS` y `VIEWED_PRODUCTS` (estos, también con los títulos y categorías de `payload.groups`). Si al
aviso le falta el dato para redactarlo, y en los mensajes escritos a mano por un administrador, sale el texto guardado.
Los `ORDER_*` llevan `payload.orderNumber`; los de fase, `payload.taxesOnDelivery` y, si solo afectan a una parte del pedido, `payload.partial`. Ninguno lleva el número
de paquetes.

**Correos que ahora también dejan aviso** (`eventType`, categoría de push):

| Correo | `eventType` | Categoría | `data.target` |
|---|---|---|---|
| Productos nuevos | `NEW_PRODUCTS` | MARKETING | `PRODUCT` (+`productSlug`) si el correo lleva un solo producto; si no, `NEW_PRODUCTS` |
| Lo que has estado viendo | `VIEWED_PRODUCTS` | MARKETING | `VIEWED_HISTORY` |
| Rebaja anunciada | `PROMOTION_STARTED` (antes `ADMIN_BROADCAST`) | MARKETING | `INBOX` |
| Envío masivo del panel | `ADMIN_BROADCAST` | MARKETING | `INBOX` |
| Afiliados | `AFFILIATE_*` | MARKETING | `INBOX` |
| Pago confirmado (tarjeta, PayPal, monedero) | `ORDER_PAID` | PEDIDO | `ORDER` |
| Reembolso | `ORDER_REFUNDED` | PEDIDO | `ORDER` |
| Fases del envío (5.9) | `ORDER_*` | PEDIDO | `ORDER` |

La **categoría se deduce del `eventType`** (no hay columna): `ORDER_*` es PEDIDO; `NEW_PRODUCTS`,
`VIEWED_PRODUCTS`, `PROMOTION_STARTED`, `ADMIN_BROADCAST` y `AFFILIATE_*` son MARKETING; lo demás (soporte,
planes, mensaje dirigido a una persona) no tiene categoría y sale siempre. Los correos de seguridad (bienvenida,
acceso, contraseña, baja) **no** dejan aviso. `ORDER_PAID` y `ORDER_REFUNDED` llevan `payload.orderId` y
`payload.orderNumber` (antes el aviso de pago con monedero no llevaba `orderId`).

**Preferencias de push** (`users.push_marketing`, `users.push_orders`, ambas `true` por defecto):

- `GET /api/me/push-preferences` → `{"marketing": true, "orders": true}`.
- `PUT /api/me/push-preferences` con el mismo cuerpo; **los dos campos son obligatorios** (si falta uno, 400).
- El push MARKETING no sale si `users.marketing_opt_out` (baja del correo) **o** `!push_marketing`; el PEDIDO no sale
  si `!push_orders`. Son independientes de la baja del correo: el PUT no la toca.

**Contrato de `data` del push** (CONTRATO FIJO con la app y el panel; todos los valores son cadenas):

| Clave | Cuándo |
|---|---|
| `avisoId`, `eventType` | siempre |
| `target` | siempre: `PRODUCT`, `VIEWED_HISTORY`, `NEW_PRODUCTS`, `ORDER`, `APP_UPDATE` o `INBOX` |
| `productSlug` | solo con `target=PRODUCT` |
| `orderId` | cuando el aviso es de un pedido (`target=ORDER`) |

El destino lo declara quien crea el aviso en `payload.target` / `payload.productSlug` del buzón; sin destino
declarado, un aviso con `payload.orderId` es `ORDER` y el resto `INBOX`. Un destino inválido o incompleto
(`PRODUCT` sin slug, `ORDER` sin pedido, un valor desconocido) cae a `INBOX`.

**Productos dentro del aviso (`payload.groups`, solo `NEW_PRODUCTS` y `VIEWED_PRODUCTS`).** El aviso de la
bandeja lleva los mismos productos que su correo, para que la web y la app los pinten. No viaja en el push.
```json
{ "target": "NEW_PRODUCTS", "groups": [ { "name": "Bolsos", "categoryId": "<uuid>",
    "products": [ { "slug": "...", "title": "...", "image": "https://...", "price": "12,34 €" } ] } ] }
```
- Novedades: un grupo por categoría (`name` y `categoryId` presentes, 3 productos cada uno). Vistos: UN grupo sin
  `name` ni `categoryId`, hasta 9 productos.
- `image` es la URL absoluta de la foto (nunca `cid:`); `price` va ya formateado en la divisa del usuario **del día
  del envío** (la ficha enseña el actual). Sin URLs del escaparate: cada cliente compone `/catalog/{slug}`.
- Tope de 20 grupos; producto sin slug y grupo vacío se omiten; sin productos no hay clave `groups`. Los avisos
  anteriores a este cambio no la llevan.

**Mensaje FCM que se envía** (`POST https://fcm.googleapis.com/v1/projects/nx036-fc8b0/messages:send`, un mensaje por
testigo, `Authorization: Bearer` de la cuenta de servicio con ámbito `firebase.messaging`). Es el formato que
Expo documenta para enviar por FCM sin su servicio, el que `expo-notifications` pinta y entrega con su `data`:

```json
{"message": {
  "token": "<testigo FCM>",
  "data": {
    "title": "Pago confirmado",
    "message": "Hemos recibido el pago de tu pedido NX-1.",
    "body": "{\"avisoId\":\"...\",\"eventType\":\"ORDER_PAID\",\"target\":\"ORDER\",\"orderId\":\"...\"}",
    "channelId": "default"
  },
  "android": {"priority": "HIGH"}
}}
```

Es un mensaje **solo `data`** (sin bloque `notification`): `data.title` es el título, `data.message` el texto,
`data.body` es una **cadena con el JSON** que la app recibe como `notification.request.content.data`, y
`channelId=default` el canal de Android. Un testigo que FCM declara muerto (`UNREGISTERED`, o `INVALID_ARGUMENT` sobre
el propio testigo) se borra de `user_device`; un fallo de envío nunca tumba lo que lo provocó.

**Dispositivos.** `POST /api/me/devices` `{token, platform}` guarda el **testigo de FCM**; uno con formato de Expo
(`ExponentPushToken[...]`, `ExpoPushToken[...]`) se rechaza con 400. La cabecera **`X-App-Version: <versionCode
entero>`** (la manda la app en todas sus peticiones) se guarda en `user_device.app_version_code` y se actualiza si
el dispositivo ya existía; ausente o no numérica se ignora y conserva la anterior. La migración v208 borró los
testigos de Expo guardados (no servían para FCM).

**Versión de la app** (tabla `app_release`, una fila por plataforma; semilla `android`, 8, 0,
`https://play.google.com/store/apps/details?id=com.nx036.app`):

- `GET /api/app/version?platform=android` — **público, sin sesión** → `{"platform":"android","latestVersionCode":8,
  "minVersionCode":0,"storeUrl":"https://..."}`. Plataforma sin fila: 404.
- `PUT /api/admin/app/version` (solo ADMIN) `{platform, latestVersionCode, minVersionCode, storeUrl}` → la versión
  guardada. 400 si `min > latest`, si alguno es negativo o nulo, si la plataforma no es `android`/`ios` o si la URL no
  es https. Guarda `updated_at` y `updated_by` (el email del administrador).
- `POST /api/admin/app/version/announce?platform=android` (solo ADMIN) → `{"notified": N}`. Push «Nueva versión
  disponible» (texto en el idioma de cada usuario, 8 idiomas) con `target=APP_UPDATE` y `eventType=APP_UPDATE`, solo
  a los dispositivos de esa plataforma con `app_version_code < latestVersionCode` **o nulo**. **No escribe en el
  buzón.** `N` es el número de dispositivos que Firebase ha **aceptado** (0 con el push desactivado). 404 si la
  plataforma no tiene versión publicada.

## 6. Pagar el pedido (WALLET / CARD / PAYPAL / USDT)

```http
POST /api/v1/partner/orders/{orderId}/payment-intent
Authorization: Bearer <JWT>
Idempotency-Key: <único>

{ "method": "WALLET" | "CARD" | "PAYPAL" | "USDT" }
```

Respuesta 201 según método:

| Método | Campos relevantes en la respuesta | Order termina en |
|---|---|---|
| `WALLET` | — | **PAID** inmediatamente (débito atómico) |
| `CARD` | **`approveUrl`** (**Stripe Checkout hospedado**, no Elements) | PAID tras webhook de Stripe |
| `PAYPAL` | `approveUrl` (redirige al merchant) | PAID tras `CHECKOUT.ORDER.APPROVED` capture |
| `USDT` | `cryptoAddress`, `cryptoChain`, `qrUrl`, `cryptoExpiresAt` (30 min) | PAID tras confirmación on-chain |

> **CARD** usa **Stripe Checkout hospedado** (redirección), no Stripe Elements: la respuesta trae la URL de
> Checkout a la que rediriges al comprador.
>
> **Ojo con el nombre del campo.** Esa URL llega en **`approveUrl`**, el mismo campo que usa PayPal, aunque
> el DTO lo comente como «PayPal only». No hay ningún campo `redirectUrl`: hasta el 25-sep-2026 este
> documento decía que sí, y quien lo siguiera no encontraba nada. `clientSecret` llega a `null` con
> Checkout hospedado —solo tendría valor con Elements, que no se usa—.
>
> **USDT** funciona hoy en **modo manual**: `initiate` devuelve una dirección **TRC-20 estática** y un QR
> (`api.qrserver.com`); NO crea un charge hospedado de Coinbase Commerce (Coinbase solo está cableado como
> **webhook** entrante para confirmar). El campo `providerName` pasa a `coinbase` si hay API key, pero el
> flujo de creación sigue siendo la dirección manual.

Auxiliares:
- `GET /api/v1/partner/orders/{orderId}/payments` — lista de pagos del pedido
- `GET /api/v1/partner/orders/{orderId}/payments/{paymentId}` — poll de estado

### Metadata enviada a cada proveedor

Cuando varias plataformas comparten la misma cuenta Stripe/PayPal, los pagos llevan tags que te permiten filtrar en el dashboard:

**Stripe** (metadata real que envía el gateway):
```jsonc
{
  "platform":  "nx036-dropshipping",
  "env":       "dev|staging|production",
  "paymentId": "<uuid>",
  "orderId":   "<uuid>",             // solo en pago de pedido
  "purpose":   "WALLET_RECHARGE"     // solo en recarga de wallet; en pago de pedido NO se envía purpose
}
// también: description
```
> Nota: en pago de pedido el gateway envía `orderId` pero **no** `purpose`; `userId` y
> `statement_descriptor_suffix` **no** se incluyen actualmente.

**PayPal** (en `purchase_units[0]`):
```jsonc
{
  "custom_id":  "nx036-dropshipping:order:<uuid>",
  "invoice_id": "<orderId>",
  "description": "nx036-dropshipping · order <uuid>"
}
```

Configurable via env vars, ambas mapeadas en `application.yml`: `STRIPE_PLATFORM_ID`/`STRIPE_PLATFORM_ENV`
para Stripe y `PAYPAL_PLATFORM_ID`/`PAYPAL_PLATFORM_ENV` para PayPal. Si no se definen, el platform id por
defecto es `nx036-dropshipping` y el env `dev`.

### Métodos de pago disponibles: `GET /api/payments/methods`

Público (sin sesión; solo dice sí/no por método). Lo consulta el checkout para ofrecer solo lo que de verdad cobra.

```json
{ "card": true, "paypal": false, "wallet": true }
```

- `card` = Stripe habilitado y con clave. `paypal` = PayPal habilitado y con `client-id` y `client-secret` no vacíos.
  `wallet` es siempre `true`.
- En **pro/pre** un proveedor deshabilitado o sin credenciales es `false`. En **local/des**, donde lo simulado
  está permitido, `card` y `paypal` devuelven `true` aunque estén deshabilitados, para poder probar el flujo simulado.
- Si aun así se crea un pago o recarga con `PAYPAL` en pro/pre con PayPal no disponible (p. ej. la app móvil, que
  todavía lo enseña), falla al instante, antes de crear el pago, con **HTTP 422** y `code` `PAYPAL_NOT_AVAILABLE`
  (en vez de devolver una URL simulada que luego se rechaza). Mensaje en español: «PayPal no está disponible por
  ahora. Paga con tarjeta o con tu saldo.» (traducido a es, en, pt, fr, it, de, nl, zh según el idioma de la petición).
  Aplica a `POST` de recarga de wallet y a los pagos de pedido (`/api/me/orders/{id}/payments`, partner y demás).
  Tarjeta, saldo y USDT no cambian.

### 5.7 quinquies Un solo pedido sin pagar por comprador (18-dic-2026)

Medido en PRO el 18-dic: el mismo comprador intentó pagar la misma cesta cuatro veces y quedaron cuatro
pedidos. Desde ahora:

- **`POST /api/me/orders/checkout` sustituye al pedido sin pagar anterior.** Al crear un pedido NUEVO (no al
  reutilizar el de la misma `Idempotency-Key`), los pedidos del mismo usuario en `PENDING` o `AWAITING_PAYMENT`
  pasan a `CANCELLED` en silencio (sin correo ni aviso), con la nota «Sustituido por NX-…», su cupón se libera y
  sus cobros en curso se anulan (`payment.status = CANCELLED`; la sesión de Stripe se expira o el PaymentIntent se
  cancela; PayPal solo se marca). **Excepción:** un pedido con un pago USDT en curso (`PENDING`, `PROCESSING` o
  `REQUIRES_ACTION`) no se sustituye, y caduca a los 3 días en vez de a las 24 h: el comprador puede estar enviando
  el depósito.
- **Caducidad a las 24 h.** Un cron (cada 15 min) cancela con la nota «Caducado sin pago» los pedidos
  `PENDING`/`AWAITING_PAYMENT` creados hace más de `nexadrop.orders.unpaid-expiry` (`ORDERS_UNPAID_EXPIRY`,
  ISO-8601, `PT24H` por defecto; el cron, `ORDERS_UNPAID_EXPIRY_CRON`).
- **Nunca se cobra un pedido cerrado.** `POST /api/me/orders/{id}/payments/{paymentId}/confirm` con un pedido que ya
  no esté `PENDING`/`AWAITING_PAYMENT` (tarjeta o captura de PayPal) responde **HTTP 409** con `code`
  `ORDER_NOT_PAYABLE` (traducido a los 8 idiomas). Si el pago ya estaba `SUCCEEDED` sigue siendo idempotente.
  El front debe mandar al comprador de vuelta a su carrito. Un cobro que llega tarde (webhook de Stripe sobre una
  sesión que no se pudo expirar) NO reabre el pedido: se reembolsa solo por el mismo método y el pago queda
  `REFUNDED` (auditoría `order_payment.refunded_surplus`).
- **«Mis pedidos» (`GET /api/me/orders`, con y sin `page`) oculta lo que nunca se cobró:** los `PENDING` y los
  `CANCELLED` sin ningún pago `SUCCEEDED`/`REFUNDED` ni movimiento del monedero. Se mantienen los
  `AWAITING_PAYMENT` (USDT esperando el depósito) y los cancelados que sí movieron dinero. `GET /api/me/orders/{id}`
  sigue devolviendo cualquier pedido propio por id (la página de vuelta del pago lo necesita) y el listado de
  administración no cambia. `years` solo cuenta los pedidos visibles.
- **Lo que se comprueba al vender y al devolver (22-dic-2026)**:
  - La `variantId` de una línea tiene que ser de ESE `productId` y estar activa; si no, `CART_ITEM_UNAVAILABLE`.
  - Solo se inicia un cobro de un pedido en `PENDING` o `AWAITING_PAYMENT`; en cualquier otro estado, `409 ORDER_NOT_PAYABLE`.
    Si dos cobros del mismo pedido acaban bien, el segundo se devuelve solo.
  - `POST /api/admin/orders/{id}/forward` de un pedido sin pagar es solo de `ADMIN`; a un operador le da `422 ORDER_NOT_CHARGED`.
  - `POST /api/admin/orders/{id}/refund` de un pedido sin ningún cobro da `422 ORDER_NOT_CHARGED`. Cancelar uno que nunca se
    cobró no abona nada, y cancelar uno ya `REFUNDED` responde 200 sin tocarlo.
  - El cupón se gasta al crear el pedido; si se agota en ese momento, `COUPON_JUST_EXHAUSTED` y no hay pedido.
  - Una captura de PayPal que PayPal retiene (`PENDING`) deja el pago en `PROCESSING`; se abona al llegar su webhook.
  - **PayPal**: `POST /api/webhooks/paypal` verifica cada evento con PayPal y necesita `PAYPAL_WEBHOOK_ID` (sustituye a
    `PAYPAL_WEBHOOK_SECRET`). Sin él, los eventos se rechazan.
  - **Webhook de tienda** (5.3): el mismo aviso repetido devuelve el pedido ya creado. Lo identifica `Idempotency-Key`,
    después `externalOrderId`/`id` y, a falta de ambos, el contenido del cuerpo.

---

## 6 bis. Reseñas de producto (escaparate, con fotos)

Contrato que consume el escaparate web. Las reseñas de **comprador** (`source = CUSTOMER`) las escribe cualquier
usuario con sesión; las `SUPPLIER` son las importadas del catálogo del proveedor y no llevan fotos.

### Leer

`GET /api/catalog/products/{productId}/reviews?page=0&size=10&minRating=4` (público; solo reseñas aprobadas,
más nuevas primero). Cada elemento de `items` trae, además de los campos de siempre, **`images`**:

```json
"images": [
  { "id": "7b1f…", "url": "https://img.nx036.com/media/ab/ab12….webp", "width": 1200, "height": 1600 }
]
```

Lista ordenada por `position` (el orden en que el comprador las subió), **solo las no ocultas** por moderación,
y `[]` si no hay. Campo aditivo: los clientes que no lo conocen siguen funcionando. Las URLs son absolutas y
las fotos siempre WebP con el lado mayor de 1600 px como máximo.

### Publicar

`POST /api/catalog/products/{productId}/reviews` (Bearer obligatorio; sin él, `401`). Responde `201` con el
mismo `ReviewItemDtoOut` del `GET` (con `images`). Acepta dos formatos:

1. **`application/json`**, exactamente como siempre: `{ "rating": 5, "title": "…", "body": "…", "language": "es" }`.
   Sin fotos.
2. **`multipart/form-data`** con dos partes:
   - `review`: el mismo JSON de arriba, con `Content-Type: application/json` en la propia parte.
   - `images`: parte **repetida**, de 0 a 4 ficheros (`jpg`, `png`, `webp` o `gif`; **5 MB como máximo cada uno**,
     10 MB la petición entera).

```bash
curl -X POST "$API/api/catalog/products/$PID/reviews" -H "Authorization: Bearer $TOKEN" \
  -F 'review={"rating":5,"title":"Genial","body":"Muy bien","language":"es"};type=application/json' \
  -F 'images=@foto1.jpg' -F 'images=@foto2.png'
```

**Atómico:** si una foto se rechaza no se crea la reseña ni se guarda ninguna foto. El tipo se decide por los
*magic bytes*, nunca por el nombre ni por el `Content-Type`. Las fotos **siempre se recodifican a WebP**, y eso
elimina los metadatos EXIF (las coordenadas GPS del móvil); la orientación EXIF se aplica antes, de modo que la
foto no sale tumbada. Se rechaza lo que supere 26 megapíxeles; con el servidor ocupado decodificando otras fotos puede responder `503`. El nombre del autor y el país los pone el
servidor desde el perfil, no el cuerpo.

**Una reseña por usuario y producto:** si el usuario ya tiene una reseña de comprador de ese producto
(aprobada u oculta), `409 REVIEW_ALREADY_EXISTS`.

### Errores

Cuerpo uniforme `{ "code", "message", "details", "timestamp" }`; `message` va en el idioma de la petición
(`X-Lang` o `Accept-Language`, 8 idiomas). El `code` es estable: se programa contra él, no contra el texto.

**Todo código que se lanza está catalogado en `ErrorCode` con sus 8 traducciones** (lo vigila
`ErrorCodeCatalogGuardTest`). Los textos pueden llevar datos (`{0}`, `{1}`…: código postal, límite de aduana,
cantidad máxima, nombre del producto) que la excepción aporta con `withParams(...)`. Desde el 18-dic-2026 se
catalogan, entre otros, `CAPTCHA_FAILED`, `CONTACT_INVALID`, `INVALID_QUANTITY`, `PRODUCT_UNAVAILABLE`,
`UNSERVICEABLE_POSTAL_CODE`, `CUSTOMS_THRESHOLD_EXCEEDED`, `INCOMPLETE_CUSTOMS_DATA`, `INVALID_POSTAL_CODE` (y
`INVALID_POSTAL_CODE_NO_EXAMPLE` cuando el país no tiene ejemplo), `EU_COUNTRY_LOCKED` y los de afiliados y métodos
de pago guardados. Un código nuevo sin catalogar rompe la prueba.

| HTTP | `code` | Cuándo |
|---|---|---|
| 422 | `REVIEW_TOO_MANY_IMAGES` | Más de 4 ficheros en `images` |
| 422 | `REVIEW_IMAGE_INVALID` | No es jpg/png/webp/gif por magic bytes, está corrupta, tiene más de 40 MP o no se pudo recodificar |
| 413 | `REVIEW_IMAGE_TOO_LARGE` | Un fichero pasa de 5 MB, o la petición de 10 MB |
| 503 | `REVIEW_IMAGES_UNAVAILABLE` | El almacén de imágenes no está listo. No se crea ninguna fila; reintentar o publicar sin fotos |
| 409 | `REVIEW_ALREADY_EXISTS` | El usuario ya reseñó este producto |
| 429 | `REVIEW_RATE_LIMITED` | Se superó el límite de publicación (abajo); lleva `Retry-After` en segundos |
| 400 | `VE001` / `VE007` | Cuerpo `review` inválido / multipart mal formado o sin la parte `review` |

Los rechazos por número, tamaño y tipo se hacen **antes de decodificar nada y sin subir nada** al almacén.

### Límite de tasa de la publicación

Solo para el `POST` (leer reseñas sigue en el cupo general del escaparate). Se aplica en un **interceptor de Spring
MVC** (`ReviewRateLimitInterceptor`), no en el filtro de límites: corre cuando el despachador ya resolvió la ruta
(también con segmentos percent-encoded, p. ej. `/%72eviews`) y la seguridad ya verificó la identidad, y **antes de
leer las fotos, medirlas, recodificarlas o subirlas**. El usuario es el sujeto del JWT *verificado* (un token
falsificado recibe 401 y no gasta el cupo de nadie) y la IP sale del mismo resolvedor que el resto de límites
(`CF-Connecting-IP` / proxy de confianza). Los contadores son distribuidos (Redis en PRO), no por réplica. Se
comprueban los tres cubos y solo si los tres admiten se consume en los tres: una petición rechazada no gasta los demás.

Además hay un **freno previo y barato en el filtro** de límites (`review.ip.pre`, solo por IP, 30 POST por hora), porque el
interceptor corre cuando Spring ya leyó el multipart (hasta 10 MB). Compara la ruta decodificada y normalizada
(`/%72eviews`, `//`, `;x`, `/./` y barra final cuentan igual; una ruta indecodificable recibe `400` antes) y responde el mismo
429 `REVIEW_RATE_LIMITED` con `Retry-After`. Es deliberadamente más holgado que las reglas del interceptor, que
son las que mandan.

| Política (`X-RateLimit-Policy`) | Clave | Cupo |
|---|---|---|
| `review.ip.pre` | IP del cliente (en el **filtro**, antes del cuerpo) | 30 POST por hora |
| `review.user.hour` | usuario (sujeto del JWT) | 3 por hora |
| `review.user.day` | usuario | 10 por día |
| `review.ip` | IP del cliente | 10 por hora |

Al superarlo: `429` con `Retry-After: <segundos>` y
`{"code":"REVIEW_RATE_LIMITED","message":"…","details":[],"timestamp":"…","policy":"review.user.hour","retryAfterSeconds":1234}`.

### Moderación (solo rol `ADMIN`)

| Método y ruta | Cuerpo | Respuesta |
|---|---|---|
| `PATCH /api/admin/catalog/reviews/{reviewId}` | `{ "approved": true \| false }` | `200` con el `ReviewItemDtoOut`. Recalcula `reviewCount` y `rating` del producto contando **solo las aprobadas** |
| `DELETE /api/admin/catalog/reviews/{reviewId}/images/{imageId}` | — | `204`. Marca la foto `hidden = true`: la fila queda y **el objeto NO se borra del almacén** (lo nombra el hash del contenido y puede compartirlo otra fila) |

Sin sesión `401`; con sesión no ADMIN `403`; reseña o foto inexistente `404`. La bandeja de **denuncias** (más abajo)
es la vía para encontrar qué reseñas hay que moderar; una reseña ocultada solo se puede volver a aprobar
conociendo su id.

### Denunciar una reseña (v202, 14-dic-2026)

Contenido generado por usuarios: Google Play exige poder denunciarlo. La reseña que se denuncia es **la misma `id`
que entrega la lectura pública** (`ReviewItemDtoOut.id`): `product_review` tiene una fila POR IDIOMA y cada una es
una reseña distinta.

`POST /api/catalog/reviews/{id}/report` — **Bearer obligatorio** (sin él `401`).

```json
{ "reason": "OFFENSIVE", "comment": "Insulta a otros compradores" }
```

| Campo | Tipo | Notas |
|---|---|---|
| `reason` | enum, obligatorio | `SPAM`, `OFFENSIVE`, `NOT_RELATED`, `PERSONAL_DATA` u `OTHER` (se guarda por NOMBRE) |
| `comment` | texto, opcional | máximo **500** caracteres; más es `400` |

- `204 No Content` al denunciar **y también al repetir**: un usuario solo puede denunciar una reseña una vez
  (`UNIQUE (review_id, user_id)`); la repetición no duplica ni cambia el motivo ni vuelve a avisar al equipo.
- `404` si la reseña no existe **o está oculta** (no se confirma que existió). `400` si `reason` no es del enum.
- Límite de ritmo, `429` con `Retry-After` y `code: REVIEW_REPORT_RATE_LIMITED`:

| Política (`policy`) | Clave | Tope |
|---|---|---|
| `report.user.hour` | usuario (sujeto del JWT) | 10 por hora |
| `report.user.day` | usuario | 30 por día |
| `report.ip` | IP del cliente | 30 por hora |

Al abrirse la **primera** denuncia de una reseña se avisa al equipo por correo (`OpsAlertService`, asunto
«Moderación: reseña denunciada»); un fallo del correo no tumba la petición.

### Bandeja de denuncias (solo rol `ADMIN`)

| Método y ruta | Cuerpo | Respuesta |
|---|---|---|
| `GET /api/admin/reviews/reports?status=OPEN&page=0&size=25` | — | `200` `PageResponse<ReportView>` paginada **en servidor** (`items`, `page`, `size`, `totalElements`, `totalPages`; `size` máx. 200). `status`: `OPEN` (por defecto), `DISMISSED` o `ACTIONED`; otro valor `400`. Más recientes primero |
| `POST /api/admin/reviews/reports/{id}/resolve` | `{ "action": "HIDE_REVIEW" \| "DISMISS", "note": "…"? }` (`note` máx. 500) | `200` con el `ReportView` ya resuelto; denuncia inexistente `404`; resolver una ya cerrada no cambia nada |

`ReportView`: `id`, `reviewId`, `productId`, `productSlug`, `productTitle` (español, si no el título de origen),
`reviewTitle`, `reviewBody`, `reviewLanguage`, `authorName`, `reviewHidden` (la reseña ya no está aprobada),
`reason`, `comment`, `status`, `reportCount` (denuncias de ESA reseña, de cualquier estado), `createdAt`,
`resolvedAt`, `resolvedBy`, `note`.

- `HIDE_REVIEW` oculta la reseña con la moderación de siempre (`approved = false`; recalcula `reviewCount` y `rating`
  del producto) y marca `ACTIONED` **todas** las denuncias abiertas de esa reseña.
- `DISMISS` marca `DISMISSED` solo esa denuncia y deja la reseña visible.

Las fotos de comprador **no viajan por el bus de catálogo** ni por el export masivo: cada entorno tiene su
almacén. Recibir un producto por el bus no borra las reseñas de comprador ni sus fotos.

---

## 6 bis bis. Países donde está físicamente cada producto (20-dic-2026, 0.1.0-alpha.10)

El país sirve **solo para mostrar y filtrar**. Envío, aduana y precio no cambian: todo sigue saliendo desde China.
Sin filtro el listado devuelve los mismos productos de siempre.

- **Salida.** `ProductSummaryView` (listado público, `/categories/{id}/products`, listado de admin) y
  `ProductDetailView` (ficha pública y de admin) llevan `stockCountries: string[]`: códigos ISO-3166 alfa-2 en
  mayúsculas, ordenados y **nunca null** (lista vacía si el producto no declara país). Es público: sobrevive a
  `sinDatosInternos()`.
- **Filtro.** `GET /api/catalog/products?stockCountry=ES`: un solo país, sin distinguir mayúsculas; omitido no
  filtra. Funciona solo y combinado con `q` (camino OpenSearch, `searchStorefrontByIds`), precio, certificación
  y promoción (camino `barre`). Un código desconocido no da error: no casa con nada (lista vacía).
  `GET /api/admin/catalog/products?stockCountry=ES` filtra el listado del panel igual.
- **Desplegable.** `GET /api/catalog/stock-countries` (público, igual seguridad que `/api/catalog/products`) →
  `[{"code":"CN","count":120},{"code":"ES","count":12}]`, por `count` desc y luego `code`. Cuenta solo productos
  ACTIVE con imagen espejada y respeta las categorías ocultas en la app (cabecera `X-Client: mobile`). Caché de
  60 s (`stock-countries`), clave por cliente web/app, vaciada al editar.
- **Asignar.** `PUT /api/admin/catalog/products/{id}` con `stockCountries: string[]`: `null`/ausente = no cambia;
  `[]` = quita todos. Se normaliza a mayúsculas sin repetidos; un código que no sea ISO-3166 alfa-2
  (`Locale.getISOCountries()`) da **400** `Código de país no válido: 'XX'...` y no guarda nada.
- **Carga masiva y bus.** `BulkProductDtoIn.stockCountries` (misma regla: ausente = no se toca; lista, aunque
  vacía, = así queda) y `ProductBulkExportMapper` lo exporta **siempre**, para que viaje PRE→PRO por el bus.
  Ojo: el bus solo anuncia productos **verificados**; los países se asignan en PRE y llegan a PRO con ellos.
  Desde la web alpha.16 se editan también en la propia ficha; lo que se edite **en PRO** se pierde cuando el producto
  vuelva a llegar desde PRE, así que el sitio donde ponerlos es PRE.
- **La web de PRO no ofrece este filtro** (22-dic-2026, `filtroPorPais: false` en su entorno) hasta que haya productos
  situados en otros países. La API no cambia.
- **Datos.** Tabla `product_stock_country(product_id, country_code)` (v213), índice por `country_code`. El índice
  de búsqueda no cambia (`products-v6`); `stockCountries` va en `_source` sin mapear y el filtro lo resuelve la BD.

## 6 ter. Recuperar la contraseña: enlace o código de 6 cifras (v204, 14-dic-2026)

Sin sesión. Dos pasos; el segundo admite dos formas, para la web (enlace) y para la app móvil (código).

**1. Pedir el correo** — `POST /api/auth/password-reset/request` `{ "email": "…" }` → `202`, exista o no la cuenta
(sin enumeración). Lleva captcha como siempre. Cada petición invalida las anteriores del usuario (enlace **y** código).
El correo (en el idioma de la cuenta, 8 idiomas) trae **ambas cosas**: el botón con el enlace
`…/password-reset?token=…` y, bien visible, un **código numérico de 6 cifras**.

| | Caduca |
|---|---|
| Enlace (`token`) | 30 minutos |
| Código de 6 cifras | **15 minutos** desde que se pidió (el enlace sigue valiendo hasta los 30) |

**2. Confirmar** — `POST /api/auth/password-reset/confirm` → `204`. Una de las dos formas del cuerpo:

```json
{ "token": "…del enlace…", "newPassword": "N3w-P@ssw0rd" }
```
```json
{ "email": "ana@example.com", "code": "123456", "newPassword": "N3w-P@ssw0rd" }
```

- Si llega `token` se usa el enlace (comportamiento de siempre); si no, el par `email` + `code`. `newPassword`:
  8 a 128 caracteres y la política de contraseñas de siempre (una débil se rechaza **sin gastar un intento**).
- **Un solo error para todo fallo del código**: email inexistente, sin solicitud vigente, código malo, caducado,
  agotado o con formato no válido → `422` (`BusinessException`, «Invalid or expired token»). No revela si la cuenta
  existe.
- **Cinco intentos por solicitud:** cada código erróneo suma un intento; al 5.º la solicitud queda consumida y hay
  que pedir otra (el código bueno ya no sirve).
- **Diez fallos al día por cuenta**, sumando todas sus solicitudes de las últimas 24 h: pedir otro código NO devuelve
  intentos. Alcanzado el tope, ni el código bueno vale (mismo `422`) hasta que pasen; el **enlace** del correo sigue
  funcionando. Auditoría `auth.password_reset.code_blocked`. Sin este tope se pedían códigos sin fin desde IP
  distintas y se probaban 5 de cada uno.
- El código se guarda solo como hash (`sha256(tokenHash:código)`), nunca en claro.
- Al confirmar, por cualquiera de las dos vías: contraseña nueva, contador de fallos y bloqueo a cero, **todas las
  sesiones revocadas** y auditoría `auth.password_reset.confirm` (los códigos erróneos, `auth.password_reset.code_failed`).
- Límite por IP: `POST /api/auth/password-reset/confirm`, 5 por hora (`auth.reset.conf`); `request`, 20 por hora.

---

## 6 ter bis. Activar la cuenta: solo un código de 6 cifras (v206, 17-dic-2026)

Sin sesión. Tras `POST /api/auth/register` la cuenta nace inactiva y el correo de bienvenida (idioma de la cuenta,
8 idiomas) trae **solo un código numérico de 6 cifras**, sin enlace. Igual en la web y en la app: el enlace que había
hasta el 17-dic llevaba a la web también a quien se daba de alta en la app, que pedía un código que el correo no
traía. La invitación del panel (`inviteUser`) manda el mismo correo con código.

**Activar** — `POST /api/auth/activate` → `204`:

```json
{ "email": "ana@example.com", "code": "042913" }
```

- `email` se normaliza (recorte y minúsculas) y los espacios del `code` se ignoran («042 913» vale).
- **Un solo error para todo**: correo sin cuenta, cuenta ya activa o dada de baja, código malo, caducado o agotado →
  `422` con código `ACTIVATION_CODE_INVALID` y su mensaje en el idioma de la petición. No revela si la cuenta existe.
- El código caduca a las **24 horas** y vale **5 intentos**: al 5.º deja de valer aunque luego llegue el bueno.
  `POST /api/auth/activate/resend` `{ "email": "…" }` (captcha, `204` siempre) manda un código nuevo, invalida el
  anterior y devuelve esos 5 intentos, pero **no más de 10 por cuenta en 24 horas** (v207): reenviar no los devuelve.
- Cada intento se **reserva en la base antes de comparar** (UPDATE condicionado): varias peticiones a la vez no
  prueban más códigos de los permitidos.
- Se guarda solo como hash (`sha256("activacion:" + email + ":" + código)`), nunca en claro. Auditoría
  `auth.activate` y, por fallo, `auth.activate.failed`.
- Límite por IP: `activate`, 20 por hora (`auth.activate`); `activate/resend`, 5 por hora.
- **Entrar sin haber activado:** `POST /api/auth/login` con la contraseña **correcta** de una cuenta que solo espera
  su código responde `403` con código `ACCOUNT_NOT_ACTIVATED` (mensaje traducido). La web y la app llevan entonces
  a la pantalla del código con el correo puesto; sin esto, quien cerraba la app antes de teclearlo no podía volver.
  No enumera: hace falta la contraseña buena. Con la mala, o si la cuenta está dada de baja, el `401` genérico, y la
  mala cuenta para el bloqueo de siempre; bloqueada la cuenta, responde el `401` aunque la contraseña sea buena.
- `email` y `code` son **obligatorios**: sin cualquiera de los dos, `400` de validación. Los enlaces del correo
  antiguo, que activaban solo con su testigo, ya no se aceptan (retirados el 17-dic-2026, con todos caducados).

---

## 6 quater. Acceso con Google desde la app: selector nativo de Android (15-dic-2026)

La app móvil **no abre ninguna página web** para entrar con Google. Le pide la cuenta a Android (Credential
Manager), recibe un **ID token** firmado por Google y lo canjea aquí por el mismo par de tokens que el acceso
con contraseña. Antes abría `accounts.google.com` en la vista de navegador, y en un teléfono real el navegador
convirtió la dirección de correo de la cuenta en un atajo de «Enviar correo»: al tocarla se abría Gmail.

```http
POST /api/auth/google/id-token
Content-Type: application/json

{ "idToken": "<JWT de Google>", "nonce": "<testigo de este intento>" }
```

Pública (aún no hay token) y limitada a **10 por minuto e IP** (`auth.google.api`). Responde `200` con el mismo
cuerpo que `POST /api/auth/login`: `token`, `refreshToken`, `tokenType`, `expiresIn`, `user`.

El backend comprueba la firma con las claves de Google, el emisor (`accounts.google.com`), la **audiencia** —el
cliente OAuth **web** de NX036, que es el `serverClientId` que la app pasa a Android—, la caducidad, que el
`nonce` del token sea el que viene en el cuerpo, que el correo esté verificado y que el token no se haya usado ya: cada ID token abre UNA sesión (se anota su SHA-256 en Redis hasta que caduca), porque el `nonce` lo genera la app y viaja dentro del token, así que por sí solo no impide repetirlo. Las reglas de la cuenta son las
MISMAS que en el acceso web (`GoogleSignIn`).

Errores, todos `401` con su código traducido por `X-Lang`. Aquí el motivo SÍ se dice: solo se llega con un
token que Google firmó para esa persona.

| `code` | Cuándo |
|---|---|
| `GOOGLE_TOKEN_INVALID` | Firma, emisor, audiencia, caducidad o `nonce` que no cuadran |
| `GOOGLE_EMAIL_UNVERIFIED` | El token no trae un correo verificado |
| `SOCIAL_LINK_REQUIRED` | El correo es de una cuenta con contraseña aún no vinculada a Google |
| `SOCIAL_MFA_REQUIRED` | La cuenta tiene verificación en dos pasos: hay que entrar con contraseña y código |
| `SOCIAL_ACCOUNT_DISABLED` | Cuenta desactivada, dada de baja o bloqueada |

Para que Android entregue el token hace falta un cliente OAuth de tipo **Android** en Google Cloud, en el mismo
proyecto que el cliente web: paquete `com.nx036.app` más el SHA-1 de la clave de firma de Play y, para los
paquetes firmados en local, el de la clave de subida. En el backend no cambia nada de configuración: la
audiencia es `GOOGLE_CLIENT_ID`.

---

## 6 quater bis. Verificación en dos pasos y cambio de contraseña (22-dic-2026)

Un testigo válido ya no basta para tocar la verificación en dos pasos. Todos bajo `/api/me/2fa`, con sesión:

| Ruta | Cuerpo | Qué se exige |
|---|---|---|
| `POST /setup` | `{ "password"? }` (el cuerpo entero es opcional) | La contraseña, o haber presentado credenciales (contraseña, Google, 2FA) en este dispositivo hace 15 min o menos; renovar el testigo no cuenta |
| `POST /verify` | `{ "otp", "password"? }` | Lo mismo que `setup` |
| `POST /disable` | `{ "password" }` | La contraseña |
| `POST /backup-codes/regenerate` | `{ "password"? , "otp"? }` | La contraseña o el código actual de la app |

Errores (`422`, con `code` y `message` en el idioma de la petición): `REAUTH_REQUIRED` (falta confirmar),
`INVALID_PASSWORD`, `INVALID_OTP`, `ACCOUNT_LOCKED`. Cada contraseña o código mal escrito, aquí y en
`POST /api/me/password`, cuenta para el mismo bloqueo del acceso (5 fallos, 15 minutos). Las cuentas creadas
con Google no tienen contraseña: confirman volviendo a iniciar sesión.

Desde el 22-dic-2026, el acceso web de la app (`/oauth2/authorization/google?client=mobile`) solo vuelve a
`nx036://` si no viene de un Android: allí se usa el selector nativo y el esquema lo puede registrar cualquier app. Desde
un Android el flujo termina en la web. Sigue valiendo para iOS y Expo Go (fuera de Android).

## 6 quinquies. Sesión de la web en el servidor (22-dic-2026)

**Los testigos no llegan al navegador.** Se guardan cifrados en `web_session` y el servidor los recupera en cada
petición a partir de una cookie. Solo lo usa la web: la app, los scripts y los socios siguen con `Authorization: Bearer`,
y una petición que lleve esa cabecera ignora las cookies. `/api/v1/**` no las acepta nunca.

```http
POST /api/auth/login
X-Client: web
Content-Type: application/json

{ "email": "…", "password": "…", "otp": "…" }
```

Responde `200` con `user` y **sin** `token` ni `refreshToken`, y pone dos cookies (`Secure`, `SameSite=Strict`, `Path=/`):

| Cookie | Qué es |
|---|---|
| `__Host-nx_sesion` | `HttpOnly`. Identificador al azar de 256 bits; en la base solo está su SHA-256 |
| `__Host-nx_csrf` | Legible por la web. Se devuelve en la cabecera `X-XSRF-TOKEN` |

- **Lo que cambia algo** (todo menos `GET`, `HEAD` y `OPTIONS`) exige `X-XSRF-TOKEN` y venir de nuestro origen
  (`Sec-Fetch-Site`, o `Origin` si falta). Si no, `403` con código `CSRF_REJECTED`.
- **Caducidad**: 24 horas sin uso y 7 días en total. La renovación la hace el servidor; la web no llama a
  `/api/auth/refresh`.
- **Sesión muerta**: la petición sigue como anónima. `GET /api/me` responde vacío y retira las cookies.
- **`POST /api/auth/logout`** cierra solo la sesión con la que se llama, en la web y en la app.
- **Google y GitHub**: `/oauth2/authorization/{google|github}?client=web&nonce=…` vuelve a
  `/auth/callback#sesion=1&nonce=…`, con las cookies ya puestas. Desde el 22-dic-2026 es la única vuelta a la web: sin
  `client` también vuelve así, y los testigos solo van en la dirección de la app (`client=mobile`, iOS y Expo Go).

---

## 6 quinquies. En qué idioma sale cada texto (18-dic-2026)

Los 8 idiomas son `es`, `en`, `pt`, `zh`, `fr`, `de`, `it`, `nl`. La regla es una sola: **cada texto sale en el
idioma de QUIEN LO RECIBE**, no en el de quien dispara el envío.

| Texto | Idioma que manda |
|---|---|
| Mensajes de error (`message`) y cualquier respuesta a una petición | La petición: `X-Lang`, y si falta `Accept-Language`; por defecto `es` |
| Correos, avisos del buzón y push de pedido, plan, afiliado, soporte, campañas, aviso de versión de la app | `users.language` del destinatario (`es` si no lo tiene) |
| Cobro del plan fallido, avisos al afiliado, anuncio de una promoción (cada usuario recibe SU texto; las categorías, en su idioma y nunca en chino) | `users.language` |
| Estado de una solicitud de soporte | La cuenta del solicitante; sin cuenta, el idioma en el que escribió (se guarda en `payload.lang` de la solicitud); si no, `es` |
| Acuse del formulario de contacto | La cuenta de quien escribe; sin cuenta, la petición |
| Respuesta del admin a una consulta | El idioma de la cuenta del destinatario, nunca el del admin |
| Factura (PDF y correo) | `?lang=` si viene; si no, `users.language` |
| Página `/login` del servidor de autorización | `Accept-Language` del navegador; fuera de los 8, `es` |
| Newsletter | El cuerpo y el asunto los escribe el admin en un solo idioma; el pie y la baja, en el idioma de la cuenta del suscriptor |

Un idioma con región o en mayúsculas (`pt-BR`, `zh_CN`, `EN`) se reduce al de dos letras antes de elegir el
texto; uno que no es de los ocho cae en `es`. **Cuenta nueva con Google**: nace con el idioma de la petición
(`X-Lang` / `Accept-Language`), ya no siempre con `es`. El alta con correo y contraseña sigue tomando el `language`
que envía el formulario.

Normas de redacción (las vigila `EightLanguageTextsTest`): portugués de Portugal y de usted («a sua encomenda»);
alemán, neerlandés, italiano y español de tú; francés de «vous»; chino de «您» y con signos de ancho completo.

### Topes y permisos (22-dic-2026)

- Listados de administración de pedidos, monederos, categorías y proveedores: `size` se recorta a 200.
- `POST /api/admin/orders/{id}/invoice/send-test?email=` es **solo ADMIN** (OPERATOR: 403).
- `PUT /api/admin/catalog/variant-values/{id}/image`: la imagen tiene que ser una URL de nuestro almacén de medios o vacía;
  otra responde 422 `VARIANT_IMAGE_NOT_OURS`.
- Registro, perfil y direcciones: los nombres no admiten `<` ni `>` (400 `NAME_MARKUP_NOT_ALLOWED`).

## 7. Rate limits por plan

Las cuotas del API partner se aplican **per `client_id`** y dependen del plan del JWT (claim `plan`):

| Plan | Quota | Origen |
|---|---|---|
| `sandbox` (FREE) | **1 req/min** | `customer_subscription` con plan FREE, o usuario sin suscripción activa |
| `paid` (STARTER/PRO/ENTERPRISE) | **5 req/min** | `customer_subscription` ACTIVE/TRIALING con plan STARTER, PRO o ENTERPRISE |

Las cuotas aplican a estos buckets independientes:
- `partner.catalog.read` (`/api/v1/partner/catalog/**`)
- `partner.orders.write` (`/api/v1/partner/orders/**`, incluye crear/pagar pedido)
- `partner.shop.sync` (`/api/v1/partner/shop/**`) — política **declarada pero sin ruta servida** hoy: la
  conexión/sync de tienda va por `/api/me/shops/**` (sesión) y el inbound por
  `/api/v1/integrations/shops/{shopId}/orders` (bucket propio `inbound.shop`).

Cada respuesta incluye:

```http
RateLimit-Limit:      5
RateLimit-Remaining:  4
RateLimit-Reset:      37
X-RateLimit-Policy:   partner.catalog.read
```

En `429`:
```http
Retry-After: 22
{"code":"RATE_LIMITED","message":"Demasiadas solicitudes. Espera unos segundos e inténtalo de nuevo.","policy":"partner.catalog.read","retryAfterSeconds":22}
```

### A quién se le cuenta (22-dic-2026)

- El `sub` y el `plan` de un Bearer **solo valen si la firma del testigo es nuestra y no ha caducado**. Un token
  inventado o ilegible cuenta por IP y con el cupo `sandbox`. Lo mismo en `chat.ask` y `cart.suggestions`: por
  cuenta con sesión, por IP sin ella.
- La IP del cliente es `CF-Connecting-IP` **solo si la petición demuestra haber pasado por el CDN** (cabecera
  `X-Nexadrop-Edge` con `CDN_SHARED_SECRET`); si no, la que añade el proxy de confianza. Sin secreto configurado
  se cree la cabecera, como en local, y queda un aviso en el registro.
- Límites, revocación y canal de precio miran la ruta **decodificada**. Una ruta que no se puede decodificar
  responde `400` `INVALID_PATH`.
- Webhooks entrantes (`/api/v1/integrations/shops/{id}/**`): además del cupo por tienda (240/min) hay uno por IP,
  `inbound.shop.ip`, de 600/min, que se comprueba antes. En memoria cada política tiene su propio almacén.
- Los `401` de sesión cerrada o testigo revocado llevan `code` `SESSION_REVOKED` o `TOKEN_REVOKED` y el mensaje
  en el idioma de la petición (`X-Lang` / `Accept-Language`).

Las revocaciones de testigos se guardan además en la base de datos (`jwt_revocation`): que Redis desaloje la clave
ya no devuelve la validez a un testigo revocado.

**Código de baja de la cuenta**: 5 intentos por código y 10 en 24 horas. Agotados, el código deja de valer aunque sea
el bueno y la respuesta es la misma que con un código erróneo.

Las soluciones del captcha (ALTCHA) valen una sola vez en todo el servicio, no una por réplica.

El cliente de pruebas `demo-partner-paid` tiene secreto propio (`PARTNER_PAID_SECRET`); sin él no existe. Antes era
el de `demo-partner` con `-paid`.

Auto-discovery de políticas (público, sin auth): `GET /api/v1/rate-limits`. La publicación de reseñas tiene sus
propias políticas (`review.*`), documentadas en la sección 6 bis.

### Cómo cambia el plan

El plan se resuelve en cada emisión de JWT (a través del token customizer):

1. Si el RegisteredClient tiene `nexadrop.plan` setting → override directo.
2. Si tiene `nexadrop.owner_user_id` → mira `customer_subscription.findActiveByUserId(...)` y deriva el tier.
3. Si nada → `sandbox`.

**Cambios de suscripción se aplican automáticamente** vía webhook de Stripe (`customer.subscription.created/updated/deleted`) → `PartnerPlanSyncService.syncForUser` reescribe el setting en `oauth2_registered_client.client_settings`. Además, al reescribir el plan se **revocan de inmediato los JWT ya emitidos** de ese client (`RevocationService.revokeAllForClients`), de modo que el nuevo plan surte efecto sin esperar a la expiración: el partner debe pedir un token nuevo con `client_credentials`.

---

## 8. Cifrado de secretos at-rest (AES-256-GCM)

Desde la v215 (22-dic-2026) también van cifrados el `inboundSecret` de cada tienda (dentro de `metadata`) y los
secretos de firma de webhooks (`webhook_subscription.secret`, `partner_app.webhook_secret`). Un valor antiguo en
claro se sigue leyendo y queda cifrado al volver a escribirse. La API no cambia. En la sesión web, en cambio, los
testigos guardados tienen que venir cifrados: un valor en claro no se acepta.

Se cifran con AES-256-GCM antes de tocar la BD: los `accessToken` de las shops conectadas, el secreto 2FA,
el email de PayPal guardado, la clave privada de los JWK y, desde la v194 (9-dic-2026), los datos de cobro de
los afiliados (`bank_holder`, `bank_iban`, `paypal_email` y sus copias `dest_*` en `affiliate_payout`, vía
`EncryptedAtRestConverter`). La API no cambia: el afiliado sigue viendo el IBAN enmascarado y el admin lo
recibe legible en `/api/admin/affiliates/payouts/pending`. AES-256 es resistente a un ordenador cuántico
(ADR 0001). Formato del valor guardado:

```
gcm:<base64( version(1) | keyId(1) | iv(12) | ciphertext | tag(16) )>
```

Rotación de KEK: la lista en `nexadrop.crypto.token-keks` (`NX_TOKEN_KEKS`) admite varias claves. **Para rotar,
se pone la nueva DELANTE** (cifra lo nuevo) y la vieja detrás (sigue abriendo lo antiguo); al descifrar se
prueba la posición guardada y después las demás (GCM rechaza la clave equivocada, nunca devuelve basura).
Hasta el 9-dic-2026 eso no funcionaba: todo registro lleva keyId 0, y tras poner la nueva delante lo
anterior dejaba de leerse. Generar key:

```bash
openssl rand -base64 32
```

Si está vacía, en local y DES se genera una efímera al inicio con un WARN. **En PRE y PRO es obligatoria**
(`nexadrop.crypto.require-keks: true`): sin ella el backend no arranca, porque con una efímera todo lo
cifrado quedaría ilegible en el siguiente reinicio.

---

## 9. OpenAPI / Swagger UI

- JSON spec: `GET /v3/api-docs/partner` (también `/storefront`, `/admin`)
- UI navegable: `/swagger-ui.html` (rol ADMIN u OPERATOR). Desde el 22-dic-2026 **no hay formulario de acceso del
  servidor** (`/login`): validaba la contraseña sin segundo factor. Lo protegido responde `401` sin redirigir, así que
  la interfaz no se puede abrir ya desde un navegador; `/actuator/**` se consulta por el puerto de gestión.
- Grupos visibles: **Partner** (OAuth2), **Storefront** (anon), **Admin** (cookie)

---

## 10. Quick start (curl real)

```bash
# 0) Tu user con plan PRO (suscripción ACTIVE) ya emite tokens "paid"
# 1) Generar credentials
USUARIO=$(curl -s -X POST $HOST/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"email":"partner@mi.com","password":"…"}' | jq -r .token)
# Crear API key
CRED=$(curl -H "Authorization: Bearer $USUARIO" -X POST $HOST/api/me/api-keys \
  -H 'Content-Type: application/json' \
  -d '{"name":"prod","scopes":["catalog.read","orders.write","shop.sync"]}')
CLIENT_ID=$(echo "$CRED" | jq -r .clientId)
CLIENT_SECRET=$(echo "$CRED" | jq -r .clientSecret)

# 2) Token (12h)
TOKEN=$(curl -s -X POST $HOST/oauth2/token \
  -u "$CLIENT_ID:$CLIENT_SECRET" \
  -d "grant_type=client_credentials&scope=catalog.read orders.write shop.sync" | jq -r .access_token)

# 3) Catálogo por categoría
curl -H "Authorization: Bearer $TOKEN" \
  "$HOST/api/v1/partner/catalog/categories/electronics/products?size=10&sort=price_asc"

# 4) Pagar pedido con tarjeta
curl -H "Authorization: Bearer $TOKEN" \
  -H "Idempotency-Key: ord-99-card" \
  -X POST -H 'Content-Type: application/json' \
  -d '{"method":"CARD"}' \
  $HOST/api/v1/partner/orders/$ORDER_ID/payment-intent
```

---

## 11. Estado de la integración (qué SÍ y qué NO está)

| Pieza | Estado |
|---|---|
| OAuth2 client_credentials + JWT 12h | ✅ |
| Plan claim dinámico desde suscripción | ✅ |
| Self-service /api/me/api-keys | ✅ |
| Stripe webhook sync de plan | ✅ |
| Catálogo con filtros + categorías + variantes + proveedores | ✅ |
| Precio por país de mercado (`X-Country`, canal INTEGRATION) | ✅ |
| Stock visible en listado y por variante | ✅ |
| API directa de pedidos (`POST/GET /api/v1/partner/orders`) | ✅ |
| Aduana UE en pedidos (5 EUR/partida y bulto, DDP, plegado en envío y dentro de la base del IVA) | ✅ |
| Bloqueo por umbral de aduana (`CUSTOMS_THRESHOLD_EXCEEDED`) | ✅ |
| AES-256-GCM en accessToken de shops | ✅ |
| Inbound webhook HMAC (sync inverso) | ✅ |
| Pago de pedido: WALLET / CARD / PAYPAL / USDT | ✅ (CARD = Checkout hospedado; USDT = dirección manual, Coinbase solo webhook) |
| Metadata de plataforma en Stripe/PayPal | ✅ (Stripe sin `userId`/`purpose` en pago de pedido) |
| Rate limit por plan + headers RFC-9239 | ✅ |
| Idempotency-Key | ✅ — dedupe mientras exista la fila (sin ventana temporal de 24 h) |
| Adapter push real a Shopify / WooCommerce | ✅ (DROP-701; otras 10 plataformas "coming soon") |
| Revocación de JWT (por cambio de plan / logout) | ✅ vía `RevocationService` |
| OpenAPI spec exportable a Postman | ⚠️ via `/v3/api-docs/partner` JSON |
