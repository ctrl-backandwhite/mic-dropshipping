package com.nexaplatform.dropshipping.api.dto.in;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Pide volver a anunciar al bus productos YA verificados.
 *
 * <p>Sirve para lo que cambió fuera de la aplicación —un {@code UPDATE} por SQL no pasa por el punto
 * de marcado— y para llevar a producción las correcciones de una tanda. Se puede dar la lista de
 * identificadores de origen, pedir «todo lo verificado que cambió desde su último anuncio», o las dos
 * cosas a la vez.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReanunciarAlBusDtoIn {

    /** Tope de una llamada: lo que no quepa se manda en otra, para no encolar el catálogo entero de golpe. */
    public static final int MAX_POR_LLAMADA = 2000;

    /** Identificadores de origen ({@code external_id}) de los productos a re-anunciar. */
    @Size(max = MAX_POR_LLAMADA)
    private List<String> externalIds;

    /** Re-anunciar los verificados cuya ficha cambió después de su último anuncio. */
    private boolean cambiadosDesdeElAnuncio;

    /** Cuántos como máximo de los «cambiados» (por defecto y como techo, {@link #MAX_POR_LLAMADA}). */
    @Min(1)
    @Max(MAX_POR_LLAMADA)
    private Integer limite;
}
