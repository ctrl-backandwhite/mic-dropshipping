package com.nexaplatform.dropshipping.infrastructure.cache;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.cache.support.CompositeCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.*;

/**
 * Cache distribuido en Redis. Se activa SOLO cuando {@code nexadrop.cache.distributed=true}
 * (env {@code CACHE_DISTRIBUTED=true}), independiente del nombre del perfil — así prod lo enciende
 * sin acoplar el cache al nombre del entorno. Si está en false (default), se usa el Caffeine L1 de
 * {@link CacheConfig}. Pensado para cuando hay más de una instancia detrás del LB y la coherencia de
 * cache tiene que estar fuera del proceso.
 * <p>
 * El TTL es agresivo por defecto (60 s para listings, 5 min para PDP) porque
 * en dropshipping los datos cambian rápido pero son razonables consistir
 * eventualmente — el CDN delante absorbe el grueso del tráfico, así que el
 * Redis solo ve el "long tail" de cache misses.
 */
@Configuration
@ConditionalOnProperty(prefix = "nexadrop.cache", name = "distributed", havingValue = "true")
public class RedisCacheConfig {

    /**
     * El cache manager que ve la aplicación: Redis para casi todo, Caffeine SOLO para `search`.
     *
     * <p>POR QUÉ NO TODO EN REDIS. {@code SearchHitDtoOut} lleva un {@code Map<String,Object>}
     * anotado con {@code @JsonAnyGetter} y SIN {@code @JsonAnySetter}: al serializar, el mapa se
     * aplana dentro del objeto padre, y al leer no hay por dónde reconstruirlo. No es un problema
     * del typing —que también lo hay, los escalares del mapa no llevan {@code @class}—: ese DTO no
     * se puede deserializar con NINGÚN serializador JSON. Verificado bajo carga el 26-jul-2026 con
     * {@code InvalidTypeIdException} y 500 en {@code /api/search}, y por eso la caché distribuida
     * llevaba quince meses apagada entera por culpa de UNA de sus doce cachés.
     *
     * <p>Dejarla en memoria no cuesta nada: su TTL es de 60 segundos, así que lo que un pod puede
     * servir de más viejo que otro es un minuto de resultados de búsqueda. El problema que la caché
     * distribuida viene a resolver —el admin cambia un precio en un pod y el otro sirve el viejo
     * cinco minutos— vive en `pricing`, `summary`, `product-detail` y `product-list`, y esas sí
     * entran.
     *
     * <p>El día que {@code SearchHitDtoOut} sepa deserializarse, basta con moverla al mapa de
     * arriba y borrar este bean.
     */
    @Bean
    @Primary
    CacheManager cacheManager(RedisConnectionFactory cf) {
        CompositeCacheManager compuesto = new CompositeCacheManager(redisCacheManager(cf), cacheDeBusquedaEnMemoria());
        // Sin red de seguridad: si aparece una caché que nadie declaró, queremos el fallo, no un
        // NoOpCache que la deja sin cachear en silencio.
        compuesto.setFallbackToNoOpCache(false);
        compuesto.afterPropertiesSet();
        return compuesto;
    }

    /** `search` se queda dentro de la JVM. El motivo, en {@link #cacheManager}. */
    CacheManager cacheDeBusquedaEnMemoria() {
        CaffeineCacheManager mgr = new CaffeineCacheManager(CACHE_SEARCH);
        mgr.setCaffeine(Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(60, TimeUnit.SECONDS).recordStats());
        mgr.setAllowNullValues(false);
        return mgr;
    }

