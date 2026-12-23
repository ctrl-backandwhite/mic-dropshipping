package com.nexaplatform.dropshipping.infrastructure.cache;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cache.CacheManager;
import org.springframework.cache.support.CompositeCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Que Spring sepa MONTAR la caché que toca, no solo que se pueda construir a mano.
 *
 * <p>POR QUÉ HACE FALTA ADEMÁS DE {@link Cov04RedisCacheConfigTest}. Aquella construye los gestores
 * con {@code new} y comprueba sus plazos; esta levanta un contexto y comprueba que la configuración
 * ENTRA. Son cosas distintas, y la diferencia costó un CrashLoopBackOff el 20-oct-2026: la fábrica
 * de cupos del limitador se construía perfectamente a mano y su contexto no levantaba, porque la
 * clase {@code @Configuration} y su {@code @Bean} pedían el mismo nombre. Nadie lo había visto en
 * quince meses porque la palanca nunca se había encendido.
 *
 * <p>Una palanca que nunca se ha encendido no está probada, está sin estrenar. Estas dos pruebas
 * son el estreno, y cuestan milisegundos.
 */
class ElContextoMontaLaCacheQueTocaTest {

    private final ApplicationContextRunner contexto = new ApplicationContextRunner()
            .withBean(RedisConnectionFactory.class, () -> mock(RedisConnectionFactory.class))
            .withUserConfiguration(RedisCacheConfig.class);

