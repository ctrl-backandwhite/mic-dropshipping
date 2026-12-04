package com.nexaplatform.dropshipping.api.dto.out;

import java.util.List;

/**
 * Una página de «Mis pedidos». Mismos campos de paginación que {@code PageResponse}, más {@code years}: los
 * años en que el usuario tiene pedidos, para el desplegable del filtro. No pueden sacarse de la página,
 * porque con 50 por página un año entero puede quedar fuera de ella.
 */
public record MeOrderPageDtoOut(List<MeOrderRowDtoOut> items, int page, int size, long totalElements, int totalPages,
        List<Integer> years) {
}
