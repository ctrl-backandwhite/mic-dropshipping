package com.nx036.dropshipping.storefront.api.exception;

import com.nx036.dropshipping.common.api.exception.BaseException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * Rechazo de las fotos de una reseña. Lleva su propio estado HTTP porque no cabe en las jerarquías de
 * siempre: el mismo tipo sirve para 422 (inválida, demasiadas), 413 (pesada) y 503 (almacén caído). El
 * código es el nombre de una constante de {@link ErrorCode}, que pone el texto en el idioma del comprador.
 */
@Getter
public class ReviewImageException extends BaseException {

    private final transient HttpStatus status;

    private ReviewImageException(ErrorCode code, HttpStatus status, String technical) {
        super(code.name(), code);
        this.status = status;
        because(technical);
    }

    public static ReviewImageException tooMany(int received) {
        return new ReviewImageException(ErrorCode.REVIEW_TOO_MANY_IMAGES, HttpStatus.UNPROCESSABLE_ENTITY,
                "Se recibieron " + received + " fotos; el máximo es 4");
    }

    public static ReviewImageException invalid(String technical) {
        return new ReviewImageException(ErrorCode.REVIEW_IMAGE_INVALID, HttpStatus.UNPROCESSABLE_ENTITY, technical);
    }

    public static ReviewImageException tooLarge() {
        return new ReviewImageException(ErrorCode.REVIEW_IMAGE_TOO_LARGE, HttpStatus.PAYLOAD_TOO_LARGE,
                "La foto supera los 5 MB");
    }

    public static ReviewImageException unavailable() {
        return new ReviewImageException(ErrorCode.REVIEW_IMAGES_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE,
                "El almacén de imágenes no está disponible");
    }
}
