---
description: Trampas de las migraciones de Liquibase, que se pagan en producción y no en la prueba
globs: ["**/src/main/resources/db/**"]
---

# Migraciones

Una migración se ejecuta **una vez y en caliente**, sobre una base con datos y con la tienda
abierta. Lo que aquí se escribe mal no lo caza ninguna prueba: el entorno de pruebas parte de una
base vacía y sin tráfico.

- **Un `ADD COLUMN` instantáneo puede congelar la tienda.** El `ALTER TABLE` pide un cerrojo
  exclusivo, y si hay una consulta larga en curso se pone a la cola detrás — y todas las que lleguen
  después se encolan detrás de él. La columna tarda milisegundos; la espera, minutos.
- **Una columna `NOT NULL DEFAULT 0` no protege de un nulo explícito.** El valor por defecto solo
  actúa cuando la columna no se menciona; un `INSERT` que la nombra con `NULL` falla igual.
- **Nunca `ALTER DATABASE` con el nombre escrito a mano.** El nombre cambia entre entornos y la
  migración revienta en el que no coincide.
- **Añadir un valor a un enum de la aplicación no basta**: si la columna lo guarda por nombre, el
  nombre es el contrato. Renombrar una constante rompe las filas ya escritas.

Antes de dar una migración por buena, comprueba que se puede aplicar **dos veces** sin romper (o que
Liquibase lo impide con su `changeset` id) y que no deja la tabla bloqueada más de lo imprescindible.
