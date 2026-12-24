package com.nx036.dropshipping.storefront.application.usecase;

import com.nx036.dropshipping.catalog.domain.model.ProductReview;
import com.nx036.dropshipping.catalog.domain.model.ProductReviewPage;
import com.nx036.dropshipping.common.application.BaseUseCase;

import java.util.List;
import java.util.UUID;

/** Use-case port for product reviews; operates on the {@link ProductReview} domain model. */
public interface ProductReviewUseCase extends BaseUseCase<ProductReview, ProductReview, UUID> {

    /**
     * Lists approved reviews for a product with a rating histogram and average.
     * Returns the {@link ProductReviewPage} read model the api mapper turns into
     * the storefront DtoOut.
     */
    ProductReviewPage list(UUID productId, int page, int size, Short minRating);

    /**
     * Crea una reseña (aprobada) con sus fotos opcionales y recalcula la valoración media y el contador del
     * producto. Una reseña por usuario y producto ({@code REVIEW_ALREADY_EXISTS}). Atómico: si una foto se
     * rechaza no se crea nada.
     *
     * @param fotos los ficheros tal cual llegaron (0 a 4); la validación y la recodificación son del puerto
     */
    ProductReview create(UUID productId, ProductReview review, UUID userId, List<byte[]> photos);

    /** Moderación: aprueba u oculta una reseña y recalcula la valoración del producto con las aprobadas. */
    ProductReview setApproved(UUID reviewId, boolean approved);

    /** Moderación: oculta una foto de una reseña (marca {@code hidden}; no borra el objeto del almacén). */
    void hideImage(UUID reviewId, UUID imageId);
}
