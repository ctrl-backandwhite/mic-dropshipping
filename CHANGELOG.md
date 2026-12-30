# Registro de cambios

Todas las versiones siguen [SemVer](https://semver.org/lang/es/). Hasta que el titular lo diga, se publican
versiones **alfa** (`0.1.0-alpha.N`): cada repositorio sube su `N` solo cuando cambia, se apunta aquí y se etiqueta en
git (`v0.1.0-alpha.N`). La versión oficial será la `1.0.0`.

## [0.1.0-alpha.37] — 2026-12-30

- **El comprador hace una sola compra, salga en los envíos que salga.** La API ya no le dice en cuántos paquetes viaja su pedido: el pago
  y el carrito no llevan el número, `shipments` le llega vacío y la opción combinada se le presenta como `CON_BATERIA`. Los importes y el
  reparto no cambian.
- **Un solo seguimiento.** Una fase aparece cuando la han alcanzado todas las cajas, y la guía que se enseña es la de la más retrasada. Si
  llega una parte, el correo, el aviso y el seguimiento dicen «Ya ha llegado parte de tu pedido; el resto está en camino»; con otra caja
  aún sin salir a reparto, «Una parte de tu pedido está en reparto». En los ocho idiomas, y también en los avisos ya guardados.
- **El panel recibe cada envío por separado desde que se paga**, antes de emitir la guía: contenido, peso, línea y motivo de la división.
  El previsto sale del mismo reparto con el que se emite. Buscar `NX-…-2` encuentra el pedido.
- **Buscar un pedido por su número en el panel lo encuentra.** Devolvía todos los pedidos, porque le bastaba con que coincidiera el «NX».
- **La ficha del pedido en el panel dice por qué se divide** también cuando se compra una variante. Salía vacío: el peso de la variante se
  leía fuera de la transacción y el error solo quedaba en el registro.
- El motivo `BUYER_CHOICE` pasa a `BATTERY`: el comprador ya no elige dividir; se divide porque la mercancía no puede viajar junta.

## [0.1.0-alpha.36] — 2026-12-30

- **Un paquete se llena hasta 2 kg de peso real.** Antes también lo partía el volumen, y mal medido: se apilaban todos los artículos sobre
  la base del mayor. Unas zapatillas y dos relojes (932 g) contaban 2.112 g y salían en dos paquetes; ahora van en uno. El volumen es la
  suma del de cada artículo (`ParcelBox`, la única cuenta de medidas): una prenda plana con un reloj no paga el aire de
  juntar la base de una con el alto del otro.
- **El volumen se sigue pagando, pero no parte el pedido** donde el transportista tarifa por encima de 2 kg. El tope de cada destino es un
  dato: `carrier_shipping_zone.max_billable_grams` (migración v225). Vale 2.000 hasta que se mida su tarifa, y volver a 2.000 lo deshace.
- **Lo que cabe junto va junto.** La opción separada por batería solo se ofrece si no aumenta el número de paquetes, o si ninguna línea
  admite el pedido entero.
- El carrito dice el peso real y el hueco que queda. La cotización, el arancel, el pedido y las guías reparten con los mismos límites.
- Las sugerencias solo dicen «en vez de…» cuando juntar el producto sale más barato que enviarlo aparte.
- El sondeo de tarifas mide además hasta 10,5 kg, con dos pesos pegados a los 2 y a los 5 kg (ahí salta el precio por kilo), y un fallo en esos pesos no borra lo ya medido.
- Se sigue partiendo por más de 2 kg, por el valor máximo por paquete y para no mezclar parte del paquete de un proveedor con otro.

## [0.1.0-alpha.35] — 2026-12-29

- **Los pedidos de más de 150 € a la UE se dividen en paquetes**, cada uno con su guía, su envío y sus 5 € por partida, en vez de
  bloquearse. Solo se bloquea si un artículo, él solo, llega al límite de un paquete contando su envío y su arancel. Política nueva `SPLIT`
  en `country_customs_rule`; volver a `BLOCK` la deshace. Fuera de la UE no cambia nada.
- **Menos paquetes al dividir por valor.** Lo que sobraba salía en un paquete por artículo, cada uno con su envío y su arancel; ahora se
  reparte el pedido entero. El pedido guarda el límite con el que se cobró y las guías, de YunExpress y de 4PX, salen con ese reparto.
- **El «descuento por tu compra» paga primero el arancel.** Solo se ve como descuento lo que sobra, y el arancel cubierto se enseña a
  0,00 €. El total es el mismo.
- **Arancel sin céntimos sueltos:** lo que los precios ya llevan se resta en euros y se convierte una vez. Salía 5,01 €, 3,99 € o 0,01 €.
- La cotización trae `parcelCount` y `customsBlockedByItem`. Migración v224: `customer_order.max_parcel_value_cents` y la política de los
  27 países de la UE.
- Con más de 10.000 unidades a un destino con tope por paquete solo se vende si el pedido entero, con envío y arancel, queda por debajo.

## [0.1.0-alpha.34] — 2026-12-29

- **Pedidos del mismo comprador en un solo paquete** (`JOINT_SHIPMENT_ENABLED`, apagado por defecto). Si dos o más pedidos pagados van a la
  misma dirección, caben en una guía y sale más barato, el panel lo propone; lo confirma un administrador. Mientras decide, el envío espera
  48 horas como mucho desde que la mercancía del primero sale hacia el almacén (`JOINT_SHIPMENT_WAIT`). Solo con YunExpress.
- Los pedidos juntados comparten guía, registro de almacén, seguimiento y un solo correo por hito que los nombra a todos. No cambian cobros,
  facturas ni importes.
- **Aviso cuando un pedido vaya a salir en más de un paquete**, con el motivo: peso, valor, unidades o envío dividido elegido por el comprador.
- El detalle del pedido dice con qué otros viaja (`travelsWith`).
- El selector «裤尺寸» (talla de pantalón) de 1688 se llama «Talla»: salía en chino en los ocho idiomas.
- Migración v223: `joint_shipment` y `joint_shipment_order`. Detalle en `docs/envio-conjunto.md`.

## [0.1.0-alpha.33] — 2026-12-29

- **La dirección de un producto nuevo sale siempre de su título en español.** Si el título chino llevaba cifras o letras latinas («2026», «V», «temu»),
  la dirección se quedaba con ellas (`/catalog/2026-8ad05bc7`). Las direcciones que ya existen no cambian.

## [0.1.0-alpha.32] — 2026-12-29

- **El arancel de la UE se enseña a su importe oficial, 5,00 € por partida**, en el checkout, el pedido, la factura y los avisos del
  catálogo. Salía a 6,05 € porque llevaba dentro su IVA. Ahora ese IVA va en el precio del producto, como en los que tienen el arancel
  subsidiado: si el subsidio no lo cubre entero, el precio sube el IVA de lo que falta (1,05 € como mucho en España).
- **El comprador paga lo mismo.** El arancel se cobra por partida y bulto y ese IVA va en cada unidad, así que el de los aranceles que no se
  cobran vuelve en el «descuento por tu compra».
- Migración v222: `order_item.uncovered_duty_cents`. Los pedidos anteriores se siguen viendo como se cobraron.
- `httpclient5` 5.6.6: corrige dos fallos críticos de validación de certificados publicados el 29-dic.

## [0.1.0-alpha.31] — 2026-12-28

- **El precio lleva dentro el IVA del país** donde lo pagamos nosotros (UE, Canadá, México, Emiratos y Arabia Saudí): catálogo, ficha,
  tramos, cesta, envío, arancel, pedido y factura. El total es la suma de lo que se ve y nadie vuelve a sumar el impuesto; solo se
  dice «IVA incluido». El comprador paga lo mismo que antes, salvo algún céntimo de redondeo.
- **Donde se paga al recibir** (hoy, Colombia) el precio va sin IVA y se avisa: la ficha dice el porcentaje, y el checkout, el pedido y la
  factura, una estimación que no está en el total.
- Campo nuevo `saleTax` en la ficha, la cotización y el pedido. Migración v221: `customer_order.prices_include_tax`. Los pedidos
  anteriores conservan su desglose y su factura.
- No cambian el valor declarado, el límite de 150 €, los precios que van a tiendas conectadas ni la comisión de los afiliados.
- Cambiar desde el panel el IVA de un país, o la cobertura de un transportista, avisa a todas las réplicas.
- Factura en PDF: el descuento salía como «#10,66 €» porque la letra no tiene el signo menos tipográfico. Ahora «-10,66 €».

## [0.1.0-alpha.30] — 2026-12-24

- **`scripts/modules.py` prueba solo los módulos a los que alcanza un cambio.** El CI sigue pasando siempre todas las unitarias, ahora
  repartidas en tres trabajos a la vez.
- Reglas de arquitectura (`ModuleArchitectureTest`), pruebas de integración etiquetadas por módulo y una prueba más sobre lo que se
  nombra dentro de un texto: los parámetros de las cachés y de las consultas.
- Pasan a inglés los nombres que quedaban en español. No cambian la API, las columnas ni los valores guardados.

## [0.1.0-alpha.29] — 2026-12-24

- **Ya no queda ningún texto suelto que lea una persona.** Los avisos del almacén y del transportista, los fallos de 4PX, el
  seguimiento, los movimientos del monedero, la página de Stripe y PayPal y las secciones de la portada salen de enums en los
  8 idiomas. Los avisos a administradores van en el idioma de cada uno y los pasos del envío, en el del comprador.
- `HardcodedMessageTest` impide además las frases en español fuera de esos enums.

## [0.1.0-alpha.28] — 2026-12-24

- Pedidos, compra y almacén, socios y extras salen de `app` a su propio módulo: en `app` solo queda el arranque. Los pedidos hablan
  con la compra al proveedor, los avisos externos y los afiliados por interfaces, en la misma transacción que antes. No cambian la
  API, la base ni los importes.

## [0.1.0-alpha.27] — 2026-12-24

- Aduana, precios, envíos y escaparate salen de `app` a su propio módulo. Cotizar un envío (`ShippingCarrier`) queda separado de
  emitirlo (`FulfillmentProvider`). No cambian la API, la base ni los importes.

## [0.1.0-alpha.26] — 2026-12-24

- Divisa, identidad, mensajería y catálogo salen de `app` a su propio módulo, cada uno con sus pruebas y su `README.md`. Se
  sigue desplegando un único jar y no cambian la API, la base ni los precios.
- **Seguridad:** al abrir un ticket de soporte solo se enlaza un pedido propio. Antes bastaba con que el pedido existiera; ahora
  uno ajeno se ignora, igual que uno borrado, y el ticket se guarda sin él.

## [0.1.0-alpha.25] — 2026-12-24

- **Ningún mensaje de error en duro.** Los textos salen de enums por módulo, en los 8 idiomas; ya no se puede crear una
  excepción con un texto suelto. Donde antes salía el genérico («No se pudo completar la operación») o un texto en inglés,
  ahora sale el motivo concreto en el idioma de quien lee. No cambian los códigos de error.
- También salen en su idioma los motivos de un cupón rechazado, los avisos de las tiendas conectadas, el límite de
  peticiones, las validaciones, los fallos de base de datos y los informes de cargas masivas.
- Pedir un pedido de demostración donde están apagados responde 403; antes, 500.
- Dos pruebas lo mantienen: `HardcodedMessageTest` y `EightLanguageTextsTest`.

## [0.1.0-alpha.24] — 2026-12-24

- Las clases, métodos, variables y pruebas del backend pasan a llamarse en inglés (`docs/GLOSARIO.md`). No cambian la API, las
  columnas, los valores guardados ni los mensajes.
- Seguridad: `jaxb-core` 4.0.10 cierra un XXE; se retira su excepción de Snyk.
- `scripts/limpia_mezcla_idiomas.py` vuelve a encontrar los ficheros tras el paso a módulos.

## [0.1.0-alpha.23] — 2026-12-24

- El backend pasa a ser un proyecto por módulos: `common` (lo que usan todos), `app` (arranque, configuración y, de momento,
  el resto) y `test-support` (solo pruebas). Se sigue desplegando un único jar. No cambia la API, ni la base, ni los precios.
- El paquete `com.nexaplatform` pasa a llamarse `com.nx036`.

## [0.1.0-alpha.22] — 2026-12-24

- Las sugerencias del carrito ya no anuncian «+0,01 € de arancel»: era el redondeo de convertir por separado el arancel y su
  subvención. También responden antes, porque ese céntimo hacía seguir comprobando productos. No cambia ningún cobro.

## [0.1.0-alpha.21] — 2026-12-24

- **Peso y medidas editables por producto** (rol admin): `GET` y `PUT /api/admin/catalog/products/{id}/medidas` leen y guardan las
  medidas del paquete y el peso y las medidas de sus variantes. O entra todo o nada: una variante ajena, repetida o fuera de límites
  rechaza la petición entera. El peso se escribe en el campo que usa el envío y el del producto pasa a ser el de su variante activa
  más ligera.
- Si el producto está verificado, el cambio se anuncia al bus como cualquier otra edición.
- El pedido mínimo (`moq`) de la edición rápida solo admite de 1 a 10.000; antes entraban el cero y los negativos.
- El subsidio de envío no se recalcula al cambiar un peso, y los pedidos ya creados no cambian.

## [0.1.0-alpha.20] — 2026-12-24

- **El carrito sabe cuánto pesa su paquete y qué cabe en él.** `POST /api/catalog/cart-suggestions` devuelve además `parcel` (peso
  que se factura, paquetes, sitio libre, envío que se paga y gramos que caben por el mismo precio), y de cada sugerencia, su peso,
  si hay que elegir talla o color y cuánto sube o baja el envío y el arancel que se pagan. Los campos de antes no cambian.
- Cada sugerencia se comprueba pasando el carrito, con ella dentro, por el cálculo del pago. Se descarta la que abre otro paquete,
  quita el envío gratis, acerca el pedido a los 150 €, lleva batería si el carrito no la lleva o no cabe en alguna de sus tallas.
- Donde se cobra arancel por partida van delante los productos del grupo del carrito y los que llevan el arancel cubierto en su
  precio, que no suman nada. La consulta para en cuanto tiene tres buenos: cada comprobación es un cálculo entero del pago y hace esperar a quien compra.
- Ya se sugiere también donde no hay arancel por partida y cuando el carrito no tiene grupo arancelario aprobado.
- El hueco del paquete tiene en cuenta la variante elegida y el volumen; antes salía mayor que el real.
- No cambia ningún precio ni ningún cobro.
- `docs/api/INTEGRATION.md` documenta la ruta, que no figuraba.

## [0.1.0-alpha.19] — 2026-12-24

- **Ningún producto entra sin partida arancelaria o sin peso.** La carga masiva y el alta manual rechazan esa ficha antes de
  escribir nada y dicen qué le falta; las demás filas del lote entran. Hasta ahora, si la categoría no tenía perfil aduanero, el
  producto quedaba a la venta y el pedido se cobraba sin poder enviarse: 28 juegos de regalo en PRE.
- El producto o la variante que llegan sin peso toman el de sus hermanos, también la variante que se crea en el panel, y sin
  país de origen se pone China.
- Los bañadores ya tienen perfil aduanero: material, uso y caja.
- Guiones: `completa_aduana.py` rellena lo que falte en una base y `revisa_aduana.sql` comprueba que no falte nada.
- **Pesos realistas** (23-dic, solo guiones): `pesos_realistas.py` baja los exagerados a lo que declara el proveedor, y
  `subsidio_de_envio.py` admite `--solo-bajar` y `--productos`.

## [0.1.0-alpha.18] — 2026-12-23

- **Filtrar por precio ya no tarda un minuto con el catálogo grande** (54-68 s en PRE, con 11.934 productos). Tres causas:
  - Editar un producto o copiarse una foto tiraba los precios de TODO el catálogo en todas las réplicas, cada 15-30 s con alguien
    trabajando en él. Ahora un producto solo tira los suyos y una foto, ninguno.
  - La regla de aduana se pedía a Redis por cada producto; ahora está en memoria, y editarla avisa a todas las réplicas.
  - El precalentado consultaba las rebajas por cada producto; ahora, una vez por página.
- Ningún precio cambia.
- **«Mis pedidos» ya no consulta la base una vez por pedido**: direcciones, líneas, productos y cobros se traen por tandas (con
  siete pedidos, de 78 consultas a menos de 20).
- **El aviso de una disputa o una devolución de Stripe dice lo que ha pasado**: pedido, importe en su moneda y si la disputa se
  abre, se gana o se pierde. Decía «la pasarela ha fallado» y daba céntimos. Dos disputas seguidas son dos avisos, y un
  reembolso hecho por la tienda no da falsa alarma.

## [0.1.0-alpha.17] — 2026-12-22

- **La cola de compras dice de quién es cada pedido** (`buyerId`, `buyerName`, `buyerEmail`, `buyerPurchases`) y va ordenada
  por comprador, así que los pedidos de una persona salen seguidos y no repartidos entre páginas. Un pedido de socio lleva
  el nombre del socio. `search` filtra por nombre, correo o número de pedido.

## [0.1.0-alpha.16] — 2026-12-22

- **Un cuerpo incompleto responde 400, no 500**, en la cotización de envío, importar por dirección, reservas de mentor,
  acciones por lote de usuarios y proveedores, y la equivalencia de categorías. Anunciar una promoción que no existe es
  un 404, y pedir como JSON una página de baja, un 406.
- **Se comprueban reglas que estaban escritas y nadie aplicaba**: textos legales sin título o con una versión que no es una
  fecha, e impuestos de país o región fuera de 0-100 %.
- Una línea sin producto ya no hace perder el resto de la cesta al entrar.

## [0.1.0-alpha.15] — 2026-12-22

- **El anuncio de una campaña y los avisos de afiliado, de soporte y del plan se leen en el idioma de la pantalla**: guardan sus ocho textos al
  crearse. Los anteriores se quedan en el idioma en que se mandaron.
- `/actuator/health/liveness` y `/readiness` responden sin sesión en el puerto público, para el entorno que no tiene
  puerto de gestión (DES). El resto de `/actuator` sigue pidiéndola.

## [0.1.0-alpha.14] — 2026-12-22

**Avisos al comprador** (v219)

- **Solo los esenciales**, por correo, bandeja y móvil: pago confirmado, enviado, en reparto, entregado (y cada paquete
  si son varios), incidencia, devolución y reembolso. Dejan de mandarse los del almacén, la aduana y la llegada al país,
  y se borran de la bandeja los ya guardados.
- **La bandeja guarda los 300 últimos de cada usuario** y se lee en el idioma de la pantalla, no en el del día del envío.
- **El seguimiento enseña un paso por fase**, sin el texto en inglés del transportista. El panel los sigue viendo todos.

**Dinero** (v217 y v218)

- No se devuelve un pedido que no se cobró; dos cancelaciones o reembolsos a la vez abonan una sola vez; una variante
  de otro producto no se vende; un pedido de tienda no se duplica y las comisiones de una solicitud no se pagan dos veces.
- Los webhooks de PayPal se comprueban con PayPal (`PAYPAL_WEBHOOK_ID`) y los cobros en USDT caducan a los 3 días.

**Accesos** (v215)

- La IP del CDN solo se acepta con su prueba; los límites y la revocación miran la ruta decodificada.
- Revocaciones duraderas, direcciones internas cerradas a las tiendas, secretos de tiendas y webhooks cifrados, e
  intentos limitados en el código de baja. Captcha de un solo uso entre réplicas.
- Cambiar la verificación en dos pasos pide confirmar la identidad; renovar la sesión no cuenta como identificarse.
- Retirado el formulario `/login` del servidor, y la vuelta de Google y GitHub a la web con los testigos en la dirección.

**Catálogo y conectores**

- La tienda del cliente recibe el precio de venta en su divisa e idioma, sin datos del proveedor; la API de socios, la
  cotización, las zonas y las tarifas tampoco los dan, y cada webhook va solo a su socio.
- Sin sesión solo se ve la primera página del catálogo, e importar por dirección exige sesión. Listados de administración
  con tope de 200 y fotos de reseña de hasta 26 MP.
- Los nombres no admiten `<` ni `>` y van escapados en los correos.

**CI**: acciones e imágenes fijadas por huella; las llaves solo están en el trabajo que publica.

## [0.1.0-alpha.13] — 2026-12-22

- **La web deja de tener los testigos de acceso: viven en la base de datos** (patrón BFF, RFC 10017 §6.1). Con
  `X-Client: web`, `POST /api/auth/login` pone dos cookies y no devuelve ningún testigo; `SesionWebFilter` recupera el
  de acceso en cada petición y lo renueva solo. Tabla `web_session` (v214): del identificador solo se guarda su
  SHA-256, y los testigos van cifrados. Caduca a las **24 h sin uso y a los 7 días en total**.
- **Protección contra peticiones de otras webs**: lo que cambia algo con cookie exige venir de nuestro origen y el
  testigo ligado a la sesión (`403 CSRF_REJECTED`).
- **Google y GitHub** vuelven a la web sin testigos en la dirección (`client=web`).
- **Salir cierra solo ese navegador**; antes cerraba también el móvil. Cambiar contraseña o rol, o desactivar la
  cuenta, cierra todas las sesiones.
- **Cerrar un dispositivo desde «Sesiones activas» lo cierra de verdad.** El bloqueo miraba una cookie que bastaba con
  borrar; ahora el dispositivo va firmado dentro del testigo (`sid`).
- `nx_device` se emite con `Secure`, y la IP de las sesiones ya no se puede falsear con `X-Forwarded-For`.
- **Dependencias**: Spring Boot 4.1.4, Jackson 3.3.1 y 2.23.1, Kafka 4.4.0, zstd-jni 1.6.0-3. Snyk queda a cero en
  alta y crítica (validación de certificados en Netty, memoria en zstd, denegación de servicio en Jackson).
- **«Envía desde» con espacio** («浙江 金华», como lo escribe 1688) salía «Zhejiang jinhua»; ahora «Jinhua, Zhejiang».
- La app, los scripts y los socios no cambian. La web anterior sigue funcionando hasta que se despliegue la nueva.

## [0.1.0-alpha.12] — 2026-12-22

- **La ingesta ya no guarda chino en lo que ve el comprador** (alta por API, carga masiva y bus de catálogo).
  Fábrica y proveedor se guardan romanizados (`RomanizadorChino`: topónimo + nombre en pinyin + forma jurídica en
  inglés; el original queda en `name_zh`), también el proveedor que crea la propia carga; «envía desde» sale como
  «Jinhua, Zhejiang»; la ficha china no admite el widget de 1688, `null null null` ni texto sin ideogramas (se usa el
  título chino) y una meta china sucia se recompone al reimportar. Eje nuevo «Formato del producto» (`产品规格`).
- **Barrido (`scripts/`).** `limpia_mezcla_idiomas.py` leía 6 de los 23 términos de ejes, y
  `romaniza_empresas_zh.py` no alcanzaba nunca tres formas jurídicas. Corregidos los dos.
- Dependencia nueva: `com.ibm.icu:icu4j` 79.1. El contrato de la API no cambia.

## [0.1.0-alpha.11] — 2026-12-21

- **El aviso de novedades y el de «Sigue donde lo dejaste» llevan sus productos.** El correo enseñaba las categorías con
  sus productos (foto, nombre, precio) y el aviso de la bandeja solo el texto. Ahora el `payload` del aviso guarda la
  misma lista que lleva el correo: `groups: [{name?, categoryId?, products: [{slug, title, image, price}]}]`. Novedades:
  un grupo por categoría (tope 20); vistos: un grupo sin nombre, hasta 9 productos. El precio es el del día del envío, en
  la divisa del usuario; la foto es la URL absoluta del bucket (no el `cid:` del correo). Sin productos no hay `groups`, y
  los avisos ya enviados siguen sin ellos. El push no cambia: solo copia `target`, `productSlug` y `orderId`.
  Helper compartido `ProductosDelAviso`; contrato en `docs/api/INTEGRATION.md`.

## [0.1.0-alpha.10] — 2026-12-20

- **Países donde está físicamente cada producto, para mostrar y filtrar.** Envío, aduana y precio NO cambian: todo sigue
  saliendo de China. Tabla `product_stock_country` (migración v213, índice por país creado `CONCURRENTLY`) y
  `ProductEntity.stockCountries`, cargado por lotes (`@BatchSize`) para no hacer una consulta por tarjeta.
- **Contrato.** `stockCountries: string[]` (ISO alfa-2, ordenado, nunca null) en el listado y la ficha, públicos y de
  admin. `GET /api/catalog/products?stockCountry=ES` (también con `q`, precio, certificación y promoción) y
  `GET /api/admin/catalog/products?stockCountry=ES`. `GET /api/catalog/stock-countries` devuelve `[{code,count}]` de
  lo visible (ACTIVE, imagen espejada, categorías visibles para la app), con caché de 60 s que se vacía al editar.
- **Asignación.** `PUT /api/admin/catalog/products/{id}` acepta `stockCountries` (null = no tocar, `[]` = quitar
  todos; código no ISO = 400). Carga masiva y exportación llevan el campo, así que viaja PRE→PRO por el bus.
- **Búsqueda.** El índice NO cambia de versión (sigue `products-v6`): subirla repuebla el índice entero (~40 min en PRE)
  y la búsqueda con texto sale vacía o a medias mientras tanto. El documento lleva `stockCountries` en `_source` sin
  mapearlo (`dynamic: false`). El filtro lo resuelve la BD, como el resto.

## [0.1.0-alpha.9] — 2026-12-20

- **El IOSS solo viaja en guías a la UE, en DDP y bajo la franquicia.** YunExpress y 4PX declaraban el número IOSS
  configurado en cualquier envío que no superase la franquicia, también a México o Colombia: el IOSS es la ventanilla
  única del IVA de la UE y fuera de ella no significa nada (México va DDP por la línea contratada, sin IOSS). Tampoco se
  declara en DDU, donde el IVA lo paga el destinatario. Una sola regla, `YunExpressFulfillmentService.declaraIoss`, para
  los dos transportistas. Hoy no cambia ninguna guía: `ioss-number` está vacío en PRE y PRO.
- **Prueba de punta a punta de las guías** (`GuiasDesdeElCheckoutIT`): compra real por HTTP → pedido pagado → emisión con
  el `YunExpressFulfillmentService` y el cliente HTTP reales contra un servidor local que captura el cuerpo. Comprueba en
  cinco casos (1 bulto con 150 € superados en bruto y no en neto, 2 bultos por peso, 2 por valor, mixto general + batería y
  México) que hay tantas guías como bultos cobrados, con su canal, el valor declarado neto, las partidas, el peso, la
  dirección con piso, el PID y el IVA de lo cobrado.

## [0.1.0-alpha.8] — 2026-12-19

- **Los 150 EUR se cuentan sobre lo que el comprador PAGA, descuento por la compra incluido** (petición del titular). El
  derecho fijo de la UE no se aplica a un bulto que supera la franquicia, y esa franquicia se medía sobre el precio de lista:
  diez relojes de 15,50 con 5 de subvención cada uno sumaban 155 brutos (> 150), la partida no se contaba, el arancel salía 0
  y se «devolvían» 50. Neto son 110: la aduana sí cobra los 5 y solo sobran 45. Con cupones pasaba igual.
  `ValorDeclaradoDelPedido.unidadesNetas` prorratea el descuento TOTAL (cupón o referido + descuento por la compra) entre las
  unidades con el mismo resto mayor de la declaración; así `Unit.valueCents`, `Bin.valueCents` y `DutyParcel.valueCents` son
  netos en cobro, aduana y emisión, y nadie vuelve a restar el descuento (el tope de valor declarado y la declaración reciben
  descuento 0). Lo declarado no cambia: neto + porte + derechos.
- **El cobro converge con el descuento real y nunca cobra un estado que no converge.** `computeConTope` vuelve a repartir y a
  contar partidas hasta que ni el reparto ni el descuento supuesto cambian; solo hay oscilación si se repite un estado de
  entrada completo (descuento, porte, arancel y bultos cotizados), de modo que un cambio de reparto con el mismo descuento sigue
  iterando y parte el bulto que llega al tope. Si oscila contra la franquicia (contar la partida sube el neto por encima de 150 y
  dejar de contarla lo baja) o no converge en 8 vueltas, el pedido se rechaza (`CUSTOMS_THRESHOLD_EXCEEDED`, «reduce el
  carrito», y `SHIPPING_NOT_AVAILABLE` respectivamente) en vez de guardar un descuento distinto del que se usó para repartir.
  Se corrige el comentario falso de que el derecho por partida «no depende del valor».
- **El contrato del transportista es por bulto, en neto y con todos los bultos.** `compute` comprueba cada bulto (máximos y
  mínimos, como la emisión) y el filtro previo de opciones mide cada bulto con el descuento ya conocido
  (`opcionesQueNoAdmitenElValorPorBulto`), en cobro, vista previa y recotización.
- **Desempate determinista al partir por tope de valor declarado:** a igual valor se mueve la unidad de menor `lineIndex` y luego
  la de menor clave, no la que deje el céntimo del prorrateo.
- **4PX declara en neto, por bulto y por línea**, con `valorDeclarado`/`lineasDeBulto` como YunExpress; se corrige que las
  líneas se indexaran con el `lineIndex` del artículo sobre las líneas ya fusionadas.
- **El aviso del umbral de las sugerencias del carrito** (`CartSuggestionService`) mide el neto: subtotal − descuento − descuento
  por la compra.

## [0.1.0-alpha.7] — 2026-12-19

- **El pedido mínimo se cumple sumando variantes** (decisión del titular): el carrito sincronizado ya no sube cada línea al
  MOQ (1 reloj dorado + 1 negro acababan en 2 + 2). El mínimo lo exige el alta del pedido sumando las variantes del producto.
- **Envío mixto: un carrito con mercancía con batería y sin ella ya tiene canal.** Dos bolsos + dos relojes con pila a España
  devolvían `SIN_CANAL_ADMISIBLE`: el bulto apilado medía 280×200×300 mm (2.100 g facturables a divisor 8000) y la tarifa guardada
  solo llega a 2.000 g, pero el reparto en bultos de 2 kg miraba solo el peso real. (1) **El reparto cuenta el peso volumétrico**
  (`Limits.volumetricDivisor`; la cotización usa `nexadrop.envio.divisor-volumetrico-por-bulto`, 8000; la aduana y la emisión, el
  divisor del canal). (2) **Reparto por clase** (`RepartoPorClase`): bultos generales y de batería por separado, general primero,
  orden estable. (3) **La cotización ofrece, además del envío junto, el dividido**: cada línea general combinada con la línea con
  batería más barata del mismo transportista (código compuesto `THPHR+THZXR`, `lineType` nuevo `MIXTA`), cada bulto con su guía y
  por la línea más barata que admite su mercancía. (4) **Nueva tabla `order_shipping_group`** (v212): el plan del pedido dividido.
  (5) El cobro (`CheckoutTotalsService`), la aduana y la emisión de guías (`YunExpressFulfillmentService`) cuentan los mismos
  bultos y usan el canal de cada clase; el plazo del pedido es el del bulto más lento. Un carrito sin mezcla no cambia. Ver
  `docs/envio-mixto.md`.
- **Revisión de seguridad del envío mixto.** 4PX reparte en la emisión con el mismo divisor volumétrico que la aduana y el cobro;
  un canal sin fila en `carrier_channel_limit` reparte con el mismo divisor con que se tarifa; si al recotizar desaparece la opción
  elegida el cobro falla cerrado (`SHIPPING_NOT_AVAILABLE`) en vez de caer a otra; la vista previa conserva la otra familia de
  opciones; `coincideConElCanal` mira el canal de la clase del bulto; y, por decisión del titular, un proveedor que cruza las dos
  clases con otro de mercancía general no ofrece la opción dividida (solo el envío junto).

## [0.1.0-alpha.6] — 2026-12-19

- **El comprador paga exactamente el arancel que cobra la aduana.** La subvención del arancel de cada producto
  (`duty_user_eur`) va dentro del precio de CADA unidad, pero la aduana de la UE cobra 5 EUR por partida y bulto. Con tres
  unidades iguales el comprador pagaba 15 EUR para un arancel de 5 y los 10 se quedaban como ganancia. Ahora lo que sobra
  tras pagar el arancel real se **descuenta del total antes del IVA** (el IVA baja con él) y se muestra como
  **«Descuento por tu compra»**, no como algo de aranceles (decisión del titular). También sobra entero cuando el destino no
  cobra arancel aquí: comprador de la UE que envía fuera, o transportista DDU. La subvención del envío no cambia.
- **La bolsa del arancel cuenta solo lo que de verdad va en los precios:** con el mismo país (el del comprador) y el mismo
  redondeo por unidad que `PricingService`. Un comprador de fuera de la UE que envía a la UE ya no recibe gratis un arancel
  que no pagó, y con muchas unidades no se pierden céntimos.
- **Lo declarado a YunExpress sigue siendo lo que paga el comprador sin impuestos:** el descuento por la compra va sumado al
  descuento del pedido, así que lo restan el total, el cobro, el reembolso, la factura, el reparto por tope y la declaración.
- **La ficha del pedido y la factura enseñan el arancel COBRADO**, no el íntegro: con el arancel cubierto por la subvención
  y el envío gratis salía «Envío −5,34 $ · Arancel 5,34 $» (el total era correcto). Los pedidos anteriores a la v210 lo
  deducen de lo guardado.
- **Nueva columna `customer_order.descuento_compra_cents`** (v211, nula en pedidos anteriores) para desglosarlo. La
  cotización publica `purchaseDiscountUsdCents` / `purchaseDiscountFormatted`; el pedido, `purchaseDiscount` /
  `purchaseDiscountFormatted` (y `discount` pasa a ser solo el de cupón o referido); la factura lo imprime en su línea, en
  los 8 idiomas.
## [0.1.0-alpha.5] — 2026-12-19

- **El valor declarado a YunExpress es lo que paga el comprador sin su propio impuesto.** YunExpress liquida el IVA de la UE
  (prepago V1) y el 33,5 % de México solo sobre el valor declarado, y se declaraba únicamente la mercancía a precio de lista:
  en el pedido NX-1796735158-7081 (botas a España) el comprador pagó IVA sobre 29,37 $ y YunExpress liquidó el 21 % de 7,95 $.
  Ahora, en la UE (V1) y en México, cada línea declara su mercancía neta de descuento más su parte del porte cobrado (por
  bulto, en proporción a su tarifa) y de los derechos cobrados (a partes iguales por partida arancelaria), con el unitario
  redondeado hacia arriba al céntimo. En el resto de países, la mercancía neta de descuento. `declared_value_cents` y
  `declaration_json` de cada guía reflejan lo transmitido. Ver `docs/valor-declarado.md`.
- **El bulto que con lo añadido llegaría al tope del transportista se parte** (UE: el menor de 150 EUR y 155 USD; México: 300 USD),
  nunca se bloquea la compra, y el checkout (y su vista previa) cobran el porte y los 5 EUR del bulto extra: checkout y emisión
  usan ya el mismo reparto, con peso y medidas reales (antes el checkout contaba con medidas a cero).
- **Nuevas columnas `customer_order.porte_cobrado_cents` y `arancel_cobrado_cents`** (v210, nulas en pedidos anteriores, que
  se derivan de `shipping_cents` y `customs_duty_cents`).

## [0.1.0-alpha.4] — 2026-12-19

- **El acuse del formulario de contacto ya no promete «24 a 48 horas»:** dice que respondemos **lo antes posible**, en los
  8 idiomas (correo y aviso del buzón). Decisión del titular.

**Norma de versiones desde el 19-dic-2026:** cada repositorio sube su versión solo cuando cambia.

## [0.1.0-alpha.3] — 2026-12-19

Sin cambios de comportamiento en el servidor: sube la versión para ir a la par con la web y la app (decisión del
titular, 19-dic-2026). La alpha.2 y la alpha.3 fueron solo de la web: elegir un color por su foto en la ficha y ofrecer
en las direcciones únicamente los países con envío (lista que ya da `GET /api/shipping/countries`).

## [0.1.0-alpha.1] — 2026-12-18

Primera versión alfa.

- **Un intento de compra, un pedido.** Volver de PayPal o Stripe, o recargar la página de pago, reutiliza el mismo pedido; un
  comprador tiene como mucho un pedido sin pagar (el nuevo sustituye al anterior).
- **Los pedidos sin pagar caducan a las 24 h**: se cancelan, se anulan sus pagos en curso y se devuelve el cupón. Un pedido
  cancelado nunca se cobra (409 `ORDER_NOT_PAYABLE`); si llega un cobro tardío, se reembolsa solo.
- **«Mis pedidos» solo enseña lo cobrado**, a todo el ancho de la página, con los filtros en una fila.
- **Sin «Descargar mis datos» en el perfil**: la copia de los datos se pide por correo a support@nx036.com.
- **Los correos llevan solo «NX036»** en la cabecera (sin «Moda y complementos»).
- **México cobra el 33,5 %** de impuestos (IVA + IGI), lo que adelanta el transportista en DDP.

**En este repositorio:** caducidad (`PedidosSinPagarScheduler`, `nexadrop.orders.unpaid-expiry`), sustitución y cerrojo del pedido,
reembolso del cobro tardío, `listAllMyOrders` para la exportación de datos, cabecera de correo sin `BrandTagline`, versión
`0.1.0-alpha.1` en el `pom.xml` con `build-info` (`/actuator/info` por el puerto de gestión).
