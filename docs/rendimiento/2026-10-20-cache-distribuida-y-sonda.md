# La caché distribuida llevaba quince meses apagada por UNA de sus doce cachés

20-oct-2026. Dos cambios de infraestructura que el informe de arquitectura daba por «encender una
variable» y no lo eran.

## 1. La caché distribuida

`RedisCacheConfig` existe desde hace más de un año y nunca se activó. El motivo estaba escrito en
el propio código:

> ⚠️ BUG CONOCIDO: este typing no round-trip-ea valores `Object/Map<String,Object>` (los hits de
> `/api/search`) — al leer, los escalares del Map no llevan `@class` → `InvalidTypeIdException`/500.
> Verificado bajo carga (2026-07-26).

Al mirarlo de cerca el problema es peor que el typing. `SearchHitDtoOut` es:

```java
@Value
public class SearchHitDtoOut {
    @JsonAnyGetter
    Map<String, Object> source;
}
```

`@JsonAnyGetter` **sin** `@JsonAnySetter`: al serializar, el mapa se aplana dentro del objeto padre,
y al leer no hay por dónde reconstruirlo. Ese DTO no se puede deserializar con NINGÚN serializador
JSON, se arregle el typing o no.

### Lo que se hizo

Repartir. Redis para las once cachés restantes, Caffeine para `search`:

```java
new CompositeCacheManager(redisCacheManager(cf), cacheDeBusquedaEnMemoria())
```

Dejar `search` en memoria no cuesta nada: su plazo es de **60 segundos**, así que lo peor que puede
pasar es que un pod sirva resultados de búsqueda un minuto más viejos que otro. El problema que la
caché distribuida viene a resolver —el admin cambia un precio en un pod y el otro sirve el viejo
cinco minutos— vive en `pricing`, `summary`, `pdp` y `product-list`, y esas sí entran.

### Dos detalles que no son evidentes

- **`disableCreateOnMissingCache()` es lo que hace posible el reparto.** Sin él, Redis crearía
  `search` al vuelo y se quedaría con ella antes de que Caffeine la viera.
- **Los gestores hijos NO son beans**, así que nadie les llama a `afterPropertiesSet()` y sus cachés
  iniciales no se materializan. Combinado con lo anterior, el resultado habría sido una aplicación
  **sin caché ninguna y sin fallar al arrancar**. Lo cazó una prueba, no la revisión.

El día que `SearchHitDtoOut` sepa deserializarse, se mueve al mapa de Redis y se borra el bean.

## 2. La sonda de disponibilidad sacaba de rotación a TODAS las réplicas

```yaml
readiness:
  include: db,redis,opensearch   # antes
  include: db                    # ahora
```

Ese grupo decide a quién manda peticiones el Service de Kubernetes. Con Redis y OpenSearch dentro,
la caída de cualquiera de los dos sacaba de rotación a **todas** las réplicas a la vez: 503 en la
tienda con la JVM y Postgres perfectamente sanos.

Y lo que lo hace absurdo es que los dos son **opcionales por diseño** —la búsqueda degrada a SQL y
la caché a Caffeine—. El código sabía seguir funcionando sin ellos; la sonda lo mataba antes de que
pudiera demostrarlo.

Siguen vigilados en `/actuator/health` y en sus métricas: lo que ya no hacen es tirar el servicio.

**El error se comete al revés de como se piensa.** Añadir una dependencia a `readiness` PARECE más
riguroso —«si Redis no está, no estamos listos»— y es precisamente lo que convierte una degradación
en una caída total. `SondaDeDisponibilidadTest` obliga a justificar la próxima.
