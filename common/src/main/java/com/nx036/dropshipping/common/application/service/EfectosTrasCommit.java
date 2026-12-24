package com.nx036.dropshipping.common.application.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Lo que se hace DESPUÉS de que el dinero esté confirmado en la base: correo con la factura en PDF, aviso
 * en el buzón.
 *
 * <p>Qué se rompía (PRO, 18-dic-2026): el PDF y el correo se generaban DENTRO de la transacción del cobro.
 * Eran ~5 s con el cerrojo del pago y del pedido abiertos, tiempo de sobra para que el webhook de Stripe y
 * la vuelta del comprador se pisaran, y un fallo del correo podía dejar la transacción en rollback-only
 * con el dinero ya cobrado. Aquí la acción se registra para {@code afterCommit}: no retrasa el cobro, no
 * sostiene ningún cerrojo y su fallo se registra sin tocar nada de lo ya confirmado.
 *
 * <p>La acción corre en una transacción NUEVA: en {@code afterCommit} la anterior ya terminó, y lo que se
 * escribe con {@code REQUIRED} se uniría a ella y no se confirmaría nunca (el correo no se encolaría).
 * Sin transacción activa (un llamador que no la abrió) la acción se ejecuta en el acto.
 */
@Slf4j
@Component
public class EfectosTrasCommit {

    private final TransactionTemplate nueva;

    public EfectosTrasCommit(PlatformTransactionManager gestor) {
        this.nueva = gestor == null ? null : new TransactionTemplate(gestor);
        if (this.nueva != null) {
            this.nueva.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        }
    }

    /** Programa {@code accion} para después del commit; un fallo se registra y NUNCA se propaga. */
    public void ejecutar(String que, Runnable accion) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    correr(que, accion, true);
                }
            });
        } else {
            correr(que, accion, false);
        }
    }

    private void correr(String que, Runnable accion, boolean enTransaccionNueva) {
        try {
            if (enTransaccionNueva && nueva != null) {
                nueva.executeWithoutResult(estado -> accion.run());
            } else {
                accion.run();
            }
        } catch (RuntimeException e) {
            log.warn("Efecto posterior al cobro «{}» fallido (el cobro sigue confirmado): {}", que, e.toString());
        }
    }
}