    @Test
    @DisplayName("con la caché distribuida encendida entra el compuesto Redis + memoria")
    void conLaDistribuidaEncendidaEntraElCompuesto() {
        contexto.withPropertyValues("nexadrop.cache.distributed=true").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasSingleBean(CacheManager.class);
            assertThat(ctx.getBean(CacheManager.class)).isInstanceOf(CompositeCacheManager.class);
        });
    }

    @Test
    @DisplayName("sin la variable, la configuración de Redis ni se carga")
    void sinLaVariableNoSeCargaRedis() {
        contexto.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).doesNotHaveBean(RedisCacheConfig.class);
        });
    }

    @Test
    @DisplayName("la búsqueda queda en memoria aunque la distribuida esté encendida")
    void laBusquedaSigueEnMemoriaConLaDistribuidaEncendida() {
        // Es LA condición que hace seguro encender la caché distribuida: `SearchHitDtoOut` no sabe
        // deserializarse, y si `search` acabara en Redis volverían los 500 de /api/search.
        contexto.withPropertyValues("nexadrop.cache.distributed=true").run(ctx -> {
            CacheManager gestor = ctx.getBean(CacheManager.class);

            assertThat(gestor.getCache(CacheConfig.CACHE_SEARCH)).isNotNull();
            assertThat(gestor.getCache(CacheConfig.CACHE_SEARCH).getNativeCache())
                    .isInstanceOf(com.github.benmanes.caffeine.cache.Cache.class);
        });
    }

    @Test
    @DisplayName("el precio se queda en memoria aunque la distribuida esté encendida")
    void elPrecioSigueEnMemoriaConLaDistribuidaEncendida() {
        /* Por un motivo DISTINTO al de `search`: `pricing` sí sabe viajar, pero se lee 5.000 veces en
         * una sola petición —el filtro de precio del escaparate barre el catálogo— y con la caché en
         * Redis eso son 5.000 saltos de red. Medido en preproducción: unos 5 s de los que tardaba.
         *
         * El orden del gestor compuesto es lo que hace falta fijar: pregunta a Redis PRIMERO, así que
         * dejar la entrada en los dos sitios la devolvería a la red sin que nada fallara. */
        contexto.withPropertyValues("nexadrop.cache.distributed=true").run(ctx -> {
            CacheManager gestor = ctx.getBean(CacheManager.class);

            assertThat(gestor.getCache(CacheConfig.CACHE_PRICING_AMOUNT)).isNotNull();
            assertThat(gestor.getCache(CacheConfig.CACHE_PRICING_AMOUNT).getNativeCache())
                    .isInstanceOf(com.github.benmanes.caffeine.cache.Cache.class);
        });
    }

    /** La pregunta el precio de cada producto: en Redis, un filtro de precio pagaba 12.000 viajes de red (68 s en PRE). */
    @Test
    @DisplayName("la regla de aduana se queda en memoria aunque la distribuida esté encendida")
    void laReglaDeAduanaSigueEnMemoria() {
        contexto.withPropertyValues("nexadrop.cache.distributed=true")
                .run(ctx -> assertThat(
                        ctx.getBean(CacheManager.class).getCache(CacheConfig.CACHE_CUSTOMS_RULE).getNativeCache())
                        .isInstanceOf(com.github.benmanes.caffeine.cache.Cache.class));
    }

    @Test
    @DisplayName("el precio vive más que una vuelta del precalentado")
    @SuppressWarnings("unchecked")
    void elPrecioViveMasQueUnaVueltaDelPrecalentado() {
        /* El número que decide si el precalentado sirve. Una vuelta tarifica el catálogo entero y le
         * lleva unos 8 minutos, más 4 de espera hasta la siguiente. Con 5 minutos de vida —el valor
         * anterior— lo del principio de cada vuelta caducaba antes de la siguiente: medido en
         * preproducción, 68.000 desalojos por caducidad con la caché a un 7 % de su tamaño y la
         * primera petición a 16 s. */
        contexto.withPropertyValues("nexadrop.cache.distributed=true").run(ctx -> {
            Object nativa = ctx.getBean(CacheManager.class).getCache(CacheConfig.CACHE_PRICING_AMOUNT).getNativeCache();
            com.github.benmanes.caffeine.cache.Cache<Object, Object> caffeine = (com.github.benmanes.caffeine.cache.Cache<Object, Object>) nativa;

            assertThat(caffeine.policy().expireAfterWrite()).isPresent();
            assertThat(caffeine.policy().expireAfterWrite().get().getExpiresAfter())
                    .as("más de 12 minutos: una vuelta del precalentado más la espera entre vueltas")
                    .isGreaterThan(java.time.Duration.ofMinutes(12));
        });
    }

    @Test
    @DisplayName("el resto de cachés sí van a Redis")
    void elRestoVaARedis() {
        contexto.withPropertyValues("nexadrop.cache.distributed=true").run(ctx -> {
            CacheManager gestor = ctx.getBean(CacheManager.class);

            // El ejemplo era `pricing` y dejó de valer el 22-oct-2026: se mudó a memoria porque se lee
            // 5.000 veces por petición. Sirve cualquiera de las que SÍ viajan, y la ficha es la más
            // representativa: se lee UNA vez y cuesta mucho de construir, que es el criterio.
            assertThat(gestor.getCache(CacheConfig.CACHE_PRODUCT_DETAIL)).isNotNull();
            assertThat(gestor.getCache(CacheConfig.CACHE_PRODUCT_DETAIL).getNativeCache())
                    .isNotInstanceOf(com.github.benmanes.caffeine.cache.Cache.class);
        });
    }

    @Test
    @DisplayName("ninguna caché se queda sin gestor: el compuesto las cubre todas")
    void ningunaCacheSeQuedaSinGestor() {
        // El reparto es fácil de romper al añadir una caché nueva a CacheConfig y olvidarla en el
        // mapa de Redis: con `disableCreateOnMissingCache` eso devuelve null y el método deja de
        // cachear sin que nada falle.
        contexto.withPropertyValues("nexadrop.cache.distributed=true").run(ctx -> {
            CacheManager gestor = ctx.getBean(CacheManager.class);

            for (String nombre : new String[]{CacheConfig.CACHE_PRODUCT_DETAIL, CacheConfig.CACHE_PRODUCT_SUMMARY,
                    CacheConfig.CACHE_PRODUCT_LIST, CacheConfig.CACHE_CATEGORY_TREE, CacheConfig.CACHE_CATEGORIES_FLAT,
                    CacheConfig.CACHE_SUPPLIERS_FLAT, CacheConfig.CACHE_PRICING_AMOUNT,
                    CacheConfig.CACHE_CURRENCY_RATES, CacheConfig.CACHE_PRODUCT_SPECS, CacheConfig.CACHE_PRODUCT_ATTRS,
                    CacheConfig.CACHE_SEARCH, CacheConfig.CACHE_HOME_SECTIONS, CacheConfig.CACHE_EU_RESPONSIBLE,
                    CacheConfig.CACHE_EU_WARNINGS, CacheConfig.CACHE_CUSTOMS_RULE, CacheConfig.CACHE_STOCK_COUNTRIES}) {
                assertThat(gestor.getCache(nombre)).as("caché %s", nombre).isNotNull();
            }
        });
    }
}
