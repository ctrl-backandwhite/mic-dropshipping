package com.nx036.dropshipping.pricing.infrastructure.cache;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.nx036.dropshipping.common.infrastructure.cache.CacheNames;
import com.nx036.dropshipping.customs.application.service.WarehouseServiceSettingService;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.endsWith;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Un cambio de precio tiene que llegar a TODAS las réplicas en segundos, no a la que atendió la petición.
 *
 * <p>Lo que se rompería en producción: el administrador fija el etiquetado en el panel, el PUT se guarda y
 * la ficha servida por la otra réplica sigue con el precio de antes durante minutos (medido en PRE el
 * 28-nov-2026), sin ningún error que lo delate.
 */
@SuppressWarnings("unchecked")
class CrossReplicaPriceInvalidationTest {

    private StringRedisTemplate redis;
    private CacheManager cacheManager;
    private WarehouseServiceSettingService service;
    private MarginService margin;
    private CrossReplicaPriceInvalidation invalidation;

    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        cacheManager = mock(CacheManager.class);
        service = mock(WarehouseServiceSettingService.class);
        ObjectProvider<StringRedisTemplate> template = mock(ObjectProvider.class);
        when(template.getIfAvailable()).thenReturn(redis);
        ObjectProvider<RedisConnectionFactory> connections = mock(ObjectProvider.class);
        ObjectProvider<WarehouseServiceSettingService> srv = mock(ObjectProvider.class);
        when(srv.getIfAvailable()).thenReturn(service);
        margin = mock(MarginService.class);
        ObjectProvider<MarginService> margins = mock(ObjectProvider.class);
        when(margins.getIfAvailable()).thenReturn(margin);
        invalidation = new CrossReplicaPriceInvalidation(template, connections, cacheManager, srv, margins);
    }

    @Test
    @DisplayName("sin transacción, publica en el canal de Redis en el acto")
    void publishesWithoutTransaction() {
        invalidation.publishAfterCommit();

        verify(redis).convertAndSend(org.mockito.ArgumentMatchers.eq("nexadrop:precio:invalidado"), anyString());
    }

    @Test
    @DisplayName("con transacción, espera al commit: antes la otra réplica recargaría el valor viejo")
    void waitsForCommit() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            invalidation.publishAfterCommit();
            verify(redis, never()).convertAndSend(anyString(), anyString());

            List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
            synchronizations.forEach(TransactionSynchronization::afterCommit);

            verify(redis).convertAndSend(org.mockito.ArgumentMatchers.eq("nexadrop:precio:invalidado"), anyString());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("si Redis falla, el cambio no se pierde: solo se avisa en el registro")
    void redisDownDoesNotBreakSaving() {
        doThrow(new IllegalStateException("redis caido")).when(redis).convertAndSend(anyString(), anyString());

        invalidation.publishAfterCommit();

        verify(redis).convertAndSend(anyString(), anyString());
    }

    @Test
    @DisplayName("al recibir el aviso de otra réplica vacía las cachés con precio y recarga el global")
    void receivesAndEmpties() {
        Cache pricing = mock(Cache.class);
        Cache pdp = mock(Cache.class);
        Cache summary = mock(Cache.class);
        Cache lista = mock(Cache.class);
        Cache homePage = mock(Cache.class);
        when(cacheManager.getCache("pricing")).thenReturn(pricing);
        when(cacheManager.getCache("pdp")).thenReturn(pdp);
        when(cacheManager.getCache("summary")).thenReturn(summary);
        when(cacheManager.getCache("product-list")).thenReturn(lista);
        when(cacheManager.getCache("home-sections")).thenReturn(homePage);

        invalidation.receive("otra-replica");

        verify(pricing).clear();
        verify(pdp).clear();
        verify(summary).clear();
        verify(lista).clear();
        verify(homePage).clear();
        verify(service).forgetRead();
    }

    @Test
    @DisplayName("al recibir el aviso olvida también las reglas de margen: antes tardaban 5 minutos en llegar")
    void receivesAndForgetsMarginRules() {
        invalidation.receive("otra-replica");

        verify(margin).invalidateCache();
    }

    @Test
    @DisplayName("invalidarEnTodasTrasCommit espera al commit y entonces limpia lo propio, el margen y avisa")
    void invalidateEverywhereAfterCommitWaitsForCommit() {
        Cache pricing = mock(Cache.class);
        when(cacheManager.getCache("pricing")).thenReturn(pricing);
        TransactionSynchronizationManager.initSynchronization();
        try {
            invalidation.invalidateEverywhereAfterCommit();
            verify(pricing, never()).clear();
            verify(margin, never()).invalidateCache();
            verify(redis, never()).convertAndSend(anyString(), anyString());

            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

            verify(pricing).clear();
            verify(margin).invalidateCache();
            verify(redis).convertAndSend(org.mockito.ArgumentMatchers.eq("nexadrop:precio:invalidado"), anyString());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("invalidarEnTodasTrasCommit sin transacción actúa en el acto")
    void invalidateEverywhereAfterCommitWithoutTransaction() {
        invalidation.invalidateEverywhereAfterCommit();

        verify(margin).invalidateCache();
        verify(redis).convertAndSend(org.mockito.ArgumentMatchers.eq("nexadrop:precio:invalidado"), anyString());
    }

    @Test
    @DisplayName("el aviso propio se ignora: la caché de esta réplica ya la vació el @CacheEvict")
    void ignoresItsOwnNotice() {
        invalidation.publishAfterCommit();
        org.mockito.ArgumentCaptor<String> sent = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(anyString(), sent.capture());

        invalidation.receive(sent.getValue());

        verify(cacheManager, never()).getCache(anyString());
        verify(service, never()).forgetRead();
    }

    @Test
    @DisplayName("una caché que el gestor no declara no rompe la recepción")
    void missingCache() {
        when(cacheManager.getCache(anyString())).thenReturn(null);

        invalidation.receive("otra");

        verify(service).forgetRead();
    }

    @Test
    @DisplayName("invalidarEnTodas limpia también lo de este proceso, que ignora su propio aviso")
    void invalidateEverywhereClearsOwnCache() {
        Cache sheet = mock(Cache.class);
        when(cacheManager.getCache(CacheNames.CACHE_PRODUCT_DETAIL)).thenReturn(sheet);

        invalidation.invalidateEverywhere();

        verify(sheet).clear();
        verify(redis).convertAndSend(org.mockito.ArgumentMatchers.eq("nexadrop:precio:invalidado"), anyString());
    }

    /** Precios de dos productos en una caché como la de verdad, y las fichas simuladas. */
    private CaffeineCache pricesOf(UUID one, UUID other) {
        CaffeineCache prices = new CaffeineCache("pricing", Caffeine.newBuilder().build());
        prices.put(one + ":EUR:ES:STOREFRONT:web", "1");
        prices.put(one + ":USD:US:STOREFRONT:app", "2");
        prices.put(other + ":EUR:ES:STOREFRONT:web", "3");
        when(cacheManager.getCache("pricing")).thenReturn(prices);
        return prices;
    }

    /** Editar UN producto tiraba los precios de los 12.000: el siguiente filtro de precio tardaba un minuto. */
    @Test
    @DisplayName("editar un producto tira sus precios en todas las réplicas y conserva los de los demás")
    void aProductOnlyDropsItsOwnEntries() {
        UUID edited = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        CaffeineCache prices = pricesOf(edited, other);
        Cache lista = mock(Cache.class);
        when(cacheManager.getCache("product-list")).thenReturn(lista);

        invalidation.invalidateProductAfterCommit(edited);

        assertThat(prices.getNativeCache().asMap()).containsOnlyKeys(other + ":EUR:ES:STOREFRONT:web");
        verify(lista).clear();
        verify(margin, never()).invalidateCache();

        // Y la otra réplica, al recibir ese mismo aviso, hace lo mismo.
        ArgumentCaptor<String> notice = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(anyString(), notice.capture());
        CaffeineCache theOtherOnes = pricesOf(edited, other);
        invalidation.receive("otra-replica" + notice.getValue().substring(notice.getValue().indexOf('|')));
        assertThat(theOtherOnes.getNativeCache().asMap()).containsOnlyKeys(other + ":EUR:ES:STOREFRONT:web");
    }

    @Test
    @DisplayName("una foto nueva tira las fichas y no toca ningún precio, aquí ni en la otra réplica")
    void aPhotoDoesNotTouchPrices() {
        CaffeineCache prices = pricesOf(UUID.randomUUID(), UUID.randomUUID());
        Cache sheet = mock(Cache.class);
        when(cacheManager.getCache(CacheNames.CACHE_PRODUCT_DETAIL)).thenReturn(sheet);

        invalidation.invalidateProductSheets();
        invalidation.receive("otra-replica|fichas");

        assertThat(prices.getNativeCache().asMap()).hasSize(3);
        verify(sheet, times(2)).clear();
        verify(redis).convertAndSend(anyString(), endsWith("|fichas"));
    }

    /** Con el precio general se va también la regla de aduana, que vive en la memoria de cada réplica. */
    @Test
    @DisplayName("un aviso general tira también la regla de aduana")
    void theGeneralNoticeDropsCustoms() {
        Cache customs = mock(Cache.class);
        when(cacheManager.getCache(CacheNames.CACHE_CUSTOMS_RULE)).thenReturn(customs);

        invalidation.receive("otra-replica");

        verify(customs).clear();
    }
}
