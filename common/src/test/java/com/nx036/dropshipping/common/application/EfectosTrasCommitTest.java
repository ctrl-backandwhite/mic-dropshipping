package com.nx036.dropshipping.common.application;

import com.nx036.dropshipping.common.application.service.EfectosTrasCommit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Correo y aviso del cobro: tras el commit y sin poder tumbarlo.
 *
 * <p>Qué se rompía en PRO (18-dic-2026): el PDF y el correo corrían dentro de la transacción del cobro,
 * sosteniendo su cerrojo ~5 s; si fallaban, el cobro ya hecho acababa en rollback-only.
 */
class EfectosTrasCommitTest {

    private final EfectosTrasCommit efectos = new EfectosTrasCommit(null);

    @AfterEach
    void limpia() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("sin transacción activa la acción se ejecuta en el acto")
    void sinTransaccionSeEjecutaYa() {
        AtomicInteger veces = new AtomicInteger();
        efectos.ejecutar("x", veces::incrementAndGet);
        assertThat(veces).hasValue(1);
    }

    @Test
    @DisplayName("dentro de una transacción no se ejecuta hasta el commit, y entonces una sola vez")
    void esperaAlCommit() {
        TransactionSynchronizationManager.initSynchronization();
        AtomicInteger veces = new AtomicInteger();

        efectos.ejecutar("x", veces::incrementAndGet);
        assertThat(veces).as("antes del commit no ha corrido nada").hasValue(0);

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertThat(veces).hasValue(1);
    }

    @Test
    @DisplayName("si la transacción se deshace (rollback) la acción no corre: no hay correo de un cobro inexistente")
    void noCorreSiHayRollback() {
        TransactionSynchronizationManager.initSynchronization();
        AtomicInteger veces = new AtomicInteger();
        efectos.ejecutar("x", veces::incrementAndGet);

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertThat(veces).hasValue(0);
    }

    @Test
    @DisplayName("un fallo de la acción se registra y no se propaga: el cobro confirmado no se toca")
    void unFalloNoSePropaga() {
        TransactionSynchronizationManager.initSynchronization();
        efectos.ejecutar("x", () -> {
            throw new IllegalStateException("el PDF falló");
        });

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        // llegar aquí sin excepción es la prueba
        assertThat(TransactionSynchronizationManager.isSynchronizationActive()).isTrue();
    }

    @Test
    @DisplayName("sin transacción, un fallo tampoco se propaga")
    void sinTransaccionUnFalloNoSePropaga() {
        efectos.ejecutar("x", () -> {
            throw new IllegalStateException("boom");
        });
        assertThat(true).isTrue();
    }
}
