package com.nexaplatform.dropshipping.api.exception;

import lombok.Getter;

/** Se superó el límite de publicación de reseñas. 429 con {@code Retry-After}; ver {@link GlobalExceptionHandler}. */
@Getter
public class ReviewRateLimitedException extends BaseException {

    private final long retryAfterSeconds;

    public ReviewRateLimitedException(String policy, long retryAfterSeconds) {
        super(ErrorCode.REVIEW_RATE_LIMITED.name(), "Límite de reseñas superado: " + policy);
        this.retryAfterSeconds = retryAfterSeconds;
    }
}
