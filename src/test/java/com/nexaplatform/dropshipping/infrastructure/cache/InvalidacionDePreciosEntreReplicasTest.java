package com.nexaplatform.dropshipping.infrastructure.cache;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.nexaplatform.dropshipping.application.service.MarginService;
import com.nexaplatform.dropshipping.application.service.WarehouseServiceSettingService;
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
class InvalidacionDePreciosEntreReplicasTest {

    private StringRedisTemplate redis;
    private CacheManager cacheManager;
    private WarehouseServiceSettingService servicio;
    private MarginService margen;
    private InvalidacionDePreciosEntreReplicas invalidacion;

    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        cacheManager = mock(CacheManager.class);
        servicio = mock(WarehouseServiceSettingService.class);
        ObjectProvider<StringRedisTemplate> plantilla = mock(ObjectProvider.class);
        when(plantilla.getIfAvailable()).thenReturn(redis);
        ObjectProvider<RedisConnectionFactory> conexiones = mock(ObjectProvider.class);
        ObjectProvider<WarehouseServiceSettingService> srv = mock(ObjectProvider.class);
        when(srv.getIfAvailable()).thenReturn(servicio);
        margen = mock(MarginService.class);
        ObjectProvider<MarginService> margenes = mock(ObjectProvider.class);
        when(margenes.getIfAvailable()).thenReturn(margen);
        invalidacion = new InvalidacionDePreciosEntreReplicas(plantilla, conexiones, cacheManager, srv, margenes);
    }

    @Test
    @DisplayName("sin transacción, publica en el canal de Redis en el acto")
    void publicaSinTransaccion() {
        invalidacion.publicarTrasCommit();

        verify(redis).convertAndSend(org.mockito.ArgumentMatchers.eq("nexadrop:precio:invalidado"), anyString());
    }

    @Test
    @DisplayName("con transacción, espera al commit: antes la otra réplica recargaría el valor viejo")
    void esperaAlCommit() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            invalidacion.publicarTrasCommit();
            verify(redis, never()).convertAndSend(anyString(), anyString());

            List<TransactionSynchronization> sincronizaciones = TransactionSynchronizationManager.getSynchronizations();
            sincronizaciones.forEach(TransactionSynchronization::afterCommit);

            verify(redis).convertAndSend(org.mockito.ArgumentMatchers.eq("nexadrop:precio:invalidado"), anyString());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("si Redis falla, el cambio no se pierde: solo se avisa en el registro")
    void redisCaidoNoRompeElGuardado() {
        doThrow(new IllegalStateException("redis caido")).when(redis).convertAndSend(anyString(), anyString());

        invalidacion.publicarTrasCommit();

        verify(redis).convertAndSend(anyString(), anyString());
    }

    @Test
    @DisplayName("al recibir el aviso de otra réplica vacía las cachés con precio y recarga el global")
    void recibeYVacia() {
        Cache pricing = mock(Cache.class);
        Cache pdp = mock(Cache.class);
        Cache summary = mock(Cache.class);
        Cache lista = mock(Cache.class);
        Cache portada = mock(Cache.class);
        when(cacheManager.getCache("pricing")).thenReturn(pricing);
        when(cacheManager.getCache("pdp")).thenReturn(pdp);
        when(cacheManager.getCache("summary")).thenReturn(summary);
        when(cacheManager.getCache("product-list")).thenReturn(lista);
        when(cacheManager.getCache("home-sections")).thenReturn(portada);

        invalidacion.recibir("otra-replica");

        verify(pricing).clear();
        verify(pdp).clear();
        verify(summary).clear();
        verify(lista).clear();
        verify(portada).clear();
        verify(servicio).olvidarLoLeido();
    }

    @Test
    @DisplayName("al recibir el aviso olvida también las reglas de margen: antes tardaban 5 minutos en llegar")
    void recibeYOlvidaLasReglasDeMargen() {
        invalidacion.recibir("otra-replica");

        verify(margen).invalidateCache();
    }

    @Test
    @DisplayName("invalidarEnTodasTrasCommit espera al commit y entonces limpia lo propio, el margen y avisa")
    void invalidarEnTodasTrasCommitEsperaAlCommit() {
        Cache pricing = mock(Cache.class);
        when(cacheManager.getCache("pricing")).thenReturn(pricing);
        TransactionSynchronizationManager.initSynchronization();
        try {
            invalidacion.invalidarEnTodasTrasCommit();
            verify(pricing, never()).clear();
            verify(margen, never()).invalidateCache();
            verify(redis, never()).convertAndSend(anyString(), anyString());

            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

            verify(pricing).clear();
            verify(margen).invalidateCache();
            verify(redis).convertAndSend(org.mockito.ArgumentMatchers.eq("nexadrop:precio:invalidado"), anyString());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("invalidarEnTodasTrasCommit sin transacción actúa en el acto")
    void invalidarEnTodasTrasCommitSinTransaccion() {
        invalidacion.invalidarEnTodasTrasCommit();

        verify(margen).invalidateCache();
        verify(redis).convertAndSend(org.mockito.ArgumentMatchers.eq("nexadrop:precio:invalidado"), anyString());
    }

    @Test
    @DisplayName("el aviso propio se ignora: la caché de esta réplica ya la vació el @CacheEvict")
    void ignoraElAvisoPropio() {
        invalidacion.publicarTrasCommit();
        org.mockito.ArgumentCaptor<String> enviado = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(anyString(), enviado.capture());

        invalidacion.recibir(enviado.getValue());

        verify(cacheManager, never()).getCache(anyString());
        verify(servicio, never()).olvidarLoLeido();
    }

    @Test
    @DisplayName("una caché que el gestor no declara no rompe la recepción")
    void cacheAusente() {
        when(cacheManager.getCache(anyString())).thenReturn(null);

        invalidacion.recibir("otra");

        verify(servicio).olvidarLoLeido();
    }

    @Test
    @DisplayName("invalidarEnTodas limpia también lo de este proceso, que ignora su propio aviso")
    void invalidarEnTodasLimpiaLoPropio() {
        Cache ficha = mock(Cache.class);
        when(cacheManager.getCache(CacheConfig.CACHE_PRODUCT_DETAIL)).thenReturn(ficha);

        invalidacion.invalidarEnTodas();

        verify(ficha).clear();
        verify(redis).convertAndSend(org.mockito.ArgumentMatchers.eq("nexadrop:precio:invalidado"), anyString());
    }

    /** Precios de dos productos en una caché como la de verdad, y las fichas simuladas. */
    private CaffeineCache preciosDe(UUID uno, UUID otro) {
        CaffeineCache precios = new CaffeineCache("pricing", Caffeine.newBuilder().build());
        precios.put(uno + ":EUR:ES:STOREFRONT:web", "1");
        precios.put(uno + ":USD:US:STOREFRONT:app", "2");
        precios.put(otro + ":EUR:ES:STOREFRONT:web", "3");
        when(cacheManager.getCache("pricing")).thenReturn(precios);
        return precios;
    }

    /** Editar UN producto tiraba los precios de los 12.000: el siguiente filtro de precio tardaba un minuto. */
    @Test
    @DisplayName("editar un producto tira sus precios en todas las réplicas y conserva los de los demás")
    void unProductoSoloTiraLoSuyo() {
        UUID editado = UUID.randomUUID();
        UUID otro = UUID.randomUUID();
        CaffeineCache precios = preciosDe(editado, otro);
        Cache lista = mock(Cache.class);
        when(cacheManager.getCache("product-list")).thenReturn(lista);

        invalidacion.invalidarProductoTrasCommit(editado);

        assertThat(precios.getNativeCache().asMap()).containsOnlyKeys(otro + ":EUR:ES:STOREFRONT:web");
        verify(lista).clear();
        verify(margen, never()).invalidateCache();

        // Y la otra réplica, al recibir ese mismo aviso, hace lo mismo.
        ArgumentCaptor<String> aviso = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(anyString(), aviso.capture());
        CaffeineCache losDeLaOtra = preciosDe(editado, otro);
        invalidacion.recibir("otra-replica" + aviso.getValue().substring(aviso.getValue().indexOf('|')));
        assertThat(losDeLaOtra.getNativeCache().asMap()).containsOnlyKeys(otro + ":EUR:ES:STOREFRONT:web");
    }

    @Test
    @DisplayName("una foto nueva tira las fichas y no toca ningún precio, aquí ni en la otra réplica")
    void unaFotoNoTocaLosPrecios() {
        CaffeineCache precios = preciosDe(UUID.randomUUID(), UUID.randomUUID());
        Cache ficha = mock(Cache.class);
        when(cacheManager.getCache(CacheConfig.CACHE_PRODUCT_DETAIL)).thenReturn(ficha);

        invalidacion.invalidarFichas();
        invalidacion.recibir("otra-replica|fichas");

        assertThat(precios.getNativeCache().asMap()).hasSize(3);
        verify(ficha, times(2)).clear();
        verify(redis).convertAndSend(anyString(), endsWith("|fichas"));
    }

    /** Con el precio general se va también la regla de aduana, que vive en la memoria de cada réplica. */
    @Test
    @DisplayName("un aviso general tira también la regla de aduana")
    void elAvisoGeneralTiraLaAduana() {
        Cache aduana = mock(Cache.class);
        when(cacheManager.getCache(CacheConfig.CACHE_CUSTOMS_RULE)).thenReturn(aduana);

        invalidacion.recibir("otra-replica");

        verify(aduana).clear();
    }
}
