package com.nx036.dropshipping.common.api.exception;

import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Choque con el estado actual. HTTP 409 en {@code GlobalExceptionHandler}. */
public class DomainException extends BaseException {

    private static final String FAMILY = "DM001";

    public DomainException(MessageCode text, Object... params) {
        super(FAMILY, text, params);
    }

    protected DomainException(String family, MessageCode text, Object... params) {
        super(family, text, params);
    }
}
