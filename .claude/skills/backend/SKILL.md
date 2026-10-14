---
name: backend
description: Trabajo en el backend NX036 (Spring Boot, Maven, un solo módulo). Cubre cómo se lanzan las pruebas unitarias y las de integración con Testcontainers, el formateo obligatorio en dos pasos, el umbral de cobertura y las trampas medidas que cuestan tiempo. Actívalo ante peticiones sobre el backend, la API, una entidad, una migración, un repositorio o un endpoint.
---

# Backend NX036

Las NORMAS están en `CLAUDE.md` y las reglas de cada área en `.claude/rules/`. Esto es lo
PROCEDIMENTAL y lo que **no está en ningún otro sitio**: qué comando se lanza, y qué falla de forma
que no apunta a su causa.

## Comandos

Los de uso diario (`mvn test`, `mvn verify`, el formateo) están en `README.md` y **no se repiten
aquí**. Lo que allí no está:

```bash
# Un IT suelto. El README avisa de que los *IT no corren con -Dtest=, pero no da la forma de
# lanzar uno solo sin esperar a la batería entera:
mvn verify -Dit.test=MiClaseIT -Dtest=ZZZSinTests -Dsurefire.failIfNoSpecifiedTests=false
```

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
