package com.nx036.dropshipping.common.api.exception;

import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Cuota de peticiones superada. HTTP 429 en {@link GlobalExceptionHandler}. */
public class RateLimitExceededException extends BaseException {

    private static final String FAMILY = "RL001";

    public RateLimitExceededException(MessageCode text, Object... params) {
        super(FAMILY, text, params);
    }
}
