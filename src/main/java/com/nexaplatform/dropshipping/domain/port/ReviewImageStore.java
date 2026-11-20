package com.nexaplatform.dropshipping.domain.port;

import com.nexaplatform.dropshipping.domain.model.StoredReviewImage;

import java.util.List;

/**
 * Puerto de salida: guardar las fotos que un comprador adjunta a su reseña. El dominio no sabe de WebP, de
 * EXIF ni de buckets; solo que entran ficheros y salen fotos guardadas, o un rechazo.
 */
public interface ReviewImageStore {

    /** Máximo de fotos por reseña. */
    int MAX_FOTOS = 4;

    /**
     * Valida, recodifica y guarda las fotos, en el orden recibido. TODO O NADA: si una se rechaza no se
     * sube ninguna. Lanza {@code ReviewImageException} con el motivo (demasiadas, inválida, pesada o
     * almacén no disponible).
     */
    List<StoredReviewImage> guardar(List<byte[]> fotos);
}
