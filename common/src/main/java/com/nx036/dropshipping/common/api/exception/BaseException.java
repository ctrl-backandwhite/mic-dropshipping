package com.nx036.dropshipping.common.api.exception;

import com.nx036.dropshipping.common.domain.enums.MessageCode;
import lombok.Getter;

import java.util.List;

/**
 * Base de las excepciones propias. El texto es SIEMPRE un {@link MessageCode} con sus datos, nunca una cadena suelta: así sale
 * en el idioma de quien lo lee. El estado HTTP lo decide {@code GlobalExceptionHandler} según el tipo.
 */
@Getter
public class BaseException extends RuntimeException {

    private final String code;
    private final transient MessageCode text;
    private final transient Object[] params;
    private transient List<String> detail;
    private String reason;

    protected BaseException(String family, MessageCode text, Object... params) {
        super(text.of("es", params));
        this.code = text.code(family);
        this.text = text;
        this.params = params;
    }

    /** Datos sueltos para quien llama a la API (qué variante, qué campo…); la web no los enseña. */
    public BaseException withDetail(List<String> values) {
        this.detail = values;
        return this;
    }

    /** Lo que ayuda a diagnosticar y la persona no necesita leer: va al registro, nunca en la respuesta. */
    public BaseException because(String technicalReason) {
        this.reason = technicalReason;
        return this;
    }

    /** Lo que ve la persona, en su idioma. */
    public String localizedText(String lang) {
        return text.of(lang, params);
    }

    /** Para el registro: el texto en español y, si lo hay, el motivo técnico. */
    @Override
    public String getMessage() {
        return reason == null ? super.getMessage() : super.getMessage() + " [" + reason + "]";
    }
}
