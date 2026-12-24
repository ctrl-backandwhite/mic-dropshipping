package com.nx036.dropshipping.infrastructure.cache;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.nx036.dropshipping.catalog.application.service.AppHiddenCategories;
import com.nx036.dropshipping.common.application.service.PricingChannelHolder;
import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.infrastructure.integration.currency.CurrencyHolder;
import com.nx036.dropshipping.common.infrastructure.security.SecurityUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.cache.interceptor.KeyGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.util.Arrays;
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

/**
 * Configuración de caché aplicativa (Spring Cache).
 * <p>
 * En todos los perfiles arrancamos con Caffeine in-process (L1) — sub-µs,
 * no requiere red. En el perfil {@code prod} (o {@code cluster}) este L1 se
 * coloca delante de un L2 distribuido en Redis (ver
 * {@link RedisCacheConfig}). El TTL es por cache para reflejar la frescura
 * que cada dato tolera.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    /**
     * Clave de caché que INCLUYE la moneda de display activa (X-Currency) además del método + args.
     * Imprescindible para los listados de productos: el precio mostrado depende de la moneda del usuario,
     * así que sin la moneda en la clave un usuario en EUR vería el precio cacheado del primer usuario
     * (p. ej. USD) y el margen/conversión "no se reflejaría" por moneda. El nombre del método separa el
     * listado genérico del de categoría/proveedor aunque compartan bucket.
     */
    @Bean("currencyAwareKeyGenerator")
    public KeyGenerator currencyAwareKeyGenerator() {
        // Incluye moneda, canal Y PAÍS: el precio depende de los tres (el margen puede variar por país), así
        // que distintos países/canales/monedas NO deben compartir entrada de caché.
        //
        // Y el ROL, que es lo que faltaba: desde que el listado oculta el coste del proveedor y el precio
        // canónico a quien no es admin, la respuesta ya NO es la misma para todos. Sin el rol en la clave,
        // un admin navegando el escaparate dejaba cacheada la página CON esos campos y cualquier usuario
        // —o un anónimo— con los mismos filtros la recibía tal cual durante los cinco minutos de TTL, lo
        // que reabría la fuga por la puerta de atrás. Y al revés: el admin se quedaba sin las columnas de
        // coste si otro había cacheado antes.
        return (target, method, params) -> method.getName() + ':' + CurrencyHolder.get() + ':'
                + PricingChannelHolder.get() + ':' + PricingCountryHolder.get()
                + (SecurityUtils.isAdmin() ? ":admin" : ":user") + ':' + AppHiddenCategories.claveDeCacheActual() + ':'
                + Arrays.deepToString(params);
    }

    /**
     * Cache manager por defecto en CUALQUIER perfil mientras no se active el caché distribuido
     * ({@code nexadrop.cache.distributed=false}, el valor por defecto). Antes estaba atado a perfiles
     * concretos (local/dev/default/test) y dejaba a {@code pre} y {@code pro} SIN cache manager → 500
     * "Cannot find cache". Al depender de la propiedad y no del nombre del perfil queda correcto en
     * todos los entornos.
     *
     * <p>Caffeine corre dentro de la JVM, así que cada instancia tiene su propia copia: vale para
     * desarrollo y para una sola instancia, pero la coherencia multi-instancia la da
     * {@link RedisCacheConfig}.
     */
    @Bean
    @Primary
    @ConditionalOnProperty(prefix = "nexadrop.cache", name = "distributed", havingValue = "false", matchIfMissing = true)
    public CacheManager caffeineCacheManager() {
        CaffeineCacheManager mgr = new CaffeineCacheManager(CACHE_PRODUCT_DETAIL, CACHE_PRODUCT_SUMMARY,
                CACHE_PRODUCT_LIST, CACHE_STOCK_COUNTRIES, CACHE_CATEGORY_TREE, CACHE_CATEGORIES_FLAT,
                CACHE_SUPPLIERS_FLAT, CACHE_PRICING_AMOUNT, CACHE_CURRENCY_RATES, CACHE_PRODUCT_SPECS,
                CACHE_PRODUCT_ATTRS, CACHE_SEARCH, CACHE_HOME_SECTIONS, CACHE_EU_RESPONSIBLE, CACHE_EU_WARNINGS,
                CACHE_CUSTOMS_RULE, CACHE_ATTRIBUTE_KEYS);
        mgr.setCaffeine(Caffeine.newBuilder().maximumSize(50_000).expireAfterWrite(5, TimeUnit.MINUTES).recordStats()); // expone métricas a Micrometer
        mgr.setAllowNullValues(false);
        return mgr;
    }
}
