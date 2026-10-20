package com.nexaplatform.dropshipping.infrastructure.cache;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.transaction.TransactionAwareCacheDecorator;
import org.springframework.data.redis.cache.RedisCache;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import java.time.Duration;

import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_CATEGORIES_FLAT;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_CATEGORY_TREE;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_CURRENCY_RATES;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_PRODUCT_DETAIL;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_PRODUCT_LIST;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_PRODUCT_SUMMARY;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_SEARCH;
import static com.nexaplatform.dropshipping.infrastructure.cache.CacheConfig.CACHE_SUPPLIERS_FLAT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Caché distribuida en Redis (solo con {@code nexadrop.cache.distributed=true}).
 *
 * <p>Lo que se fija aquí son los plazos de caducidad por caché: en dropshipping el precio y el stock
 * cambian a menudo, así que un TTL largo en el listado se traduce en enseñar precios viejos. Y el
 * prefijo de clave aísla esta aplicación de cualquier otra que comparta el mismo Redis: sin él, dos
 * despliegues se pisarían las entradas.
 *
 * <p>Y el reparto: `search` NO va a Redis, se queda en Caffeine. Su DTO no sabe deserializarse, y
 * por culpa de esa única caché la distribuida llevaba quince meses apagada ENTERA.
 */
class Cov04RedisCacheConfigTest {

    private RedisCacheManager manager;

    @BeforeEach
    void setUp() {
        RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
        manager = (RedisCacheManager) new RedisCacheConfig().redisCacheManager(factory);
        // Los cachés iniciales se materializan al inicializar el manager (en la app lo hace el contenedor).
        manager.afterPropertiesSet();
    }

    /** Configuración efectiva de una caché, desenvolviendo el decorador transaccional. */
    private RedisCacheConfiguration config(String cacheName) {
        Cache cache = manager.getCache(cacheName);
        assertThat(cache).as("caché %s", cacheName).isNotNull();
        Cache target = cache instanceof TransactionAwareCacheDecorator decorator ? decorator.getTargetCache() : cache;
        return ((RedisCache) target).getCacheConfiguration();
    }

    private Duration ttl(String cacheName) {
        return config(cacheName).getTtlFunction().getTimeToLive("clave", "valor");
    }

    @Test
    void losDatosQueCambianConElPrecioCaducanEnUnMinuto() {
        // El listado lleva precio y stock: más de un minuto de retraso ya es enseñar otra cosa.
        assertThat(ttl(CACHE_PRODUCT_LIST)).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void laFichaYElResumenDeProductoAguantanMasQueElListado() {
        assertThat(ttl(CACHE_PRODUCT_DETAIL)).isEqualTo(Duration.ofMinutes(5));
        assertThat(ttl(CACHE_PRODUCT_SUMMARY)).isEqualTo(Duration.ofMinutes(2));
    }

    @Test
    void loQueCasiNuncaCambiaSeGuardaMuchoMasTiempo() {
        assertThat(ttl(CACHE_CATEGORY_TREE)).isEqualTo(Duration.ofMinutes(15));
        assertThat(ttl(CACHE_CATEGORIES_FLAT)).isEqualTo(Duration.ofMinutes(15));
        assertThat(ttl(CACHE_SUPPLIERS_FLAT)).isEqualTo(Duration.ofMinutes(30));
        assertThat(ttl(CACHE_CURRENCY_RATES)).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void redisNoSeInventaUnaCacheQueNadieDeclaro() {
        // Antes la creaba al vuelo con el plazo por defecto. Ya no, y es lo que hace posible repartir:
        // si Redis se quedara con cualquier nombre, se quedaría también con `search` antes de que
        // Caffeine la viera, y volveríamos al 500 de /api/search que tuvo la caché apagada 15 meses.
        assertThat(manager.getCache("cache-nueva")).isNull();
    }

    @Test
    void laBusquedaNoVaARedis() {
        // `SearchHitDtoOut` lleva un Map<String,Object> con @JsonAnyGetter y sin @JsonAnySetter: se
        // serializa y NO se puede volver a leer. El motivo largo, en RedisCacheConfig#cacheManager.
        assertThat(manager.getCache(CACHE_SEARCH)).isNull();
    }

    @Test
    void laBusquedaSeQuedaEnMemoriaYElRestoVaARedis() {
        CacheManager compuesto = new RedisCacheConfig().cacheManager(mock(RedisConnectionFactory.class));

        Cache busqueda = compuesto.getCache(CACHE_SEARCH);
        Cache listado = compuesto.getCache(CACHE_PRODUCT_LIST);

        assertThat(busqueda).as("la búsqueda").isInstanceOf(CaffeineCache.class);
        assertThat(listado).as("el listado").isNotInstanceOf(CaffeineCache.class);
    }

    @Test
    void unaCacheQueNadieDeclaroFallaEnVezDeDejarDeCachearEnSilencio() {
        // `setFallbackToNoOpCache(false)` → null, que es un fallo visible. Con un NoOpCache, un error
        // de escritura en el nombre dejaría ese método sin caché y nadie se enteraría.
        CacheManager compuesto = new RedisCacheConfig().cacheManager(mock(RedisConnectionFactory.class));

        assertThat(compuesto.getCache("nombre-mal-escrito")).isNull();
    }

    @Test
    void lasClavesVanPrefijadasParaNoPisarOtraAplicacionDelMismoRedis() {
        assertThat(config(CACHE_PRODUCT_LIST).getKeyPrefixFor(CACHE_PRODUCT_LIST))
                .isEqualTo("nx036:cache:product-list:");
    }

    @Test
    void nuncaSeCacheaUnNulo() {
        // Un null cacheado deja el producto invisible en el escaparate hasta que caduque la entrada.
        assertThat(config(CACHE_PRODUCT_DETAIL).getAllowCacheNullValues()).isFalse();
    }

    @Test
    void loQueSeCacheaDentroDeUnaTransaccionSoloSeEscribeSiLaTransaccionConfirma() {
        // Sin esto, una escritura que luego se deshace dejaría el dato revertido cacheado para todos.
        assertThat(manager.getCache(CACHE_PRODUCT_DETAIL)).isInstanceOf(TransactionAwareCacheDecorator.class);
    }

    @Test
    void estanDeclaradasTodasLasCachesQueUsaLaAplicacion() {
        assertThat(manager.getCacheNames()).contains(CACHE_PRODUCT_DETAIL, CACHE_PRODUCT_SUMMARY, CACHE_PRODUCT_LIST,
                CACHE_CATEGORY_TREE, CACHE_CATEGORIES_FLAT, CACHE_SUPPLIERS_FLAT, CACHE_CURRENCY_RATES);

        // Y la que falta aquí va por el otro lado del compuesto.
        assertThat(new RedisCacheConfig().cacheManager(mock(RedisConnectionFactory.class)).getCacheNames())
                .contains(CACHE_SEARCH);
    }
}
