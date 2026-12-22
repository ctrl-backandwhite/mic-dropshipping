package com.nexaplatform.dropshipping.infrastructure.security.oauth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.OptionalLong;

/**
 * Las revocaciones en la tabla {@code jwt_revocation}. Se escriben en su PROPIA transacción: quien revoca al detectar
 * un refresco reutilizado lanza después una excepción, y el rollback no puede devolverle la vida al testigo robado.
 */
@Component
public class RevocacionesEnBaseDeDatos implements RevocacionesGuardadas {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate aparte;

    public RevocacionesEnBaseDeDatos(JdbcTemplate jdbc, PlatformTransactionManager transacciones) {
        this.jdbc = jdbc;
        this.aparte = new TransactionTemplate(transacciones);
        this.aparte.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public void guarda(String sujeto, long epochSegundos) {
        aparte.executeWithoutResult(estado -> jdbc.update("""
                INSERT INTO jwt_revocation (subject, revoked_before) VALUES (?, ?)
                ON CONFLICT (subject) DO UPDATE
                    SET revoked_before = GREATEST(jwt_revocation.revoked_before, EXCLUDED.revoked_before)
                """, sujeto, epochSegundos));
    }

    @Override
    public OptionalLong busca(String sujeto) {
        List<Long> filas = jdbc.queryForList("SELECT revoked_before FROM jwt_revocation WHERE subject = ?", Long.class,
                sujeto);
        return filas.isEmpty() ? OptionalLong.empty() : OptionalLong.of(filas.getFirst());
    }
}
