package com.nx036.dropshipping.storefront.application.usecase.impl;

import com.nx036.dropshipping.catalog.domain.enums.CatalogErrorCode;
import com.nx036.dropshipping.catalog.domain.enums.ReviewSource;
import com.nx036.dropshipping.catalog.domain.model.ProductReview;
import com.nx036.dropshipping.catalog.domain.model.ProductReviewPage;
import com.nx036.dropshipping.catalog.domain.repository.ProductReviewRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductReviewEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductReviewImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.ProductReviewEntityMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductReviewJpaRepositoryAdapter;
import com.nx036.dropshipping.common.api.exception.ConflictException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.storefront.application.usecase.ProductReviewUseCase;
import com.nx036.dropshipping.storefront.domain.enums.StorefrontErrorCode;
import com.nx036.dropshipping.storefront.domain.enums.StorefrontMessage;
import com.nx036.dropshipping.storefront.domain.model.StoredReviewImage;
import com.nx036.dropshipping.storefront.domain.port.ReviewImageStore;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * DROP-445: product-reviews use case. Operates on the {@link ProductReview} model
 * and delegates persistence to the domain port. Holds all logic that used to live
 * in {@code ReviewService}: product-existence guard, pagination, optional rating
 * filtering and the rating histogram / average computation. The
 * {@link ProductRepository} is kept as a collaborator for the existence check.
 */
@Service
@RequiredArgsConstructor
public class ProductReviewUseCaseImpl implements ProductReviewUseCase {

    private final ProductReviewRepository productReviewRepository;
    private final ProductRepository productRepo;
    private final ProductReviewJpaRepositoryAdapter reviewJpa;
    private final ProductReviewEntityMapper reviewEntityMapper;
    private final UserRepository userRepository;
    private final ReviewImageStore reviewImageStore;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    /** Lists approved reviews for a product with a rating histogram and average. */
    @Override
    @Transactional(readOnly = true)
    public ProductReviewPage list(UUID productId, int page, int size, Short minRating) {
        if (!productRepo.existsById(productId))
            throw new NotFoundException(CatalogErrorCode.PRODUCT_NOT_FOUND);
        PageRequest pr = PageRequest.of(page, Math.min(size, 50));
        Page<ProductReview> result = minRating != null && minRating > 0
                ? productReviewRepository.findApprovedByProductAndMinRating(productId, minRating, pr)
                : productReviewRepository.findApprovedByProduct(productId, pr);

        List<ProductReview> items = result.getContent();

        // Rating distribution histogram 5..1.
        Map<Integer, Long> dist = productReviewRepository.ratingDistribution(productId);
        for (int s = 1; s <= 5; s++)
            dist.putIfAbsent(s, 0L);
        long total = dist.values().stream().mapToLong(Long::longValue).sum();
        double avg = total == 0
                ? 0.0
                : dist.entrySet().stream().mapToDouble(e -> e.getKey() * e.getValue()).sum() / total;

        return ProductReviewPage.builder().items(items).page(page).size(pr.getPageSize())
                .totalElements(result.getTotalElements()).totalPages(result.getTotalPages()).distribution(dist)
                .averageRating(Math.round(avg * 10) / 10.0).build();
    }

    /**
     * No lleva {@code @Transactional}: las fotos se recodifican y se suben ANTES de abrir la transacción, para
     * no tener una conexión de la base retenida mientras se gasta CPU. Lo único transaccional es la
     * escritura ({@link #persist}).
     */
    @Override
    public ProductReview create(UUID productId, ProductReview review, UUID userId, List<byte[]> photos) {
        if (!productRepo.existsById(productId)) {
            throw new NotFoundException(CatalogErrorCode.PRODUCT_NOT_FOUND);
        }
        // Comprobación barata ANTES de tocar las fotos: un duplicado no cuesta CPU ni disco. La definitiva,
        // la que cubre la carrera de dos POST a la vez, se repite dentro de la transacción y bajo cerrojo.
        if (productReviewRepository.existsCustomerReview(productId, userId)) {
            throw alreadyExists();
        }
        List<StoredReviewImage> storedOnes = reviewImageStore.save(photos);
        return transactionTemplate.execute(status -> persist(productId, review, userId, storedOnes));
    }

