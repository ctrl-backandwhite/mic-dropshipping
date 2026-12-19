# Registro de cambios

Todas las versiones siguen [SemVer](https://semver.org/lang/es/). Hasta que el titular lo diga, se publican
versiones **alfa** (`0.1.0-alpha.N`): cada repositorio sube su `N` solo cuando cambia, se apunta aquí y se etiqueta en
git (`v0.1.0-alpha.N`). La versión oficial será la `1.0.0`.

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
