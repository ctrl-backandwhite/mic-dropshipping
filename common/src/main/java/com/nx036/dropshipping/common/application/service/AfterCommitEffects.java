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
public class AfterCommitEffects {

    private final TransactionTemplate newOne;

    public AfterCommitEffects(PlatformTransactionManager manager) {
        this.newOne = manager == null ? null : new TransactionTemplate(manager);
        if (this.newOne != null) {
            this.newOne.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        }
    }

    /** Programa {@code accion} para después del commit; un fallo se registra y NUNCA se propaga. */
    public void execute(String what, Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    runEffect(what, action, true);
                }
            });
        } else {
            runEffect(what, action, false);
        }
    }

    private void runEffect(String what, Runnable action, boolean inNewTransaction) {
        try {
            if (inNewTransaction && newOne != null) {
                newOne.executeWithoutResult(status -> action.run());
            } else {
                action.run();
            }
        } catch (RuntimeException e) {
            log.warn("Efecto posterior al cobro «{}» fallido (el cobro sigue confirmado): {}", what, e.toString());
        }
    }
}
