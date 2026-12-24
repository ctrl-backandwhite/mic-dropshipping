package com.nx036.dropshipping.common.api.exception;

import com.nx036.dropshipping.common.domain.enums.ConstraintMessage;
import com.nx036.dropshipping.common.domain.enums.DatabaseMessage;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Convierte cualquier excepción en un mensaje claro y accionable para un usuario no técnico,
 * sin filtrar SQL crudo. Se usa tanto en el {@code GlobalExceptionHandler} (errores individuales)
 * como en los reportes por fila de las cargas masivas.
 *
 * <p>Estrategia:
 * <ol>
 *   <li>Si en la cadena de causas hay una excepción de negocio ({@link BaseException}), su mensaje
 *       ya es claro → se devuelve tal cual.</li>
 *   <li>Si es un error de base de datos, se identifica la constraint o el patrón (duplicado,
 *       not-null, texto demasiado largo, clave foránea, formato inválido) y se traduce con
 *       {@link ConstraintMessage} o un mensaje genérico entendible.</li>
 *   <li>En último caso, un mensaje limpio y neutro (nunca el stack/SQL).</li>
 * </ol>
 */
public final class ErrorMessages {

    private static final Pattern CONSTRAINT = Pattern.compile("constraint\\s+\"?(\\w+)\"?");
    private static final Pattern COLUMN = Pattern.compile("column\\s+\"?(\\w+)\"?");
    private static final Pattern VARCHAR_LEN = Pattern.compile("character varying\\((\\d+)\\)");
    private static final Pattern DUP_DETAIL = Pattern.compile("Key \\(([^)]+)\\)=\\(([^)]+)\\)");

    private ErrorMessages() {
    }

    /**
     * Mensaje humano para la excepción (o su causa raíz), en el idioma de la petición. Nunca devuelve SQL crudo.
     *
     * <p>El ORDEN de los pasos es la parte que importa: el mensaje de negocio gana siempre porque ya está
     * redactado para el usuario; después la constraint con nombre propio, que es la traducción más
     * precisa; y sólo si nada de eso encaja se cae a los patrones genéricos de PostgreSQL y al texto
     * neutro. Invertirlo daría el mensaje vago cuando existe el concreto.
     */
    public static String humanize(Throwable t) {
        String lang = LocaleHolder.get();
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof BaseException business) {
                return business.localizedText(lang);
            }
        }
        return t == null ? DatabaseMessage.OPERATION_FAILED.of(lang) : databaseText(rootMessage(t), lang);
    }

    private static String databaseText(String raw, String lang) {
        if (raw == null || raw.isBlank()) {
            return DatabaseMessage.UNEXPECTED_FAILURE.of(lang);
        }
        String constraint = firstGroup(CONSTRAINT, raw);
        return Stream.of(ConstraintMessage.values()).filter(c -> c.constraint().equalsIgnoreCase(constraint))
                .findFirst().map(c -> c.of(lang)).orElseGet(() -> postgresPatternMessage(raw, lang));
    }

    /** Patrones genéricos de PostgreSQL contados en lenguaje llano. */
    private static String postgresPatternMessage(String raw, String lang) {
        String low = raw.toLowerCase(Locale.ROOT);
        if (low.contains("duplicate key") || low.contains("ya existe") || low.contains("already exists")) {
            // Si PostgreSQL detalla la clave y el valor, se dicen: así se sabe cuál cambiar.
            Matcher m = DUP_DETAIL.matcher(raw);
            return m.find()
                    ? DatabaseMessage.DUPLICATE_KEY.of(lang, m.group(1), m.group(2))
                    : DatabaseMessage.DUPLICATE.of(lang);
        }
        if (low.contains("not-null") || low.contains("null value in column")) {
            return withData(firstGroup(COLUMN, raw), DatabaseMessage.REQUIRED_FIELD, DatabaseMessage.REQUIRED_VALUE,
                    lang);
        }
        if (low.contains("value too long")) {
            return withData(firstGroup(VARCHAR_LEN, raw), DatabaseMessage.TEXT_TOO_LONG_LIMIT,
                    DatabaseMessage.TEXT_TOO_LONG, lang);
        }
        if (low.contains("foreign key")) {
            return DatabaseMessage.MISSING_REFERENCE.of(lang);
        }
        if (low.contains("check constraint")) {
            return DatabaseMessage.RULE_NOT_MET.of(lang);
        }
        if (low.contains("invalid input syntax") || low.contains("invalid input value")
                || low.contains("could not parse") || low.contains("numberformat")) {
            return DatabaseMessage.INVALID_FORMAT.of(lang);
        }
        if (low.contains("could not execute batch") || low.contains("batch entry")) {
            // Lote masivo: el detalle real suele estar en una causa con la constraint, ya cubierta antes.
            return DatabaseMessage.RECORD_CONFLICT.of(lang);
        }
        return DatabaseMessage.DATA_CONFLICT.of(lang);
    }

    private static String withData(String data, DatabaseMessage detailed, DatabaseMessage plain, String lang) {
        return data == null ? plain.of(lang) : detailed.of(lang, data);
    }

    /** Mensaje de la causa más profunda. */
    private static String rootMessage(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
        }
        return c.getMessage();
    }

    private static String firstGroup(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : null;
    }
}