    CacheManager redisCacheManager(RedisConnectionFactory cf) {
        // Default 5 min TTL; overrides por cache abajo.
        RedisCacheConfiguration defaults = baseConfig(Duration.ofMinutes(5));

        // product-list con TTL corto (60 s): tolera menos staleness que el árbol de categorías por el
        // precio/stock. Se invalida además al mutar productos. Map.ofEntries (más de 10 entradas).
        Map<String, RedisCacheConfiguration> perCache = Map.ofEntries(
                Map.entry(CACHE_PRODUCT_DETAIL, baseConfig(Duration.ofMinutes(5))),
                Map.entry(CACHE_PRODUCT_SUMMARY, baseConfig(Duration.ofMinutes(2))),
                Map.entry(CACHE_PRODUCT_LIST, baseConfig(Duration.ofSeconds(60))),
                Map.entry(CACHE_CATEGORY_TREE, baseConfig(Duration.ofMinutes(15))),
                Map.entry(CACHE_CATEGORIES_FLAT, baseConfig(Duration.ofMinutes(15))),
                Map.entry(CACHE_SUPPLIERS_FLAT, baseConfig(Duration.ofMinutes(30))),
                Map.entry(CACHE_PRICING_AMOUNT, baseConfig(Duration.ofMinutes(5))),
                Map.entry(CACHE_CURRENCY_RATES, baseConfig(Duration.ofMinutes(10))),
                Map.entry(CACHE_PRODUCT_SPECS, baseConfig(Duration.ofMinutes(15))),
                Map.entry(CACHE_PRODUCT_ATTRS, baseConfig(Duration.ofMinutes(15))),
                Map.entry(CACHE_EU_COMPLIANCE, baseConfig(Duration.ofMinutes(15))),
                // La regla aduanera cambia casi nunca y la pregunta el precio de cada producto.
                Map.entry(CACHE_CUSTOMS_RULE, baseConfig(Duration.ofMinutes(30))));

        // `disableCreateOnMissingCache` es lo que hace que el compuesto funcione: sin él, Redis
        // crearía `search` al vuelo y se quedaría con ella antes de que Caffeine la viera.
        RedisCacheManager manager = RedisCacheManager.builder(cf).cacheDefaults(defaults)
                .withInitialCacheConfigurations(perCache).disableCreateOnMissingCache().transactionAware().build();

        // Hay que inicializarlo A MANO. Antes era un `@Bean` y de esto se encargaba el contenedor;
        // ahora lo construye `cacheManager`, así que nadie le llama a `afterPropertiesSet` y sus
        // cachés iniciales no se materializan. Combinado con `disableCreateOnMissingCache`, el
        // resultado sería un `getCache` devolviendo null para TODO y la aplicación sin caché: el
        // compuesto no fallaría al arrancar, simplemente no cachearía nada. Lo cazó una prueba.
        manager.afterPropertiesSet();
        return manager;
    }

    private RedisCacheConfiguration baseConfig(Duration ttl) {
        ObjectMapper mapper = redisObjectMapper();
        JacksonJsonRedisSerializer<Object> valueSerializer = new JacksonJsonRedisSerializer<>(mapper, Object.class);
        return RedisCacheConfiguration.defaultCacheConfig().entryTtl(ttl).disableCachingNullValues()
                .computePrefixWith(name -> "nx036:cache:" + name + ":")
                .serializeKeysWith(
                        RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(valueSerializer));
    }

    /**
     * ObjectMapper preparado para preservar tipos al deserializar JSON desde Redis. Es el de Jackson 3
     * ({@code tools.jackson}): el serializador Jackson 2 de Spring Data Redis está marcado para
     * eliminación y el soporte de {@code java.time} ya viene integrado, así que sobra registrar módulo.
     */
    private ObjectMapper redisObjectMapper() {
        // Default-typing controlado: imprescindible para deserializar polimórficos
        // sin abrir el vector de gadget chains.
        // ⚠️ BUG CONOCIDO (caché distribuida Redis DESACTIVADA por defecto): este typing no round-trip-ea
        // valores Object/Map<String,Object> (los hits de /api/search) — al leer, los escalares del Map no
        // llevan @class → InvalidTypeIdException/500. Verificado bajo carga (2026-07-26). NO activar
        // nexadrop.cache.distributed=true hasta arreglar el serializador (p.ej. serializador por-tipo por
        // caché, o excluir del typing el campo source del hit). El Caffeine L1 (default) NO tiene este
        // problema porque guarda el objeto en memoria sin serializar a JSON.
        return JsonMapper.builder().disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
                .changeDefaultVisibility(vc -> vc.withVisibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.ANY))
                // SEGURIDAD: el validador NO puede permitir Object.class (aceptaría cualquier @class → cadena
                // de gadgets en deserialización). Se restringe a los tipos propios de la app y a los
                // contenedores/valores estándar de la JDK que aparecen en los DTO cacheados. Cualquier otro
                // tipo (los gadgets viven en otros paquetes) se rechaza.
                .activateDefaultTyping(BasicPolymorphicTypeValidator.builder()
                        .allowIfSubType("com.nexaplatform.dropshipping.").allowIfSubType("java.util.")
                        .allowIfSubType("java.lang.").allowIfSubType("java.time.").allowIfSubType("java.math.").build(),
                        DefaultTyping.NON_FINAL)
                .build();
    }
}
