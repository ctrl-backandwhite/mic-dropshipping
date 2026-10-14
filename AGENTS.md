# Backend NX036

Microservicio único de Spring Boot con Maven: catálogo, precios, pedidos, aduana y envíos de la
plataforma NX036.

**Las normas de este repositorio están en [`CLAUDE.md`](CLAUDE.md), y no se repiten aquí**: dos
copias de una norma divergen, y entonces no hay ninguna fiable. Léelo antes de tocar código.

| Qué necesitas | Dónde está |
|---|---|
| Arrancar, construir, probar | [`README.md`](README.md) |
| Qué hay dónde: capas, integraciones, con qué habla | [`docs/ARQUITECTURA.md`](docs/ARQUITECTURA.md) |
| Las normas (pruebas, código muerto, estilo, documentación) | [`CLAUDE.md`](CLAUDE.md) |
| Contrato de la API | [`docs/api/INTEGRATION.md`](docs/api/INTEGRATION.md) |
| Desplegar y comprobar que se desplegó | [`docs/DESPLIEGUE.md`](docs/DESPLIEGUE.md) |
| Cómo se forma un precio (modelo de negocio) | [`.claude/rules/precio-y-margen.md`](.claude/rules/precio-y-margen.md) |
| Catálogo: alta masiva, imágenes, traducciones | [`.claude/rules/catalogo.md`](.claude/rules/catalogo.md) |
| Migraciones | [`.claude/rules/migraciones.md`](.claude/rules/migraciones.md) |
| Trampas al trabajar aquí | [`.claude/skills/backend/SKILL.md`](.claude/skills/backend/SKILL.md) |

Las tres reglas que más tiempo ahorran, si solo vas a leer una cosa: el margen grava el **desembolso
completo** al proveedor y va por el **país de registro** del comprador; el alta masiva **borra lo que
no mandas**; y el **stock no se agota**, porque es dropshipping.
