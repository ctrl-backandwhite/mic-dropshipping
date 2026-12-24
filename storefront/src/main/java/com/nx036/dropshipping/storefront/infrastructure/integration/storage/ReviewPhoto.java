package com.nx036.dropshipping.storefront.infrastructure.integration.storage;

import com.nx036.dropshipping.catalog.infrastructure.integration.storage.ImageCompressor;
import com.nx036.dropshipping.catalog.infrastructure.integration.storage.ImageMirrorService;
import com.nx036.dropshipping.common.infrastructure.integration.storage.ObjectStorageService;
import com.nx036.dropshipping.storefront.api.exception.ReviewImageException;
import com.nx036.dropshipping.storefront.domain.model.StoredReviewImage;
import com.nx036.dropshipping.storefront.domain.port.ReviewImageStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Guarda las fotos que un comprador adjunta a su reseña.
 *
 * <p>El orden de las comprobaciones es de más barata a más cara, y NADA se decodifica ni se sube hasta que
 * las baratas han pasado todas: número de fotos, tamaño en bytes, magic bytes (nunca se fía del nombre ni
 * del {@code Content-Type}), disponibilidad del almacén, y por último las dimensiones leídas de la cabecera.
 * Un atacante con una cuenta no puede así gastar CPU, memoria ni disco con ficheros que no son fotos.
 *
 * <p>Siempre se recodifica a WebP (lado máximo 1600): es lo que borra el EXIF —las coordenadas GPS del
 * móvil— y deja la foto derecha. Si no se puede recodificar, se rechaza; nunca se sube el original. Todo o
 * nada: las fotos se procesan todas antes de subir la primera. El objeto lo nombra el hash del contenido
 * guardado, como el resto de imágenes (ver {@code catalogo.md}).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewPhoto implements ReviewImageStore {

    /** 5 MB, el mismo tope de {@code spring.servlet.multipart.max-file-size}. */
    static final int MAX_BYTES = 5 * 1024 * 1024;
    static final int CONCURRENT_DECODINGS = 2;
    private static final int TURN_WAIT_SECONDS = 20;

    private final ObjectStorageService storage;
    private final ImageCompressor compressor;

    /**
     * Tope de píxeles, leído de la cabecera. Abrir una foto cuesta {@code ancho x alto x 4} bytes de
     * memoria: 26 MP son unos 100 MB y cubren los 24 MP con los que dispara un móvil actual.
     */
    @Value("${nexadrop.reviews.imagen-max-pixeles:26000000}")
    private long maximoPixeles = 26_000_000L;

    /** Cuántas fotos se decodifican a la vez en todo el proceso; las demás esperan turno. */
    private final Semaphore turns = new Semaphore(CONCURRENT_DECODINGS);

    @Override
    public List<StoredReviewImage> save(List<byte[]> photos) {
        if (photos == null || photos.isEmpty()) {
            return List.of();
        }
        if (photos.size() > MAX_PHOTOS) {
            throw ReviewImageException.tooMany(photos.size());
        }
        for (byte[] photo : photos) {
            if (photo.length > MAX_BYTES) {
                throw ReviewImageException.tooLarge();
            }
            try {
                ImageMirrorService.sniffRasterImage(photo);
            } catch (IllegalStateException e) {
                throw ReviewImageException.invalid("El fichero no es una imagen jpg/png/webp/gif");
            }
        }
        if (!storage.isReady()) {
            throw ReviewImageException.unavailable();
        }
        List<ImageCompressor.CompressedImage> readyOnes = new ArrayList<>();
        for (byte[] photo : photos) {
            readyOnes.add(recodifica(photo));
        }
        List<StoredReviewImage> storedOnes = new ArrayList<>();
        for (ImageCompressor.CompressedImage lista : readyOnes) {
            String hash = ImageMirrorService.sha256(lista.data());
            String clave = "media/" + hash.substring(0, 2) + "/" + hash + "." + lista.kind();
            String url;
            try {
                url = storage.upload(clave, lista.data(), lista.contentType());
            } catch (RuntimeException e) {
                log.warn("::> [REVIEW-IMG] No se pudo subir la foto de reseña: {}", e.toString());
                throw ReviewImageException.unavailable();
            }
            storedOnes.add(new StoredReviewImage(url, lista.width(), lista.alto()));
        }
        return storedOnes;
    }

    private ImageCompressor.CompressedImage recodifica(byte[] photo) {
        int[] measures = compressor.dimensiones(photo);
        if (measures == null || measures[0] <= 0 || measures[1] <= 0) {
            throw ReviewImageException.invalid("No se pudieron leer las dimensiones de la imagen");
        }
        if ((long) measures[0] * measures[1] > maximoPixeles) {
            throw ReviewImageException
                    .invalid("La imagen tiene demasiados píxeles: " + measures[0] + "x" + measures[1]);
        }
        try {
            return withTurn(photo);
        } catch (IllegalStateException e) {
            log.warn("::> [REVIEW-IMG] No se pudo recodificar la foto de reseña: {}", e.getMessage());
            throw ReviewImageException.invalid("No se pudo recodificar la imagen");
        }
    }

    private ImageCompressor.CompressedImage withTurn(byte[] photo) {
        try {
            if (!turns.tryAcquire(TURN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw ReviewImageException.unavailable();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ReviewImageException.unavailable();
        }
        try {
            return compressor.recodificar(photo);
        } finally {
            turns.release();
        }
    }
}
