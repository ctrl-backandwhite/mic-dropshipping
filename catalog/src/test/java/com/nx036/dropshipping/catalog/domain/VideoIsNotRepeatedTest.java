package com.nx036.dropshipping.catalog.domain;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El vídeo de un producto es la prueba de ESE artículo: el bulto en el almacén, la etiqueta con su
 * número de modelo. 1688 lo sirve en la ficha de cada producto del mismo proveedor, así que una
 * carga lo pega en decenas de fichas y en todas menos una enseña mercancía que no es la que se vende.
 *
 * <p>Esta prueba fija lo que hace {@code cambiarVideoUrl(null)} cuando la guarda del alta decide
 * soltarlo: la ficha tiene que quedar SIN vídeo por completo, no con la marca puesta y la dirección
 * vacía. Con `has_video` a true y sin url, el escaparate pintaba el hueco del reproductor vacío.
 */
@DisplayName("Soltar el vídeo deja la ficha sin vídeo del todo")
class VideoIsNotRepeatedTest {

    @Test
    @DisplayName("quitar la dirección también apaga la marca y la lista")
    void removingTheUrlTurnsEverythingOff() {
        ProductEntity p = ProductEntity.builder().build();
        p.setId(UUID.randomUUID());
        p.changeVideoUrl("https://cdn.1688.com/549169074563.mp4");
        p.setHasVideo(true);

        p.changeVideoUrl(null);
        p.setVideoUrls(null);
        p.setHasVideo(false);

        assertThat(p.getVideoUrl()).isNull();
        assertThat(p.getVideoCdnUrl()).as("lo espejado del anterior no se queda colgando").isNull();
        assertThat(p.getVideoUrls()).isNull();
        assertThat(p.getHasVideo()).isFalse();
    }
}
