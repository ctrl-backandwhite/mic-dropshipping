---
description: Qué cambia de verdad cuando se toca la API — contrato, documentación e idiomas
globs: ["src/main/java/com/nexaplatform/dropshipping/api/**"]
---

# API

Lo que hay aquí es **contrato**: lo consumen el escaparate, el panel, la app móvil y los socios. Un
cambio de nombre no es un refactor, es una rotura para quien ya integró.

- **Una ruta, un campo o una cabecera que cambie → `docs/api/INTEGRATION.md`, en el MISMO commit.**
  Si van separados, el segundo no llega. Pasó: el contrato documentaba un campo de pago que no
  existe en el código, y quien integrara siguiéndolo no encontraba nada.
- **Los mensajes de error se traducen a los ocho idiomas** desde `ErrorCode`, que es la única fuente
  de verdad. Añadir un error es añadir una constante con sus ocho traducciones.
- **Un filtro nuevo se prueba contra datos reales antes de darlo por bueno.** El filtro de «envío
  gratis» filtraba por una marca que estaba a falso en TODO el catálogo: devolvía cero siempre y en
  pantalla era indistinguible de un filtro legítimo sin resultados.
- **El parámetro ausente y el parámetro en `false` no son lo mismo**: `null` significa «no filtres»
  y `false` significa «filtra por los que no». Las pruebas comprueban los dos.
