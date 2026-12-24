package com.nx036.dropshipping.storefront.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductReviewEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductReviewJpaRepositoryAdapter;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.messaging.application.service.OpsAlertService;
import com.nx036.dropshipping.storefront.application.usecase.ProductReviewUseCase;
import com.nx036.dropshipping.storefront.domain.enums.ReviewReportAction;
import com.nx036.dropshipping.storefront.domain.enums.ReviewReportReason;
import com.nx036.dropshipping.storefront.domain.enums.ReviewReportStatus;
import com.nx036.dropshipping.storefront.domain.enums.StorefrontErrorCode;
import com.nx036.dropshipping.storefront.infrastructure.persistence.entity.ReviewReportEntity;
import com.nx036.dropshipping.storefront.infrastructure.persistence.repository.ReviewReportRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Denuncias de reseñas: contenido generado por usuarios que Google Play exige poder denunciar.
 *
 * <p>La reseña es una fila de {@code product_review} (una por IDIOMA): se denuncia la misma id que la API
 * pública entrega en cada reseña. Denunciar es idempotente por (reseña, usuario) y una reseña oculta o
 * inexistente da 404 (el denunciante no debe poder sondear reseñas que ya no se ven).
 *
 * <p>Al abrirse la PRIMERA denuncia de una reseña se avisa al equipo por correo ({@link OpsAlertService}),
 * <b>después</b> de confirmar la escritura y sin que un fallo del correo la deshaga ni tumbe la petición.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewReportService {

    private static final int PAGE_MAX = 200;
    private static final int EXCERPT_MAX = 200;
    private static final int TEXT_MAX = 500;

    private final ReviewReportRepository reports;
    private final ProductReviewJpaRepositoryAdapter reviews;
    private final ProductReviewUseCase reviewUseCase;
    private final OpsAlertService opsAlertService;
    private final TransactionTemplate transactionTemplate;

    /** Una fila de la bandeja: la denuncia con lo necesario para decidir sin abrir nada más. */
    public record ReportView(UUID id, UUID reviewId, UUID productId, String productSlug, String productTitle,
            String reviewTitle, String reviewBody, String reviewLanguage, String authorName, boolean reviewHidden,
            String reason, String comment, String status, long reportCount, Instant createdAt, Instant resolvedAt,
            String resolvedBy, String note) {
    }

    /**
     * Registra la denuncia. Repetirla (mismo usuario, misma reseña) no hace nada y no vuelve a avisar.
     *
     * @throws NotFoundException si la reseña no existe o está oculta
     */
    public void report(UUID reviewId, UUID userId, ReviewReportReason reason, String comment) {
        String cleanComment = comment == null || comment.isBlank() ? null : truncate(comment.trim(), TEXT_MAX);
        // Todo lo que toca entidades perezosas (producto, traducciones) se lee DENTRO de la transacción: fuera,
        // el título del producto lanzaba LazyInitializationException y el aviso nunca salía.
        Notice notice = transactionTemplate.execute(status -> {
            ProductReviewEntity review = reviews.findById(reviewId).filter(ProductReviewEntity::isApproved)
                    .orElseThrow(() -> new NotFoundException(StorefrontErrorCode.REVIEW_NOT_FOUND));
            int inserted = reports.insertIfAbsent(reviewId, userId, reason.name(), cleanComment);
            if (inserted == 0 || reports.countByReviewId(reviewId) != 1) {
                return null;
            }
            String body = review.getBody() == null
                    ? ""
                    : truncate(review.getBody().replaceAll("\\s+", " "), EXCERPT_MAX);
            return new Notice(reviewId.toString(), tituloDe(review.getProduct()), reason.name(), body);
        });
        if (notice != null) {
            notifyTeam(notice);
        }
    }

    /** Lo que lleva el correo al equipo, ya resuelto: se manda tras confirmar la escritura, sin sesión abierta. */
    private record Notice(String reviewId, String productRef, String reason, String excerpt) {
    }

    private void notifyTeam(Notice notice) {
        try {
            opsAlertService.reviewReported(notice.reviewId(), notice.productRef(), notice.reason(), notice.excerpt());
        } catch (RuntimeException e) {
            log.warn("No se pudo avisar al equipo de la denuncia de la reseña {}: {}", notice.reviewId(),
                    e.getMessage());
        }
    }

    /** Página de la bandeja, paginada EN SERVIDOR. Sin estado, solo las abiertas. */
    @Transactional(readOnly = true)
    public Page<ReportView> page(ReviewReportStatus status, int page, int size) {
        int safeSize = size < 1 ? 25 : Math.min(size, PAGE_MAX);
        ReviewReportStatus filter = status == null ? ReviewReportStatus.OPEN : status;
        Page<ReviewReportEntity> found = reports.findByStatusOrderByCreatedAtDesc(filter,
                PageRequest.of(Math.max(page, 0), safeSize));
        List<UUID> reviewIds = found.stream().map(ReviewReportEntity::getReviewId).distinct().toList();
        Map<UUID, ProductReviewEntity> byId = reviews.findAllById(reviewIds).stream()
                .collect(Collectors.toMap(ProductReviewEntity::getId, Function.identity()));
        Map<UUID, Long> counts = new HashMap<>();
        if (!reviewIds.isEmpty()) {
            for (Object[] row : reports.countByReviewIds(reviewIds)) {
                counts.put((UUID) row[0], ((Number) row[1]).longValue());
            }
        }
        return found.map(r -> toView(r, byId.get(r.getReviewId()), counts.getOrDefault(r.getReviewId(), 1L)));
    }

    /**
     * Resuelve una denuncia. {@code HIDE_REVIEW} oculta la reseña con la moderación de siempre (recalcula la
     * valoración del producto) y marca ACTIONED todas las denuncias abiertas de ella; {@code DISMISS} cierra solo
     * esta. Resolver una ya cerrada no cambia nada.
     */
    @Transactional
    public ReportView resolve(UUID id, ReviewReportAction action, String note, String resolvedBy) {
        ReviewReportEntity report = reports.findById(id)
                .orElseThrow(() -> new NotFoundException(StorefrontErrorCode.REVIEW_REPORT_NOT_FOUND));
        if (report.getStatus() == ReviewReportStatus.OPEN) {
            String cleanNote = note == null || note.isBlank() ? null : truncate(note.trim(), TEXT_MAX);
            Instant now = Instant.now();
            if (action == ReviewReportAction.HIDE_REVIEW) {
                reviewUseCase.setApproved(report.getReviewId(), false);
                List<ReviewReportEntity> open = reports.findByReviewIdAndStatus(report.getReviewId(),
                        ReviewReportStatus.OPEN);
                open.forEach(r -> cierra(r, ReviewReportStatus.ACTIONED, cleanNote, resolvedBy, now));
                reports.saveAll(open);
            } else {
                cierra(report, ReviewReportStatus.DISMISSED, cleanNote, resolvedBy, now);
                reports.save(report);
            }
        }
        ProductReviewEntity review = reviews.findById(report.getReviewId()).orElse(null);
        return toView(report, review, reports.countByReviewId(report.getReviewId()));
    }

    private static void cierra(ReviewReportEntity r, ReviewReportStatus status, String note, String by, Instant now) {
        r.setStatus(status);
        r.setNote(note);
        r.setResolvedBy(by);
        r.setResolvedAt(now);
    }

    private static ReportView toView(ReviewReportEntity r, ProductReviewEntity review, long count) {
        ProductEntity product = review == null ? null : review.getProduct();
        return new ReportView(r.getId(), r.getReviewId(), product == null ? null : product.getId(),
                product == null ? null : product.getSlug(), tituloDe(product),
                review == null ? null : review.getTitle(), review == null ? null : review.getBody(),
                review == null ? null : review.getLanguage(), review == null ? null : review.getAuthorName(),
                review != null && !review.isApproved(), r.getReason().name(), r.getComment(), r.getStatus().name(),
                count, r.getCreatedAt(), r.getResolvedAt(), r.getResolvedBy(), r.getNote());
    }

    /** Título legible para el equipo: la traducción española si existe, si no el título de origen. */
    private static String tituloDe(ProductEntity product) {
        if (product == null) {
            return null;
        }
        return product.getTranslations().stream().filter(t -> "es".equalsIgnoreCase(t.getLanguage()))
                .map(ProductTranslationEntity::getTitle).filter(t -> t != null && !t.isBlank()).findFirst()
                .orElse(product.getTitleZh());
    }

    private static String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }
}
