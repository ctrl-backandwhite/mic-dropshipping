package com.nx036.dropshipping.common.api.exception;

/**
 * Sin sesión solo se enseña la primera página del catálogo. Mapeada a HTTP 401 por
 * {@link GlobalExceptionHandler}, con su propio código para que quien la reciba sepa que basta con entrar.
 */
public class SessionRequiredException extends BaseException {

    public SessionRequiredException() {
        super(ErrorCode.LOGIN_REQUIRED_TO_SEE_MORE.name(), ErrorCode.LOGIN_REQUIRED_TO_SEE_MORE.name());
    }
}
