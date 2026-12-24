package com.nx036.dropshipping.common.api.exception;

import com.nx036.dropshipping.common.domain.enums.MessageCode;

/**
 * Unique/state conflict. Specialization of {@link DomainException} (HTTP 409).
 *
 * <p>La profundidad que denuncia java:S110 son las clases de {@code java.lang}
 * (RuntimeException → Exception → Throwable): la jerarquía propia solo añade dos niveles. Acortarla
 * cambiaría la respuesta HTTP, porque {@code GlobalExceptionHandler} devuelve el 409 justamente por
 * heredar de {@link DomainException}.
 */
@SuppressWarnings("java:S110")
public class ConflictException extends DomainException {

    private static final String FAMILY = "CF001";

    public ConflictException(MessageCode text, Object... params) {
        super(FAMILY, text, params);
    }
}
