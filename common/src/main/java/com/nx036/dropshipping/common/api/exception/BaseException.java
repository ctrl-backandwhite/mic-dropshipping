package com.nx036.dropshipping.common.api.exception;

import lombok.Getter;

import java.util.List;

/**
 * Canonical base for all domain/application exceptions (mirrors the core's
 * {@code com.backandwhite.common.exception.BaseException}, adapted to the
 * monolith). Carries a stable {@code code} and optional {@code detail} list;
 * the HTTP status is decided per exception type in {@link GlobalExceptionHandler}.
 */
@Getter
public class BaseException extends RuntimeException {

    private final String code;
    private final transient List<String> detail;
    private transient List<String> params = List.of();

    public BaseException(String code, String message) {
        super(message);
        this.code = code;
        this.detail = null;
    }

    public BaseException(String code, List<String> detail) {
        this.code = code;
        this.detail = detail;
    }

    public BaseException(String message, String code, List<String> detail) {
        super(message);
        this.code = code;
        this.detail = detail;
    }

    /**
     * Datos que el texto localizado de {@link ErrorCode} lleva dentro ({@code {0}}, {@code {1}}…). Así el
     * dato llega al usuario en SU idioma en vez de ir pegado a un texto fijo.
     */
    public BaseException withParams(String... values) {
        this.params = java.util.Arrays.stream(values).map(v -> v == null ? "" : v).toList();
        return this;
    }

    public List<String> getParams() {
        return params;
    }
}
