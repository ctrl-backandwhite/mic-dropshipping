# identity

Usuarios, acceso (contraseña, Google, segundo factor), sesión, direcciones, captcha y límite de peticiones.

- **Usa:** `common`, `currency`.
- **Ofrece:** `UserEntity`, `UserRepository` y la configuración de seguridad.
- **Pide a otros** (interfaces de `application/port`): `AccountMailer` (correos de la cuenta) y `PersonalDataExport` (copia de los datos).

Probarlo solo: `mvn test -pl identity -am -Dtest='com.nx036.dropshipping.identity.**' -Dsurefire.failIfNoSpecifiedTests=false`
