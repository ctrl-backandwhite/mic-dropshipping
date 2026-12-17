package com.nexaplatform.dropshipping.infrastructure.cache;

import com.nexaplatform.dropshipping.application.service.MarginService;
import com.nexaplatform.dropshipping.application.service.WarehouseServiceSettingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
}
