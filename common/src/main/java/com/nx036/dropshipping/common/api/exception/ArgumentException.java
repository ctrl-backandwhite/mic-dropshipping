package com.nx036.dropshipping.common.api.exception;

import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Dato no válido, comprobado por código. HTTP 400 en {@link GlobalExceptionHandler}. */
public class ArgumentException extends BaseException {

    private static final String FAMILY = "AE001";

    public ArgumentException(MessageCode text, Object... params) {
        super(FAMILY, text, params);
    }
}
