package com.nexaplatform.dropshipping.api.validation;

/**
 * Un nombre no lleva {@code <} ni {@code >}: acaba dentro de correos y páginas, y ahí son el principio de una
 * etiqueta. Se usa con {@code @Pattern}; el mensaje es el código de {@code ErrorCode}, que se traduce.
 */
public final class SinMarcado {

    public static final String REGEXP = "[^<>]*";
    public static final String CODIGO = "NAME_MARKUP_NOT_ALLOWED";

    private SinMarcado() {
    }
}
