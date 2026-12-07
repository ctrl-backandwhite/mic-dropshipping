package com.nexaplatform.dropshipping.infrastructure.integration.storage;

import com.nexaplatform.dropshipping.api.exception.ReviewImageException;
import com.nexaplatform.dropshipping.domain.model.StoredReviewImage;
import com.nexaplatform.dropshipping.domain.port.ReviewImageStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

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
public class FotoDeResena implements ReviewImageStore {

    /** 5 MB, el mismo tope de {@code spring.servlet.multipart.max-file-size}. */
    static final int MAX_BYTES = 5 * 1024 * 1024;

    private final ObjectStorageService storage;
    private final CompresorDeImagen compresor;

    /**
     * Tope de píxeles, leído de la cabecera. Abrir una foto cuesta {@code ancho x alto x 4} bytes de
     * memoria: 40 MP son unos 160 MB, el techo de un móvil actual a máxima resolución.
     */
    @Value("${nexadrop.reviews.imagen-max-pixeles:40000000}")
    private long maximoPixeles = 40_000_000L;

    @Override
    public List<StoredReviewImage> guardar(List<byte[]> fotos) {
        if (fotos == null || fotos.isEmpty()) {
            return List.of();
        }
        if (fotos.size() > MAX_FOTOS) {
            throw ReviewImageException.tooMany(fotos.size());
        }
        for (byte[] foto : fotos) {
            if (foto.length > MAX_BYTES) {
                throw ReviewImageException.tooLarge();
            }
            try {
                ImageMirrorService.sniffRasterImage(foto);
            } catch (IllegalStateException e) {
                throw ReviewImageException.invalid("El fichero no es una imagen jpg/png/webp/gif");
            }
        }
        if (!storage.isReady()) {
            throw ReviewImageException.unavailable();
        }
        List<CompresorDeImagen.Comprimida> listas = new ArrayList<>();
        for (byte[] foto : fotos) {
            listas.add(recodifica(foto));
        }
        List<StoredReviewImage> guardadas = new ArrayList<>();
        for (CompresorDeImagen.Comprimida lista : listas) {
            String hash = ImageMirrorService.sha256(lista.datos());
            String clave = "media/" + hash.substring(0, 2) + "/" + hash + "." + lista.tipo();
            String url;
            try {
                url = storage.upload(clave, lista.datos(), lista.contentType());
            } catch (RuntimeException e) {
                log.warn("::> [REVIEW-IMG] No se pudo subir la foto de reseña: {}", e.toString());
                throw ReviewImageException.unavailable();
            }
            guardadas.add(new StoredReviewImage(url, lista.ancho(), lista.alto()));
        }
        return guardadas;
    }

    private CompresorDeImagen.Comprimida recodifica(byte[] foto) {
        int[] medidas = compresor.dimensiones(foto);
        if (medidas == null || medidas[0] <= 0 || medidas[1] <= 0) {
            throw ReviewImageException.invalid("No se pudieron leer las dimensiones de la imagen");
        }
        if ((long) medidas[0] * medidas[1] > maximoPixeles) {
            throw ReviewImageException.invalid("La imagen tiene demasiados píxeles: " + medidas[0] + "x" + medidas[1]);
        }
        try {
            return compresor.recodificar(foto);
        } catch (IllegalStateException e) {
            log.warn("::> [REVIEW-IMG] No se pudo recodificar la foto de reseña: {}", e.getMessage());
            throw ReviewImageException.invalid("No se pudo recodificar la imagen");
        }
    }
}
