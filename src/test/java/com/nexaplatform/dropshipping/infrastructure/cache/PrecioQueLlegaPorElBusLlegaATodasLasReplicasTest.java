package com.nexaplatform.dropshipping.infrastructure.cache;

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
class PrecioQueLlegaPorElBusLlegaATodasLasReplicasTest {

    private static final String CANAL = "nexadrop:precio:invalidado";

    private StringRedisTemplate redis;
    private InvalidacionDePreciosEntreReplicas invalidacion;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        ObjectProvider<StringRedisTemplate> plantilla = mock(ObjectProvider.class);
        when(plantilla.getIfAvailable()).thenReturn(redis);
        invalidacion = Mockito.spy(new InvalidacionDePreciosEntreReplicas(plantilla, null, mock(CacheManager.class),
                null, mock(ObjectProvider.class)));
    }

    @AfterEach
    void limpia() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("varias fichas anotadas son UN solo aviso, con los productos que cambiaron")
    void variasNotasUnSoloAviso() {
        UUID uno = UUID.randomUUID();
        UUID dos = UUID.randomUUID();
        invalidacion.anotaCambioDePrecio(List.of(uno));
        invalidacion.anotaCambioDePrecio(List.of(dos, uno));

        invalidacion.vuelcaLosCambiosDePrecio();
        invalidacion.vuelcaLosCambiosDePrecio();

        ArgumentCaptor<String> aviso = ArgumentCaptor.forClass(String.class);
        verify(redis, times(1)).convertAndSend(eq(CANAL), aviso.capture());
        assertThat(aviso.getValue()).contains("|productos|", uno.toString(), dos.toString());
        verify(invalidacion, never()).invalidarEnTodas();
    }

    @Test
    @DisplayName("una carga grande tira todo de una vez en lugar de mandar miles de identificadores")
    void unaCargaGrandeLoTiraTodo() {
        invalidacion.anotaCambioDePrecio(Stream.generate(UUID::randomUUID)
                .limit(InvalidacionDePreciosEntreReplicas.TOPE_DE_PRODUCTOS_SUELTOS + 1L).toList());

        invalidacion.vuelcaLosCambiosDePrecio();

        verify(invalidacion, times(1)).invalidarEnTodas();
    }

    @Test
    @DisplayName("sin nada anotado no se vacía ninguna caché")
    void sinNotasNoHaceNada() {
        invalidacion.anotaCambioDePrecio(List.of());
        invalidacion.vuelcaLosCambiosDePrecio();

        verifyNoInteractions(redis);
    }

    @Test
    @DisplayName("dentro de una transacción la nota solo cuenta tras el commit")
    void conTransaccionEsperaAlCommit() {
        TransactionSynchronizationManager.initSynchronization();

        invalidacion.anotaCambioDePrecio(List.of(UUID.randomUUID()));
        invalidacion.vuelcaLosCambiosDePrecio();
        verifyNoInteractions(redis);

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        invalidacion.vuelcaLosCambiosDePrecio();

        verify(redis, times(1)).convertAndSend(eq(CANAL), anyString());
    }
}
