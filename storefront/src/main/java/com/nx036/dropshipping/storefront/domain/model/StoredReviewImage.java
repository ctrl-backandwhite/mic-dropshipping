package com.nx036.dropshipping.storefront.domain.model;

/** Una foto de reseña ya recodificada y guardada: su URL pública y sus medidas finales. */
public record StoredReviewImage(String url, int width, int height) {
}
