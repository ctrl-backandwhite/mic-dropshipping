# common

Lo que usan todos: errores y sus textos, idiomas, entidades base, bandeja de eventos, cifrado, almacenamiento y filtros de seguridad generales.

- **Usa:** ningún otro módulo.
- **Ofrece:** `BaseException` y sus tipos, `MessageCode`, `CacheNames`, `ObjectStorageService`, `EmailNote`.
- **Pide a otros** (interfaces de `application/port`): nada.
- **Entra aquí** solo lo que usan varios módulos y no pertenece a ningún dominio.

Probarlo solo: `mvn test -pl common -am -Dtest='com.nx036.dropshipping.common.**' -Dsurefire.failIfNoSpecifiedTests=false`
