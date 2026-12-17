package com.nexaplatform.dropshipping.infrastructure.cache;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Un precio que entra por el bus o por la carga masiva tiene que verse en TODAS las réplicas en segundos.
 *
 * <p>Lo que se rompería en producción: llega una ficha con otro coste, el catálogo de la réplica que la
 * recibió se limpia, pero la otra sirve el precio viejo en favoritos y listados hasta 20 minutos, sin ningún
 * error. Y como el bus trae miles de fichas, el aviso no puede salir una vez por ficha: se anota y se vuelca
 * como mucho cada 15 s.
 */
class PrecioQueLlegaPorElBusLlegaATodasLasReplicasTest {

    private InvalidacionDePreciosEntreReplicas invalidacion;

    @BeforeEach
    void setUp() {
        invalidacion = Mockito.spy(new InvalidacionDePreciosEntreReplicas(null, null, null, null, null));
        Mockito.doNothing().when(invalidacion).invalidarEnTodas();
    }

    @AfterEach
    void limpia() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("cien fichas anotadas son UN solo aviso a las réplicas")
    void variasNotasUnSoloAviso() {
        for (int i = 0; i < 100; i++) {
            invalidacion.anotaCambioDePrecio();
        }

        invalidacion.vuelcaLosCambiosDePrecio();
        invalidacion.vuelcaLosCambiosDePrecio();

        verify(invalidacion, times(1)).invalidarEnTodas();
    }

    @Test
    @DisplayName("sin nada anotado no se vacía ninguna caché")
    void sinNotasNoHaceNada() {
        invalidacion.vuelcaLosCambiosDePrecio();

        verify(invalidacion, never()).invalidarEnTodas();
    }

    @Test
    @DisplayName("dentro de una transacción la nota solo cuenta tras el commit")
    void conTransaccionEsperaAlCommit() {
        TransactionSynchronizationManager.initSynchronization();

        invalidacion.anotaCambioDePrecio();
        invalidacion.vuelcaLosCambiosDePrecio();
        verify(invalidacion, never()).invalidarEnTodas();

        List<TransactionSynchronization> sincronizaciones = TransactionSynchronizationManager.getSynchronizations();
        assertEquals(1, sincronizaciones.size());
        sincronizaciones.get(0).afterCommit();
        invalidacion.vuelcaLosCambiosDePrecio();

        verify(invalidacion, times(1)).invalidarEnTodas();
    }
}
