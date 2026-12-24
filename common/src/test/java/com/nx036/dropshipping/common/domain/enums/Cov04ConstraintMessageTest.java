package com.nx036.dropshipping.common.domain.enums;

import com.nx036.dropshipping.common.api.exception.ErrorMessages;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Traducción de constraints de base de datos a mensajes para la persona que está usando la aplicación.
 *
 * <p>Lo que se protege aquí es que un choque de unicidad NUNCA salga como SQL crudo ("duplicate key value
 * violates unique constraint …"): además de ser incomprensible, filtra nombres de tablas y columnas.
 */
class Cov04ConstraintMessageTest {

    @Test
    void theConstraintNameIsRecognizedInUppercase() {
        assertThat(ErrorMessages.humanize(new SQLException("violates unique constraint \"USERS_EMAIL_KEY\"")))
                .isEqualTo("Ya existe un usuario con ese correo.");
    }

    @Test
    void anUnmappedConstraintFallsBackToTheGenericText() {
        assertThat(ErrorMessages.humanize(new SQLException("violates foreign key constraint \"tabla_rara\"")))
                .isEqualTo(DatabaseMessage.MISSING_REFERENCE.of("es"));
    }

    @Test
    void eachConstraintIsMappedOnlyOnce() {
        // Dos entradas con el mismo nombre harían que el mensaje mostrado dependiera del orden del enum.
        Set<String> seen = new HashSet<>();
        for (ConstraintMessage c : ConstraintMessage.values()) {
            assertThat(seen.add(c.constraint())).as("constraint duplicada: %s", c.constraint()).isTrue();
        }
    }

    @Test
    void everyDeclaredConstraintGivesItsOwnMessageWithoutSql() {
        for (ConstraintMessage c : ConstraintMessage.values()) {
            String text = ErrorMessages.humanize(new SQLException("violates constraint \"" + c.constraint() + "\""));
            assertThat(text).as("mensaje de %s", c.name()).isEqualTo(c.of("es")).doesNotContain("violates")
                    .doesNotContain("constraint");
        }
    }
}
