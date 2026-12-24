package com.nx036.dropshipping.storefront.infrastructure.persistence.repository;

import com.nx036.dropshipping.storefront.domain.enums.ReviewReportStatus;
import com.nx036.dropshipping.storefront.infrastructure.persistence.entity.ReviewReportEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Denuncias de reseñas. */
public interface ReviewReportRepository extends JpaRepository<ReviewReportEntity, UUID> {

    /**
     * Inserta la denuncia si ese usuario aún no ha denunciado esa reseña y devuelve cuántas filas creó (0 o 1).
     * Atómico gracias al índice único: dos POST simultáneos del mismo usuario no pueden duplicar ni reventar.
     */
    @Modifying
    @Query(value = "INSERT INTO review_report (id, review_id, user_id, reason, comment, status, created_at) "
            + "VALUES (gen_random_uuid(), :reviewId, :userId, :reason, :comment, 'OPEN', now()) "
            + "ON CONFLICT (review_id, user_id) DO NOTHING", nativeQuery = true)
    int insertIfAbsent(@Param("reviewId") UUID reviewId, @Param("userId") UUID userId, @Param("reason") String reason,
            @Param("comment") String comment);

    long countByReviewId(UUID reviewId);

    Page<ReviewReportEntity> findByStatusOrderByCreatedAtDesc(ReviewReportStatus status, Pageable pageable);

    List<ReviewReportEntity> findByReviewIdAndStatus(UUID reviewId, ReviewReportStatus status);

    /** Cuántas denuncias (de cualquier estado) tiene cada reseña: {@code [reviewId, count]}. */
    @Query("SELECT r.reviewId, COUNT(r) FROM ReviewReportEntity r WHERE r.reviewId IN :ids GROUP BY r.reviewId")
    List<Object[]> countByReviewIds(@Param("ids") Collection<UUID> ids);
}
