---
description: Qué cambia de verdad cuando se toca la API — contrato, documentación e idiomas
globs: ["**/src/main/java/**/api/**"]
---

# API

Lo que hay aquí es **contrato**: lo consumen el escaparate, el panel, la app móvil y los socios. Un
cambio de nombre no es un refactor, es una rotura para quien ya integró.

- **Una ruta, un campo o una cabecera que cambie → `docs/api/INTEGRATION.md`, en el MISMO commit.**
  Si van separados, el segundo no llega. Pasó: el contrato documentaba un campo de pago que no
  existe en el código, y quien integrara siguiéndolo no encontraba nada.
- **Ningún mensaje en duro.** Todo texto que lea una persona vive en un enum que implementa `MessageCode`, con sus 8
  traducciones: `ErrorCode` si el código se publica con nombre propio en la API, y si no, el del módulo
  (`OrderErrorCode`, `CouponMessage`…), que conserva el código de su familia (BR001, ENF001…). Añadir un mensaje es añadir una
  constante; los datos van como `{0}`, `{1}`: `new BusinessException(OrderErrorCode.X, dato)`. Lo que solo ayuda a diagnosticar
  va en `.because("…")`: al registro, nunca a la respuesta. En una validación, `message = "NOMBRE_DE_ValidationMessage"`.
  Lo vigilan `HardcodedMessageTest` y `EightLanguageTextsTest`. En una prueba se comprueba el código, no el texto.
- **Todo texto que ve una persona va en los ocho idiomas y en el idioma de SU DESTINATARIO**, no en el de
  quien dispara el envío (un cron, un admin, un webhook). Los textos viven en enums con 8 traducciones
  (`ServiceNoticeLabel`, `OrderEmailLabel`…) y se piden con `Idiomas.corto(user.getLanguage())`. Nunca un
  literal en español dentro de un servicio ni de una plantilla. `EightLanguageTextsTest` lo vigila: huecos,
  variables, signos del chino, pt-PT de usted, alemán de tú.
- **Un filtro nuevo se prueba contra datos reales antes de darlo por bueno.** El filtro de «envío
  gratis» filtraba por una marca que estaba a falso en TODO el catálogo: devolvía cero siempre y en
  pantalla era indistinguible de un filtro legítimo sin resultados.
- **El parámetro ausente y el parámetro en `false` no son lo mismo**: `null` significa «no filtres»
  y `false` significa «filtra por los que no». Las pruebas comprueban los dos.
