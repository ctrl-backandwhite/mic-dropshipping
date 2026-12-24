---
description: Convenciones y trampas del catálogo — alta masiva, imágenes, traducciones y stock
globs: ["**/src/main/java/**/usecase/impl/*Catalog*", "**/src/main/java/**/*Product*", "**/src/main/java/**/*Image*", "**/src/main/java/**/*Translation*", "**/src/main/java/**/*Review*", "scripts/**"]
---

# Catálogo

## El alta masiva es DESTRUCTIVA

El bulk hace *upsert* por `external_id`, pero **reconstruye**: borra y recrea variantes, imágenes,
opciones, atributos, fichas técnicas y tramos, y **los escalares que no mandes quedan a NULL**.

- **Va la ficha ENTERA o no va.** Mandar «solo un campo» borra el resto.
- Recrear las variantes **les cambia el identificador**, y con él cualquier línea de carrito
  guardada que apuntara a ellas.
- Para tocar unas pocas columnas de un producto ya cargado, **SQL directo**: más seguro y mucho más
  barato.
- **Por el bus NO es tan destructivo** (v4, 19-nov-2026): solo se reconstruye lo que viaja en el mensaje.
  Reseñas de compradores, listados de tienda, stock y señales de PRO se conservan, y las variantes casan
  por SKU o por firma de opciones conservando su id. La carga manual sigue igual.
- **Sin partida o sin peso no entra** (24-dic-2026, orden del titular): `exigirAduanaEnLaCarga` rechaza la fila antes de
  escribir. Nunca se arregla con un perfil genérico para la familia: una partida equivocada es peor que un rechazo, y
  `dep-acu-*` lleva bañadores y también aletas. Control: `scripts/revisa_aduana.sql`, todo a 0 en PRE y PRO. Los juegos de
  regalo se clasifican por su contenido con `scripts/completa_aduana.py`; con perfume o mechero, se pausan.
- **NORMA: el export/import masivo y su JSON de ejemplo tienen que funcionar y estar al día
  siempre.** Es la vía por la que entra el catálogo; si se rompe, no entra nada.

## Imágenes: el objeto lo nombra el HASH DEL CONTENIDO

De ahí salen dos trampas que no son evidentes:

- **Varias filas comparten el mismo objeto.** Borrarlo porque una ficha ya no lo usa deja a las
  otras apuntando a un objeto que no existe: la foto no falta, falta el puntero.
- **Las fotos repetidas de una ficha NO coinciden por `source_url`**: las unifica el espejado al
  nombrarlas por el hash. Buscar duplicados por URL no encuentra nada.
- **Reordenar imágenes reasigna el ROL por posición.** Reutilizar ese endpoint para otra galería
  convierte una foto de detalle en principal sin que nadie lo pida.
- **Quien cambie la dirección de una imagen tiene que avisar a la tienda**, o la ficha se queda en caché con
  la del proveedor (403) o con un objeto ya borrado (404): `anotaCambios` en `ImageMirrorService`, y
  `EspejadoProgramado` vacía las cachés, como mucho cada 15 s.
- **La tienda no espeja** (`mirror-enabled=false`): al importar se lo encarga a `backend-espejado` por Redis
  (`EspejadoPorEncargo`). Un barrido nuevo va en `EspejadoProgramado`, que solo existe en quien espeja: en
  `ImageMirrorService` las réplicas de la tienda le quitarían el cerrojo para no hacer nada.
- **`backend-espejado` no consume el bus** (`BUS_CONSUMIR=false`): con otro grupo importaba cada producto por
  segunda vez y borraba las fotos de color ya copiadas (PRO, 28-ago a 10-dic-2026).
- **Al público no se le da NADA del proveedor**: ni la dirección de alicdn de una foto (`ImagenDelProveedor`),
  ni su identificador, ni el precio del tramo, que guardado es el COSTE en yuanes (`/price-tiers` lo entregaba
  sin sesión hasta el 10-dic-2026). Un acceso nuevo de `StorefrontCatalogController` pasa por `paraQuienPregunta`.
  En las fotos `sourceUrl` lleva la nuestra y no un nulo: la app móvil exige el campo.
- **La dirección de un producto no lleva su identificador de 1688** (`SlugDeProducto`: título + sufijo al azar,
  v196): `/catalog/product-857520402373` era `detail.1688.com/offer/857520402373`. La «marca» es la fábrica y
  tampoco se publica, SALVO como fabricante en el bloque legal, que lo exige el art. 19 del Reglamento 2023/988.
- Lo mismo con los vídeos: **el mismo vídeo en decenas de fichas lo reparte la carga**, porque 1688
  lo sirve por proveedor. Limpiarlo no sostiene nada; se rechaza al dar de alta.

## Traducciones

- **Toda traducción que entra se normaliza** a su forma canónica. Si el chino coincide con un patrón
  conocido, se escribe la forma canónica en vez de dejar el original.
- **`product_review` tiene una fila POR IDIOMA.** Un `UPDATE` sin filtrar por `language` mete el
  texto español en la ficha de los ocho idiomas.
- El título chino de origen (`title_zh`) **no es una traducción**: es el título del proveedor y
  sirve de reserva. En la mayoría de las referencias activas lleva español.

- **La ingesta no guarda chino en lo que ve el comprador** (22-dic-2026). Marca y proveedor: el latino ya guardado
  gana; si no lo hay, `RomanizadorChino.empresa` (el chino queda en `supplier.name_zh`). Hay DOS caminos que crean
  proveedor: `upsertSupplier` y `proveedorPorNombre` (carga masiva y bus). `ship_from`: `RomanizadorChino.lugar`.
  Ficha `zh`: solo entra lo que pasa `TextoDeFichaChina.esUtil`; de reserva, el título chino. La meta no viaja por el
  bus: `ProductSeoMetadata` rehace la china que no valga.
- **`RomanizadorChino` es el port de `scripts/romaniza_empresas_zh.py`**: una tabla que se cambie en uno se cambia en
  el otro. Las lecturas con dos pronunciaciones están en su enum `Lectura`.

## Convenciones que sorprenden

- **El stock NO se agota.** Es dropshipping: `StockService` es no-op y no hay comprobación de
  existencias al hacer un pedido. Un «fallo» de stock agotado es casi siempre otra cosa.
- **`verified` lo controla SOLO el titular** desde su cola de revisión. Ningún proceso automático lo
  pone a `true`.
- **El país de origen es obligatorio y siempre `CN`.** Vacío no vale: un producto sin origen abre su
  propia línea de aduana y cuesta 5 EUR más.
