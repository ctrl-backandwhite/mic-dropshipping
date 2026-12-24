package com.nx036.dropshipping.catalog.domain.repository;

import com.nx036.dropshipping.catalog.domain.model.ProductReview;
import com.nx036.dropshipping.common.domain.repository.BaseRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.Map;
import java.util.UUID;

/**
 * Domain repository port for {@link ProductReview}. Implemented by an
 * infrastructure adapter bridging to Spring Data JPA. Distinct from the legacy
 * Spring Data interface in {@code infrastructure.persistence.repository}.
 */
public interface ProductReviewRepository extends BaseRepository<ProductReview, ProductReview, UUID> {

    /** Approved reviews for a product, paginated (newest first). */
    Page<ProductReview> findApprovedByProduct(UUID productId, Pageable pageable);

    /** Approved reviews for a product filtered by a minimum rating, paginated (newest first). */
    Page<ProductReview> findApprovedByProductAndMinRating(UUID productId, short minRating, Pageable pageable);

    /** ¿Tiene ya este usuario una reseña de COMPRADOR de este producto (aprobada u oculta)? */
    boolean existsCustomerReview(UUID productId, UUID userId);

    /** Rating distribution histogram (stars -> count) over the approved reviews of a product. */
    Map<Integer, Long> ratingDistribution(UUID productId);
}
