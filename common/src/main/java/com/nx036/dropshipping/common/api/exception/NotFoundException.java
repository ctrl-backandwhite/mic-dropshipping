package com.nx036.dropshipping.common.api.exception;

import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Lo pedido no existe. HTTP 404 en {@link GlobalExceptionHandler}. */
public class NotFoundException extends BaseException {

    private static final String FAMILY = "ENF001";

    public NotFoundException(MessageCode text, Object... params) {
        super(FAMILY, text, params);
    }
}