    private ProductReview persist(UUID productId, ProductReview review, UUID userId,
            List<StoredReviewImage> storedOnes) {
        // Cerrojo por (producto, usuario) hasta el final de la transacción: dos POST simultáneos del mismo
        // usuario se serializan, y el segundo ve ya la reseña del primero. Sin índice único a propósito: en
        // PRE/PRO puede haber duplicados antiguos y la migración reventaría el arranque.
        jdbcTemplate.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {
        }, productId + ":" + userId);
        if (productReviewRepository.existsCustomerReview(productId, userId)) {
            throw alreadyExists();
        }
        ProductEntity product = productRepo.findById(productId)
                .orElseThrow(() -> new NotFoundException(CatalogErrorCode.PRODUCT_NOT_FOUND));
        // La reseña se ATA al usuario autenticado y el nombre/país los pone el SERVIDOR desde su perfil,
        // ignorando lo que venga en el cuerpo: si no, cualquiera podía firmar como "NexaPlatform Oficial"
        // (suplantación) y quedaban autopublicadas sin dueño.
        UserEntity author = userRepository.findById(userId)
                .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND));
        String authorName = author.getDisplayName() != null && !author.getDisplayName().isBlank()
                ? author.getDisplayName()
                : (author.getFirstName() != null && !author.getFirstName().isBlank()
                        ? author.getFirstName()
                        : StorefrontMessage.ANONYMOUS_REVIEWER.of(LocaleHolder.get()));
        short rating = (short) Math.clamp(review.getRating(), 1, 5);
        ProductReviewEntity entity = ProductReviewEntity.builder().product(product).user(author).authorName(authorName)
                .authorCountry(author.getCountry()).rating(rating).title(review.getTitle()).body(review.getBody())
                .language(review.getLanguage() != null && !review.getLanguage().isBlank()
                        ? review.getLanguage().toLowerCase()
                        : "es")
                // Escrita en la plataforma, no importada del proveedor. Sin compra verificada asociada aún.
                .helpfulCount(0).verifiedPurchase(false).source(ReviewSource.CUSTOMER).approved(true).build();
        for (int i = 0; i < storedOnes.size(); i++) {
            StoredReviewImage photo = storedOnes.get(i);
            entity.getImages().add(ProductReviewImageEntity.builder().review(entity).cdnUrl(photo.url())
                    .width(photo.width()).height(photo.height()).position(i).build());
        }
        ProductReviewEntity saved = reviewJpa.save(entity);
        recalcularValoracion(product);
        return reviewEntityMapper.toDomain(saved);
    }

    @Override
    @Transactional
    public ProductReview setApproved(UUID reviewId, boolean approved) {
        ProductReviewEntity entity = reviewJpa.findById(reviewId)
                .orElseThrow(() -> new NotFoundException(StorefrontErrorCode.REVIEW_NOT_FOUND));
        entity.setApproved(approved);
        ProductReviewEntity saved = reviewJpa.save(entity);
        recalcularValoracion(entity.getProduct());
        return reviewEntityMapper.toDomain(saved);
    }

    @Override
    @Transactional
    public void hideImage(UUID reviewId, UUID imageId) {
        ProductReviewEntity entity = reviewJpa.findById(reviewId)
                .orElseThrow(() -> new NotFoundException(StorefrontErrorCode.REVIEW_NOT_FOUND));
        ProductReviewImageEntity photo = entity.getImages().stream().filter(i -> imageId.equals(i.getId())).findFirst()
                .orElseThrow(() -> new NotFoundException(StorefrontErrorCode.REVIEW_IMAGE_NOT_FOUND));
        // Solo se marca: la fila queda y el objeto NO se borra del almacén. Lo nombra el hash del contenido y
        // puede compartirlo otra fila; borrarlo dejaría a esa otra apuntando a un objeto que no existe.
        photo.setHidden(true);
        reviewJpa.save(entity);
    }

    /** Recalcula media y contador del producto con SOLO las reseñas aprobadas. */
    private void recalcularValoracion(ProductEntity product) {
        Map<Integer, Long> dist = productReviewRepository.ratingDistribution(product.getId());
        long total = dist.values().stream().mapToLong(Long::longValue).sum();
        double avg = total == 0
                ? 0.0
                : dist.entrySet().stream().mapToDouble(e -> e.getKey() * e.getValue()).sum() / total;
        product.setReviewCount((int) total);
        product.setRating(BigDecimal.valueOf(Math.round(avg * 100) / 100.0));
        productRepo.save(product);
    }

    private static ConflictException alreadyExists() {
        return new ConflictException(ErrorCode.REVIEW_ALREADY_EXISTS);
    }
}
