package com.nx036.dropshipping.infrastructure.cache;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CategoryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.HomeSectionsResponse;
import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.common.infrastructure.cache.CacheNames;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.transaction.TransactionAwareCacheDecorator;
import org.springframework.data.redis.cache.RedisCache;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.RedisSerializationContext;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;

/**
 * Todo lo que se guarda en Redis tiene que saber VOLVER.
 *
 * <p>QUÉ SE ROMPIÓ, el 20-oct-2026 y en producción-de-mentira. La caché distribuida llevaba quince
 * meses apagada con un aviso en el código que decía que {@code /api/search} daba 500 al leer de
 * Redis. Tomé esa frase como el ALCANCE del problema: saqué {@code search} a Caffeine, lo desplegué
 * en preproducción y el escaparate empezó a devolver 500 en {@code /api/catalog/categories} y
 * {@code /api/catalog/home/sections}.
 *
 * <p>El aviso nombraba el síntoma que alguien había visto, no todos los tipos afectados. Y no había
 * forma de saberlo sin probarlo, porque <b>no existía una sola prueba que escribiera y volviera a
 * leer</b>: las que había comprobaban los plazos de caducidad y el prefijo de las claves, que es
 * justo lo que no se rompe.
 *
 * <p>Esta recorre los tipos que de verdad se cachean y hace el viaje de ida y vuelta con el
 * serializador REAL, el mismo que monta {@link RedisCacheConfig}. Es barata —no habla con ningún
 * Redis, solo serializa y deserializa— y es la que faltaba.
 *
 * <p>La regla, para quien añada un {@code @Cacheable}: <b>si su tipo de retorno no está aquí, no
 * está probado</b>.
 */
class CachedValuesComeBackFromRedisTest {

    private final RedisCacheManager manager = managerReal();

    private RedisCacheManager managerReal() {
        RedisCacheManager m = (RedisCacheManager) new RedisCacheConfig()
                .redisCacheManager(mock(RedisConnectionFactory.class));
        m.afterPropertiesSet();
        return m;
    }

    /** Ida y vuelta por el serializador DE ESA CACHÉ, que es lo que usaría Redis. */
    @SuppressWarnings("unchecked")
    private Object roundTrip(String cache, Object value) {
        Cache c = manager.getCache(cache);
        assertThat(c).as("la caché %s no está declarada en RedisCacheConfig", cache).isNotNull();
        Cache target = c instanceof TransactionAwareCacheDecorator d ? d.getTargetCache() : c;
        RedisSerializationContext.SerializationPair<Object> pair = (RedisSerializationContext.SerializationPair<Object>) ((RedisCache) target)
                .getCacheConfiguration().getValueSerializationPair();
        return pair.read(pair.write(value));
    }

    @Test
    @DisplayName("una lista de categorías vuelve igual — /api/catalog/categories")
    void categoryListComesBack() {
        List<CategoryView> original = List
                .of(new CategoryView(UUID.randomUUID(), "moda-muj", "Mujer", "女装", null, 1, "icono", 42, List.of()));

        assertThatCode(() -> roundTrip(CacheNames.CACHE_CATEGORY_TREE, original)).doesNotThrowAnyException();
        assertThat(roundTrip(CacheNames.CACHE_CATEGORY_TREE, original)).isEqualTo(original);
        assertThat(roundTrip(CacheNames.CACHE_CATEGORIES_FLAT, original)).isEqualTo(original);
    }

    @Test
    @DisplayName("las secciones de la portada vuelven igual — /api/catalog/home/sections")
    void homePageSectionsComeBack() {
        HomeSectionsResponse original = new HomeSectionsResponse(List.of(), List.of(), 1234L);

        assertThatCode(() -> roundTrip(CacheNames.CACHE_HOME_SECTIONS, original)).doesNotThrowAnyException();
        assertThat(roundTrip(CacheNames.CACHE_HOME_SECTIONS, original)).isEqualTo(original);
    }

    @Test
    @DisplayName("el recuento de países vuelve igual — /api/catalog/stock-countries")
    void countryCountComesBack() {
        List<com.nx036.dropshipping.catalog.api.dto.CatalogDtos.StockCountryView> original = List.of(
                new com.nx036.dropshipping.catalog.api.dto.CatalogDtos.StockCountryView("CN", 120L),
                new com.nx036.dropshipping.catalog.api.dto.CatalogDtos.StockCountryView("ES", 12L));

        assertThatCode(() -> roundTrip(CacheNames.CACHE_STOCK_COUNTRIES, original)).doesNotThrowAnyException();
        assertThat(roundTrip(CacheNames.CACHE_STOCK_COUNTRIES, original)).isEqualTo(original);
    }

    @Test
    @DisplayName("una página de resultados vuelve igual")
    void aPageComesBack() {
        PageResponse<ProductSummaryView> original = new PageResponse<>(List.of(), 0, 12, 0L, 0);

        assertThatCode(() -> roundTrip(CacheNames.CACHE_PRODUCT_LIST, original)).doesNotThrowAnyException();
        assertThat(roundTrip(CacheNames.CACHE_PRODUCT_LIST, original)).isEqualTo(original);
    }

    @Test
    @DisplayName("una lista de textos vuelve igual — los avisos de seguridad de la UE")
    void aListOfTextsComesBack() {
        List<String> original = List.of("No apto para menores de 3 años", "Contiene piezas pequeñas");

        assertThatCode(() -> roundTrip(CacheNames.CACHE_EU_WARNINGS, original)).doesNotThrowAnyException();
        assertThat(roundTrip(CacheNames.CACHE_EU_WARNINGS, original)).isEqualTo(original);
    }
}
