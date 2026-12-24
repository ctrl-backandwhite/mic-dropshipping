package com.nx036.dropshipping.storefront.api.exception;

import com.nx036.dropshipping.common.api.exception.BaseException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import lombok.Getter;

/** Se superó el límite de publicación o de denuncia de reseñas. 429 con {@code Retry-After}; ver {@link GlobalExceptionHandler}. */
@Getter
public class ReviewRateLimitedException extends BaseException {

    private final long retryAfterSeconds;

    public ReviewRateLimitedException(String policy, long retryAfterSeconds) {
        this(ErrorCode.REVIEW_RATE_LIMITED, policy, retryAfterSeconds);
    }

    public ReviewRateLimitedException(ErrorCode code, String policy, long retryAfterSeconds) {
        super(code.name(), code);
        because(policy);
        this.retryAfterSeconds = retryAfterSeconds;
    }
}
