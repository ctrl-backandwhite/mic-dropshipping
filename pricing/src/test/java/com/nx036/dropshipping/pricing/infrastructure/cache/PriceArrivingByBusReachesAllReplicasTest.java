package com.nx036.dropshipping.pricing.infrastructure.cache;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.CacheManager;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Un precio que entra por el bus o por la carga masiva tiene que verse en TODAS las réplicas en segundos.
 *
 * <p>Lo que se rompería en producción: llega una ficha con otro coste, el catálogo de la réplica que la
 * recibió se limpia, pero la otra sirve el precio viejo en favoritos y listados hasta 20 minutos, sin ningún
 * error. Y como el bus trae miles de fichas, el aviso no puede salir una vez por ficha: se anota y se vuelca
 * como mucho cada 15 s.
 */
class PriceArrivingByBusReachesAllReplicasTest {

    private static final String CHANNEL = "nexadrop:precio:invalidado";

    private StringRedisTemplate redis;
    private CrossReplicaPriceInvalidation invalidation;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        ObjectProvider<StringRedisTemplate> template = mock(ObjectProvider.class);
        when(template.getIfAvailable()).thenReturn(redis);
        invalidation = Mockito.spy(new CrossReplicaPriceInvalidation(template, null, mock(CacheManager.class), null,
                mock(ObjectProvider.class)));
    }

    @AfterEach
    void clean() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("varias fichas anotadas son UN solo aviso, con los productos que cambiaron")
    void severalNotesASingleNotice() {
        UUID one = UUID.randomUUID();
        UUID two = UUID.randomUUID();
        invalidation.recordPriceChange(List.of(one));
        invalidation.recordPriceChange(List.of(two, one));

        invalidation.flushPriceChanges();
        invalidation.flushPriceChanges();

        ArgumentCaptor<String> notice = ArgumentCaptor.forClass(String.class);
        verify(redis, times(1)).convertAndSend(eq(CHANNEL), notice.capture());
        assertThat(notice.getValue()).contains("|productos|", one.toString(), two.toString());
        verify(invalidation, never()).invalidateEverywhere();
    }

    @Test
    @DisplayName("una carga grande tira todo de una vez en lugar de mandar miles de identificadores")
    void aLargeLoadEvictsEverything() {
        invalidation.recordPriceChange(Stream.generate(UUID::randomUUID)
                .limit(CrossReplicaPriceInvalidation.SINGLE_PRODUCTS_LIMIT + 1L).toList());

        invalidation.flushPriceChanges();

        verify(invalidation, times(1)).invalidateEverywhere();
    }

    @Test
    @DisplayName("sin nada anotado no se vacía ninguna caché")
    void withoutNotesDoesNothing() {
        invalidation.recordPriceChange(List.of());
        invalidation.flushPriceChanges();

        verifyNoInteractions(redis);
    }

    @Test
    @DisplayName("dentro de una transacción la nota solo cuenta tras el commit")
    void withTransactionItWaitsForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        invalidation.recordPriceChange(List.of(UUID.randomUUID()));
        invalidation.flushPriceChanges();
        verifyNoInteractions(redis);

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        invalidation.flushPriceChanges();

        verify(redis, times(1)).convertAndSend(eq(CHANNEL), anyString());
    }
}
