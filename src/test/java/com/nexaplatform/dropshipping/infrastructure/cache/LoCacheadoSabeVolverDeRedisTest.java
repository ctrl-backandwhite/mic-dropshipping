package com.nexaplatform.dropshipping.infrastructure.cache;

import com.nexaplatform.dropshipping.api.dto.CatalogDtos.ProductSummaryView;
import com.nexaplatform.dropshipping.api.dto.PageResponse;
import com.nexaplatform.dropshipping.api.dto.StorefrontViews.CategoryView;
import com.nexaplatform.dropshipping.api.dto.StorefrontViews.HomeSectionsResponse;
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
class LoCacheadoSabeVolverDeRedisTest {

    private final RedisCacheManager manager = managerReal();

    private RedisCacheManager managerReal() {
        RedisCacheManager m = (RedisCacheManager) new RedisCacheConfig()
                .redisCacheManager(mock(RedisConnectionFactory.class));
        m.afterPropertiesSet();
        return m;
    }

    /** Ida y vuelta por el serializador DE ESA CACHÉ, que es lo que usaría Redis. */
    @SuppressWarnings("unchecked")
    private Object viaje(String cache, Object valor) {
        Cache c = manager.getCache(cache);
        assertThat(c).as("la caché %s no está declarada en RedisCacheConfig", cache).isNotNull();
        Cache objetivo = c instanceof TransactionAwareCacheDecorator d ? d.getTargetCache() : c;
        RedisSerializationContext.SerializationPair<Object> par = (RedisSerializationContext.SerializationPair<Object>) ((RedisCache) objetivo)
                .getCacheConfiguration().getValueSerializationPair();
        return par.read(par.write(valor));
    }

    @Test
    @DisplayName("una lista de categorías vuelve igual — /api/catalog/categories")
    void laListaDeCategoriasVuelve() {
        List<CategoryView> original = List
                .of(new CategoryView(UUID.randomUUID(), "moda-muj", "Mujer", "女装", null, 1, "icono", 42, List.of()));

        assertThatCode(() -> viaje(CacheConfig.CACHE_CATEGORY_TREE, original)).doesNotThrowAnyException();
        assertThat(viaje(CacheConfig.CACHE_CATEGORY_TREE, original)).isEqualTo(original);
        assertThat(viaje(CacheConfig.CACHE_CATEGORIES_FLAT, original)).isEqualTo(original);
    }

    @Test
    @DisplayName("las secciones de la portada vuelven igual — /api/catalog/home/sections")
    void lasSeccionesDeLaPortadaVuelven() {
        HomeSectionsResponse original = new HomeSectionsResponse(List.of(), List.of(), 1234L);

        assertThatCode(() -> viaje(CacheConfig.CACHE_HOME_SECTIONS, original)).doesNotThrowAnyException();
        assertThat(viaje(CacheConfig.CACHE_HOME_SECTIONS, original)).isEqualTo(original);
    }

    @Test
    @DisplayName("el recuento de países vuelve igual — /api/catalog/stock-countries")
    void elRecuentoDePaisesVuelve() {
        List<com.nexaplatform.dropshipping.api.dto.CatalogDtos.StockCountryView> original = List.of(
                new com.nexaplatform.dropshipping.api.dto.CatalogDtos.StockCountryView("CN", 120L),
                new com.nexaplatform.dropshipping.api.dto.CatalogDtos.StockCountryView("ES", 12L));

        assertThatCode(() -> viaje(CacheConfig.CACHE_STOCK_COUNTRIES, original)).doesNotThrowAnyException();
        assertThat(viaje(CacheConfig.CACHE_STOCK_COUNTRIES, original)).isEqualTo(original);
    }

    @Test
    @DisplayName("una página de resultados vuelve igual")
    void unaPaginaVuelve() {
        PageResponse<ProductSummaryView> original = new PageResponse<>(List.of(), 0, 12, 0L, 0);

        assertThatCode(() -> viaje(CacheConfig.CACHE_PRODUCT_LIST, original)).doesNotThrowAnyException();
        assertThat(viaje(CacheConfig.CACHE_PRODUCT_LIST, original)).isEqualTo(original);
    }

    @Test
    @DisplayName("una lista de textos vuelve igual — los avisos de seguridad de la UE")
    void unaListaDeTextosVuelve() {
        List<String> original = List.of("No apto para menores de 3 años", "Contiene piezas pequeñas");

        assertThatCode(() -> viaje(CacheConfig.CACHE_EU_WARNINGS, original)).doesNotThrowAnyException();
        assertThat(viaje(CacheConfig.CACHE_EU_WARNINGS, original)).isEqualTo(original);
    }

    @Test
    @DisplayName("un entero suelto vuelve igual — la tasa por artículo de la aduana")
    void unEnteroVuelve() {
        assertThat(viaje(CacheConfig.CACHE_CUSTOMS_RULE, 300)).isEqualTo(300);
    }
}
