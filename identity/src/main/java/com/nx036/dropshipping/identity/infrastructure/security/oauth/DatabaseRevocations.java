package com.nx036.dropshipping.identity.infrastructure.security.oauth;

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
public class DatabaseRevocations implements StoredRevocations {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate separate;

    public DatabaseRevocations(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.separate = new TransactionTemplate(transactions);
        this.separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public void store(String subject, long epochSeconds) {
        separate.executeWithoutResult(status -> jdbc.update("""
                INSERT INTO jwt_revocation (subject, revoked_before) VALUES (?, ?)
                ON CONFLICT (subject) DO UPDATE
                    SET revoked_before = GREATEST(jwt_revocation.revoked_before, EXCLUDED.revoked_before)
                """, subject, epochSeconds));
    }

    @Override
    public OptionalLong lookUp(String subject) {
        List<Long> rows = jdbc.queryForList("SELECT revoked_before FROM jwt_revocation WHERE subject = ?", Long.class,
                subject);
        return rows.isEmpty() ? OptionalLong.empty() : OptionalLong.of(rows.getFirst());
    }
}
