# messaging

Correo, avisos, push, soporte y chat.

- **Usa:** `common`, `currency`, `identity`.
- **Ofrece:** `EmailQueueService` y los avisos al usuario.
- **Pide a otros** (interfaces de `application/port`): `CatalogNames` (nombre de un producto o categoría) y `TicketOrders` (si un pedido es de quien abre el ticket).
- **Recursos:** plantillas de correo, iconos y las políticas que lee el chat.

Probarlo solo: `mvn test -pl messaging -am -Dtest='com.nx036.dropshipping.messaging.**' -Dsurefire.failIfNoSpecifiedTests=false`
