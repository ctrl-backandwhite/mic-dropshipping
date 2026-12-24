package com.nx036.dropshipping.common.api.exception;

import com.nx036.dropshipping.common.domain.enums.DatabaseMessage;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reglas del humanizador de errores: lo que ve el usuario nunca puede ser SQL crudo y el mensaje más
 * concreto disponible tiene que ganar al genérico.
 */
class Cov06ErrorMessagesTest {

    @Test
    void withoutExceptionItReturnsANeutralMessage() {
        assertThat(ErrorMessages.humanize(null)).isEqualTo("No se pudo completar la operación.");
    }

    /**
     * El mensaje de negocio ya está redactado para la persona: gana aunque la causa raíz traiga un error
     * de base de datos mucho más "informativo". Si se invirtiera el orden, el usuario vería jerga SQL en
     * lugar de la validación que él mismo puede corregir.
     */
    @Test
    void theBusinessMessageBeatsTheDatabaseError() {
        BusinessException business = new BusinessException(ErrorCode.CART_EMPTY);
        business.initCause(new SQLException("duplicate key value violates unique constraint \"users_email_key\""));

        assertThat(ErrorMessages.humanize(business)).isEqualTo(ErrorCode.CART_EMPTY.of("es"));
    }

    /** El de negocio se busca en TODA la cadena de causas, no solo en la excepción de arriba. */
    @Test
    void findsTheBusinessMessageEvenIfWrapped() {
        RuntimeException wrapper = new RuntimeException("org.hibernate.exception.ConstraintViolationException",
                new BusinessException(ErrorCode.CART_EMPTY));

        assertThat(ErrorMessages.humanize(wrapper)).isEqualTo(ErrorCode.CART_EMPTY.of("es"));
    }

    /** El fallo de una fila de una carga masiva también sale en el idioma de quien la lanza. */
    @Test
    void theTextComesInTheRequestLanguage() {
        LocaleHolder.set("de");
        try {
            assertThat(ErrorMessages.humanize(new SQLException("violates foreign key constraint")))
                    .isEqualTo(DatabaseMessage.MISSING_REFERENCE.of("de"));
        } finally {
            LocaleHolder.clear();
        }
    }

    /** Constraint con nombre conocido: se traduce a su mensaje propio, que es el más preciso. */
    @Test
    void translatesTheConstraintWithAKnownName() {
        SQLException e = new SQLException("ERROR: duplicate key value violates unique constraint \"users_email_key\"");

        assertThat(ErrorMessages.humanize(e)).isEqualTo("Ya existe un usuario con ese correo.");
    }

    /** Duplicado sin constraint mapeada: se le dice al usuario QUÉ campo y con qué valor choca. */
    @Test
    void anUnmappedDuplicateShowsTheConflictingKeyAndValue() {
        SQLException e = new SQLException("ERROR: duplicate key value violates unique index\n"
                + "  Detail: Key (slug)=(camiseta-azul) already exists.");

        assertThat(ErrorMessages.humanize(e))
                .isEqualTo("Ya existe un registro con slug = camiseta-azul. Ese valor debe ser único.");
    }

    @Test
    void aDuplicateWithoutDetailFallsBackToTheGenericMessage() {
        SQLException e = new SQLException("ERROR: duplicate key value violates unique index");

        assertThat(ErrorMessages.humanize(e)).isEqualTo(DatabaseMessage.DUPLICATE.of("es"));
    }

    @Test
    void aMissingRequiredValueNamesTheColumn() {
        SQLException e = new SQLException("ERROR: null value in column \"base_price\" violates not-null");

        assertThat(ErrorMessages.humanize(e)).isEqualTo(DatabaseMessage.REQUIRED_FIELD.of("es", "base_price"));
    }

    @Test
    void aMissingRequiredValueWithoutColumnGivesGenericMessage() {
        SQLException e = new SQLException("ERROR: not-null violation");

        assertThat(ErrorMessages.humanize(e)).isEqualTo("Falta un valor obligatorio.");
    }

    @Test
    void textTooLongStatesTheAllowedMaximum() {
        SQLException e = new SQLException("ERROR: value too long for type character varying(200)");

        assertThat(ErrorMessages.humanize(e)).isEqualTo(DatabaseMessage.TEXT_TOO_LONG_LIMIT.of("es", "200"));
    }

    @Test
    void textTooLongWithoutLengthDoesNotInventTheNumber() {
        SQLException e = new SQLException("ERROR: value too long");

        assertThat(ErrorMessages.humanize(e)).isEqualTo("Un texto supera el largo máximo permitido. Acórtalo.");
    }

    @Test
    void aForeignKeyIsExplainedAsMissingReference() {
        SQLException e = new SQLException("ERROR: insert violates foreign key restriction");

        assertThat(ErrorMessages.humanize(e)).isEqualTo(DatabaseMessage.MISSING_REFERENCE.of("es"));
    }

    /** Un check con nombre NO mapeado no puede quedarse sin mensaje: cae al genérico de validación. */
    @Test
    void anUnmappedCheckFallsBackToTheValidationRuleMessage() {
        SQLException e = new SQLException("ERROR: new row violates check constraint \"algo_raro_check\"");

        assertThat(ErrorMessages.humanize(e))
                .isEqualTo("Un valor no cumple una regla de validación. Revisa los campos del registro.");
    }

    @Test
    void anInvalidFormatIsExplainedAsMalformedValue() {
        SQLException e = new SQLException("ERROR: invalid input syntax for type uuid: \"xxx\"");

        assertThat(ErrorMessages.humanize(e)).isEqualTo(DatabaseMessage.INVALID_FORMAT.of("es"));
    }

    @Test
    void aBatchFailureWithoutKnownConstraintGivesNeutralMessage() {
        SQLException e = new SQLException("could not execute batch");

        assertThat(ErrorMessages.humanize(e)).isEqualTo(
                "No se pudo guardar el registro por un conflicto de datos. Revisa los valores duplicados u obligatorios.");
    }

    /** Ningún patrón encaja: mensaje neutro, y sobre todo NADA del texto técnico original. */
    @Test
    void anUnknownErrorNeverLeaksTechnicalText() {
        SQLException e = new SQLException("org.postgresql.util.PSQLException: FATAL: terminating connection");

        String human = ErrorMessages.humanize(e);

        assertThat(human)
                .isEqualTo("No se pudo guardar por un conflicto de datos. Revisa los valores e inténtalo de nuevo.")
                .doesNotContain("PSQLException");
    }

    @Test
    void aRootCauseWithoutMessageGivesUnexpectedError() {
        RuntimeException e = new RuntimeException(new IllegalStateException((String) null));

        assertThat(ErrorMessages.humanize(e)).isEqualTo("No se pudo completar la operación por un error inesperado.");
    }
}
