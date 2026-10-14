---
name: backend
description: Trabajo en el backend NX036 (Spring Boot, Maven, un solo módulo). Cubre cómo se lanzan las pruebas unitarias y las de integración con Testcontainers, el formateo obligatorio en dos pasos, el umbral de cobertura y las trampas medidas que cuestan tiempo. Actívalo ante peticiones sobre el backend, la API, una entidad, una migración, un repositorio o un endpoint.
---

# Backend NX036

Las NORMAS (pruebas obligatorias, código muerto, documentación en el mismo commit) están en
`CLAUDE.md`, que se carga solo. Esto es lo PROCEDIMENTAL: qué comando se lanza, y qué falla de forma
que no apunta a su causa.

## Comandos

```bash
mvn test                              # unitarias (surefire) — ~4.300 pruebas, 2-3 min
mvn verify                            # añade los *IT (failsafe, Testcontainers) y genera JaCoCo
mvn formatter:format impsort:sort     # formatea Y ordena imports
mvn formatter:validate impsort:check  # comprueba sin tocar
```

**No existe `./mvnw`**: se usa el `mvn` del sistema.

**Son DOS plugins de formato y hacen falta los dos.** `formatter` recoloca código pero no toca los
imports, así que un import huérfano sobrevive a cualquier pasada por muchas veces que se repita; de
eso se encarga `impsort`. Ejecutar solo el primero deja el trabajo a medias.

**Un IT suelto** — los `*IT` NO corren con `-Dtest=`:

```bash
mvn verify -Dit.test=MiClaseIT -Dtest=ZZZSinTests -Dsurefire.failIfNoSpecifiedTests=false
```

## Antes de dar un cambio por terminado

- La cobertura de código nuevo **no baja del 80 %** (quality gate sobre código nuevo).
- Un fallo corregido lleva su prueba **en rojo primero**: escrita después del arreglo pasa a la
  primera y no demuestra nada.
- Los casos no evidentes llevan un comentario de **qué se rompería en producción** si esa prueba
  fallara. Varias pruebas de este repositorio documentan así averías que costaron dinero.

## Trampas medidas

- **Un `@Value` cuya propiedad no está declarada aborta el arranque**, a propósito. Los secretos
  llevan el prefijo `nexadrop`; sin él, el arranque falla en vez de inyectar nulo.
- **No compartir un solo Postgres entre contextos de Spring.** Se probó el 19-ago-2026 y deja 23 ITs
  en rojo: `BaseIntegration` vacía las tablas y se lleva los datos que siembran las migraciones, y
  los JWK cifrados con la clave maestra de otro contexto no se pueden descifrar. La vía, si se
  retoma, es un esquema por contexto dentro del mismo contenedor.
- **No paralelizar surefire.** Medido: `forkCount=1` 2:37, `forkCount=4` 3:33, `1C` 3:28. Con 388
  clases pequeñas, arrancar cada JVM cuesta más de lo que se gana. Y por hilos está descartado: 5
  clases usan `mockStatic` y 16 manipulan estáticos de contexto.
- **Un listener de Kafka que falla no avisa**: el consumidor se traga la excepción y el evento se
  pierde sin rastro en el registro.
- **Los enums con `progress()` se guardan por NOMBRE**, no por lo que devuelve el método.
- **Un `ADD COLUMN` instantáneo puede congelar la tienda**: el `ALTER TABLE` pide un cerrojo
  exclusivo y se pone a la cola detrás de la consulta más lenta, bloqueando a todas las siguientes.
- **Una clave repetida en `application*.yml` no da error**: Spring se queda con la última.

## Antes de tocar la búsqueda

Compara **primero** el recuento del índice contra el de la base. Un índice incompleto no da ningún
error —el listado va por SQL y sí enseña lo que falta en el índice— y el síntoma que llega es «el
buscador no funciona». El arranque lo avisa desde el 12-oct-2026 y lo repara solo, pero un despliegue
corta la repoblación por donde vaya.

Los campos del índice van en camelCase (`titleEs`, `titleEn`), no `title_es`: con el nombre
equivocado salen cero resultados y parece que el índice está vacío cuando está bien.
