package com.nx036.dropshipping.infrastructure.cache;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductDetailView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.ProductSummaryView;
import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.StockCountryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.AttributeKeyView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.CategoryView;
import com.nx036.dropshipping.catalog.api.dto.StorefrontViews.HomeSectionsResponse;
import com.nx036.dropshipping.catalog.application.service.EuComplianceService.ResponsiblePersonView;
import com.nx036.dropshipping.common.api.dto.PageResponse;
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
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.TypeFactory;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_ATTRIBUTE_KEYS;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_CATEGORIES_FLAT;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_CATEGORY_TREE;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_CURRENCY_RATES;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_CUSTOMS_RULE;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_EU_RESPONSIBLE;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_EU_WARNINGS;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_HOME_SECTIONS;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRICING_AMOUNT;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_ATTRS;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_DETAIL;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_LIST;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_SPECS;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_SUMMARY;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_SEARCH;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_STOCK_COUNTRIES;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_SUPPLIERS_FLAT;
import static com.nx036.dropshipping.infrastructure.cache.CacheConfig.*;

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
     * <p><b>Y `pricing` tambien se queda en memoria, por un motivo DISTINTO</b> (22-oct-2026). No es
     * que no sepa viajar: es que se lee <b>5.000 veces en una sola peticion</b>. El filtro de precio
     * del escaparate no se puede resolver en SQL, asi que barre hasta 5.000 productos y pide el
     * precio de cada uno; con la cache en Redis eso son 5.000 saltos de red, y medido en
     * preproduccion eran unos 5 s de los que la peticion tardaba. Recalcular un precio es
     * aritmetica sobre columnas que ya estan cargadas: sale mucho mas barato que preguntarlo por
     * red. Su TTL de 60 s acota lo que un pod puede servir mas viejo que otro.
     *
     * <p>La regla que deja esto util para la proxima: <b>una cache que se lee muchas veces por
     * peticion no va a Redis</b>, por barata que sea cada lectura. Las que entran son las que se
     * leen UNA vez y cuestan mucho de calcular.
     *
     * <p>El día que {@code SearchHitDtoOut} sepa deserializarse, basta con moverla al mapa de
     * arriba y borrar este bean.
     */
    @Bean
    @Primary
    CacheManager cacheManager(RedisConnectionFactory cf) {
        CompositeCacheManager composite = new CompositeCacheManager(redisCacheManager(cf), inMemorySearchCache());
        // Sin red de seguridad: si aparece una caché que nadie declaró, queremos el fallo, no un
        // NoOpCache que la deja sin cachear en silencio.
        composite.setFallbackToNoOpCache(false);
        composite.afterPropertiesSet();
        return composite;
    }

    /**
     * `search`, `pricing` y `customs-rule` se quedan dentro de la JVM. El motivo, en {@link #cacheManager}.
     *
     * <p>CADA UNA CON SU PLAZO, y la diferencia importa. `search` vive 60 s porque lo que cachea es
     * una respuesta entera y envejece rápido. `pricing` vive CINCO MINUTOS —el plazo que ya tenía
     * cuando estaba en Redis— porque es lo que hace que el barrido del filtro de precio se pague
     * UNA vez y no en cada petición: con 60 s la caché se vacía antes de que llegue el siguiente
     * filtro y se vuelve a pagar entero. Medido en preproducción: la primera llamada que la llena
     * cuesta 17 s y las siguientes 1,0-1,6 s, así que el plazo decide cuántas pagan los 17.
     *
     * <p>El tamaño sigue al catálogo: 12.000 referencias en preproducción, y la clave lleva divisa,
     * país y canal, así que 20.000 entradas cubren el catálogo entero en un par de contextos.
     */
    CacheManager inMemorySearchCache() {
        // Los nombres VAN en el constructor: sin ellos el gestor queda en modo dinámico y se inventa
        // cualquier caché que nadie haya declarado, que es exactamente la red de seguridad que este
        // proyecto decidió quitar (ver `setFallbackToNoOpCache(false)` arriba). `registerCustomCache`
        // solo les cambia el plazo; no los declara.
        CaffeineCacheManager mgr = new CaffeineCacheManager(CACHE_SEARCH, CACHE_PRICING_AMOUNT, CACHE_CUSTOMS_RULE);
        mgr.setCaffeine(Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(60, TimeUnit.SECONDS).recordStats());
        mgr.setAllowNullValues(false);
        mgr.registerCustomCache(CACHE_SEARCH,
                Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(60, TimeUnit.SECONDS).recordStats().build());
        // 100.000 y no 20.000: medido en preproducción, 20.000 se quedaba corto y la caché se vaciaba
        // SOLA — 40.000 desalojos por tamaño —. La clave lleva divisa, país y canal, así que hace falta
        // sitio para el catálogo entero multiplicado por cada combinación en uso: 11.963 referencias en
        // PRE por unas cuantas combinaciones. Cada entrada es un PricedAmount de pocos KB; con 100.000
        // son del orden de 100-150 MB, frente a los 12,5 GiB de límite del pod de PRE y 16,5 del de PRO.
        //
        // Y 20 MINUTOS de vida, no 5: una vuelta del precalentado tarifica el catálogo entero y le lleva
        // unos 8 minutos más los 4 de espera entre vueltas. Con 5, lo del principio de cada vuelta
        // caducaba antes de la siguiente. 20 deja holgura y acota cuánto puede servirse un precio
        // calculado con un tipo de cambio viejo; los cambios de producto, margen o promoción no esperan
        // a la caducidad: vacían la caché en el momento.
        mgr.registerCustomCache(CACHE_PRICING_AMOUNT, Caffeine.newBuilder().maximumSize(100_000)
                .expireAfterWrite(20, TimeUnit.MINUTES).recordStats().build());
        // La regla de aduana la pregunta el precio de CADA producto: en Redis eran 12.000 viajes de red por barrido
        // —1.043 millones de lecturas acumuladas en PRE el 23-dic-2026— y de 54 a 68 s por filtro de precio. Son unos
        // pocos números que cambian casi nunca; quien los edita avisa a todas las réplicas.
        mgr.registerCustomCache(CACHE_CUSTOMS_RULE,
                Caffeine.newBuilder().maximumSize(1_000).expireAfterWrite(30, TimeUnit.MINUTES).recordStats().build());
        return mgr;
    }

    CacheManager redisCacheManager(RedisConnectionFactory cf) {
        // Default 5 min TTL; overrides por cache abajo.
        // Por defecto, texto plano: una caché sin entrada propia en el mapa de abajo no debería
        // existir, y si aparece es mejor que falle al leer que que guarde algo irrecuperable.
        RedisCacheConfiguration defaults = config(Duration.ofMinutes(5), simple(String.class));

        // product-list con TTL corto (60 s): tolera menos staleness que el árbol de categorías por el
        // precio/stock. Se invalida además al mutar productos. Map.ofEntries (más de 10 entradas).
        Map<String, RedisCacheConfiguration> perCache = Map.ofEntries(
                Map.entry(CACHE_PRODUCT_DETAIL, config(Duration.ofMinutes(5), simple(ProductDetailView.class))),
                Map.entry(CACHE_PRODUCT_SUMMARY, config(Duration.ofMinutes(2), simple(ProductSummaryView.class))),
                Map.entry(CACHE_PRODUCT_LIST,
                        config(Duration.ofSeconds(60), generic(PageResponse.class, ProductSummaryView.class))),
                Map.entry(CACHE_STOCK_COUNTRIES, config(Duration.ofSeconds(60), list(StockCountryView.class))),
                Map.entry(CACHE_HOME_SECTIONS, config(Duration.ofSeconds(60), simple(HomeSectionsResponse.class))),
                Map.entry(CACHE_ATTRIBUTE_KEYS, config(Duration.ofMinutes(15), list(AttributeKeyView.class))),
                Map.entry(CACHE_CATEGORY_TREE, config(Duration.ofMinutes(15), list(CategoryView.class))),
                Map.entry(CACHE_CATEGORIES_FLAT, config(Duration.ofMinutes(15), list(CategoryView.class))),
                Map.entry(CACHE_EU_RESPONSIBLE,
                        config(Duration.ofMinutes(15), generic(Optional.class, ResponsiblePersonView.class))),
                Map.entry(CACHE_EU_WARNINGS, config(Duration.ofMinutes(15), list(String.class))),

                // ── Declaradas y NUNCA LLENADAS ─────────────────────────────────────────────────
                // Ningún `@Cacheable` escribe en estas cinco; solo hay `@CacheEvict` apuntándolas
                // (24 veces a `pricing`, 41 a `summary`). Son restos de cachés que se quitaron sin
                // limpiar sus invalidaciones.
                //
                // Tienen que seguir EXISTIENDO: con `disableCreateOnMissingCache`, invalidar una
                // caché que el gestor no conoce lanza «Cannot find cache named...» y eso tumbaría
                // el guardado de un precio, que es justo lo que esas invalidaciones protegen.
                //
                // El tipo da igual mientras nadie escriba; si alguien les pone un `@Cacheable`,
                // `CachedValuesComeBackFromRedisTest` le pedirá que declare el tipo de verdad.
                Map.entry(CACHE_SUPPLIERS_FLAT, config(Duration.ofMinutes(30), simple(String.class))),
                // `pricing` y `customs-rule` NO estan aqui: van en memoria. El motivo, en el javadoc de `cacheManager`.
                // Y el orden importa — el gestor compuesto pregunta a Redis PRIMERO, asi que dejarla
                // en los dos sitios la devolveria a la red sin que nada fallara.
                Map.entry(CACHE_CURRENCY_RATES, config(Duration.ofMinutes(10), simple(String.class))),
                Map.entry(CACHE_PRODUCT_SPECS, config(Duration.ofMinutes(15), simple(String.class))),
                Map.entry(CACHE_PRODUCT_ATTRS, config(Duration.ofMinutes(15), simple(String.class))));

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

    /**
     * Un serializador POR CACHÉ, atado al tipo que esa caché guarda. Sin tipado por defecto.
     *
     * <p>QUÉ SE ROMPÍA, y costó un despliegue a preproducción el 20-oct-2026. El serializador era uno
     * solo, contra {@code Object.class}, con {@code activateDefaultTyping}. Eso obliga a Jackson a
     * escribir el tipo DENTRO del JSON y a leerlo de vuelta, y no sabe hacerlo con nada que no sea un
     * objeto suelto. Medido con una prueba de ida y vuelta: de cinco tipos cacheados fallaban CUATRO.
     *
     * <pre>
     *   List&lt;CategoryView&gt;              Unexpected token (START_ARRAY), expected VALUE_STRING
     *   HomeSectionsResponse             need Array value to contain `As.WRAPPER_ARRAY` type information
     *   PageResponse&lt;ProductSummary&gt;    idem
     *   List&lt;String&gt;                     Could not resolve type id 'No apto para menores de 3 años'
     * </pre>
     *
     * <p>Ese último lo dice todo: tomaba el primer texto de la lista como si fuera el nombre de una
     * clase. No es un caso límite, es que estaba roto de raíz — y llevaba quince meses sin que nadie
     * lo supiera porque la caché nunca se encendió y ninguna prueba escribía y volvía a leer.
     *
     * <p>Al atar cada caché a su tipo, el JSON queda limpio y Jackson sabe exactamente qué construir.
     * De paso desaparece {@code activateDefaultTyping}, que era superficie de ataque: el comentario
     * que lo acompañaba ya avisaba de que había que restringir los subtipos para no abrir una cadena
     * de gadgets en deserialización. Lo que no se necesita no hay que asegurarlo.
     *
     * <p><b>Cada caché guarda UN tipo.</b> Por eso `home-sections`, `eu-responsible` y `eu-warnings`
     * se separaron de los buckets donde vivían. Quien añada un {@code @Cacheable} tiene que darle su
     * entrada aquí, y {@code CachedValuesComeBackFromRedisTest} falla si no lo hace.
     */
    private RedisCacheConfiguration config(Duration ttl, JavaType kind) {
        JacksonJsonRedisSerializer<Object> values = new JacksonJsonRedisSerializer<>(redisObjectMapper(), kind);
        return RedisCacheConfiguration.defaultCacheConfig().entryTtl(ttl).disableCachingNullValues()
                .computePrefixWith(name -> PREFIX + name + ":")
                .serializeKeysWith(
                        RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(values));
    }

    /**
     * Se sube el número cuando cambia lo que significa un valor guardado: al desplegar conviven réplicas viejas y nuevas.
     * La v2 es la de los precios con el IVA dentro (28-dic-2026); la v3, la que añade el del arancel (29-dic-2026).
     */
    private static final String PREFIX = "nx036:cache:v3:";

    private static final TypeFactory TYPES = TypeFactory.createDefaultInstance();

    private static JavaType simple(Class<?> itemClass) {
        return TYPES.constructType(itemClass);
    }

    private static JavaType list(Class<?> element) {
        return TYPES.constructCollectionType(List.class, element);
    }

    private static JavaType generic(Class<?> container, Class<?>... parameters) {
        return TYPES.constructParametricType(container, parameters);
    }

    /**
     * ObjectMapper para Redis. Jackson 3 ({@code tools.jackson}), con {@code java.time} ya integrado.
     *
     * <p>Sin {@code activateDefaultTyping}: el tipo lo pone el serializador de cada caché, no el JSON.
     */
    private ObjectMapper redisObjectMapper() {
        return JsonMapper.builder().disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
                .changeDefaultVisibility(vc -> vc.withVisibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.ANY))
                .build();
    }
}
