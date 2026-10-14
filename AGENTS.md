# Backend NX036 — guía de trabajo

Este fichero existe para las herramientas que no leen `CLAUDE.md` (Codex, Cursor, Copilot). **Las
normas no se duplican aquí**: están en [`CLAUDE.md`](CLAUDE.md), y dos copias de una norma divergen.

## Arranque

```bash
mvn test        # batería unitaria — ~4.300 pruebas, 2-3 min
mvn verify      # añade los *IT (Testcontainers) y genera la cobertura
```

No existe `./mvnw`: se usa el `mvn` del sistema.

## Lo imprescindible antes de tocar nada

- **Todo cambio lleva sus pruebas en el mismo trabajo**, y un fallo corregido lleva una que lo
  reproduzca en rojo primero.
- **Antes de commitear**: `mvn formatter:format impsort:sort` — son dos plugins y hacen falta los
  dos; `formatter` no toca los imports.
- **La documentación se actualiza en el mismo commit**, no en uno posterior.
- **El código muerto se borra** al pasar por él, comprobando antes que nadie lo usa.

El detalle de cada una, con el motivo y lo que costó aprenderlas, está en `CLAUDE.md` y en
`.claude/skills/backend/SKILL.md`.
