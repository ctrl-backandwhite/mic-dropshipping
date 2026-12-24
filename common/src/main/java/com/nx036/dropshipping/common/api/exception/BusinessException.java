package com.nx036.dropshipping.common.api.exception;

import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Regla de negocio incumplida. HTTP 422 en {@code GlobalExceptionHandler}. */
public class BusinessException extends BaseException {

    private static final String FAMILY = "BR001";

    public BusinessException(MessageCode text, Object... params) {
        super(FAMILY, text, params);
    }
}
