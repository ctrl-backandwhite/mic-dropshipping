package com.nx036.dropshipping.storefront.application;

import com.nx036.dropshipping.catalog.domain.enums.ReviewSource;
import com.nx036.dropshipping.catalog.domain.model.ProductReview;
import com.nx036.dropshipping.catalog.domain.repository.ProductReviewRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductReviewEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductReviewImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.ProductReviewEntityMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductReviewJpaRepositoryAdapter;
import com.nx036.dropshipping.common.api.exception.ConflictException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.storefront.api.exception.ReviewImageException;
import com.nx036.dropshipping.storefront.application.usecase.impl.ProductReviewUseCaseImpl;
import com.nx036.dropshipping.storefront.domain.model.StoredReviewImage;
import com.nx036.dropshipping.storefront.domain.port.ReviewImageStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Crear y moderar reseñas. Hasta ahora {@code create} no tenía NINGUNA prueba. Qué se rompería en
 * producción: una reseña con fotos que se publica a medias (fila sin fotos, o fotos sin fila), una segunda
 * reseña del mismo usuario que infla la nota, o una reseña ocultada que sigue contando en la media.
 */
@DisplayName("Reseñas · crear con fotos y moderar")
class ProductReviewCreateTest {

    private final UUID productId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    private ProductReviewRepository domain;
    private ProductRepository products;
    private ProductReviewJpaRepositoryAdapter jpa;
    private ProductReviewEntityMapper mapper;
    private UserRepository users;
    private ReviewImageStore photos;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private ProductReviewUseCaseImpl useCase;
    private ProductEntity product;

    @BeforeEach
    void setUp() {
        domain = mock(ProductReviewRepository.class);
        products = mock(ProductRepository.class);
        jpa = mock(ProductReviewJpaRepositoryAdapter.class);
        mapper = mock(ProductReviewEntityMapper.class);
        users = mock(UserRepository.class);
        photos = mock(ReviewImageStore.class);
        jdbc = mock(JdbcTemplate.class);
        tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(i -> ((TransactionCallback<?>) i.getArgument(0)).doInTransaction(null));
        useCase = new ProductReviewUseCaseImpl(domain, products, jpa, mapper, users, photos, jdbc, tx);

        product = new ProductEntity();
        product.setId(productId);
        when(products.existsById(productId)).thenReturn(true);
        when(products.findById(productId)).thenReturn(Optional.of(product));
        UserEntity author = UserEntity.builder().displayName("Ana").country("ES").build();
        when(users.findById(userId)).thenReturn(Optional.of(author));
        when(jpa.save(any(ProductReviewEntity.class))).thenAnswer(i -> i.getArgument(0));
        when(mapper.toDomain(any())).thenAnswer(i -> ProductReview.builder().build());
        when(domain.ratingDistribution(productId)).thenReturn(new HashMap<>(Map.of(5, 1L)));
    }

    private ProductReview peticion() {
        return ProductReview.builder().rating((short) 5).title("Bien").body("Muy bien").language("es").build();
    }

    @Test
    @DisplayName("sin fotos: nace CUSTOMER y aprobada, a nombre del perfil, y recalcula la nota")
    void sinFotos() {
        when(photos.save(List.of())).thenReturn(List.of());

        useCase.create(productId, peticion(), userId, List.of());

        ArgumentCaptor<ProductReviewEntity> stored = ArgumentCaptor.forClass(ProductReviewEntity.class);
        verify(jpa).save(stored.capture());
        assertThat(stored.getValue().getSource()).isEqualTo(ReviewSource.CUSTOMER);
        assertThat(stored.getValue().isApproved()).isTrue();
        assertThat(stored.getValue().getAuthorName()).isEqualTo("Ana");
        assertThat(stored.getValue().getImages()).isEmpty();
        assertThat(product.getReviewCount()).isEqualTo(1);
        assertThat(product.getRating()).isEqualByComparingTo("5.00");
    }

    @Test
    @DisplayName("con 4 fotos: las cuatro filas, por orden y con sus medidas")
    void withFourPhotos() {
        List<byte[]> raw = List.of(new byte[]{1}, new byte[]{2}, new byte[]{3}, new byte[]{4});
        List<StoredReviewImage> storedOnes = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            storedOnes.add(new StoredReviewImage("https://cdn/f" + i + ".webp", 800 + i, 600));
        }
        when(photos.save(raw)).thenReturn(storedOnes);

        useCase.create(productId, peticion(), userId, raw);

        ArgumentCaptor<ProductReviewEntity> stored = ArgumentCaptor.forClass(ProductReviewEntity.class);
        verify(jpa).save(stored.capture());
        List<ProductReviewImageEntity> rows = stored.getValue().getImages();
        assertThat(rows).hasSize(4);
        assertThat(rows).extracting(ProductReviewImageEntity::getPosition).containsExactly(0, 1, 2, 3);
        assertThat(rows).extracting(ProductReviewImageEntity::getCdnUrl).containsExactly("https://cdn/f0.webp",
                "https://cdn/f1.webp", "https://cdn/f2.webp", "https://cdn/f3.webp");
        assertThat(rows.get(3).getWidth()).isEqualTo(803);
        assertThat(rows).allMatch(f -> !f.isHidden() && f.getReview() == stored.getValue());
    }

    @Test
    @DisplayName("si una foto se rechaza no se crea la reseña")
    void invalidPhotoCreatesNoReview() {
        when(photos.save(any())).thenThrow(ReviewImageException.invalid("no es imagen"));

        assertThatThrownBy(() -> useCase.create(productId, peticion(), userId, List.of(new byte[]{1})))
                .isInstanceOfSatisfying(ReviewImageException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
        verify(jpa, never()).save(any());
        verify(products, never()).save(any());
    }

    @Test
    @DisplayName("almacén caído: 503 y ninguna fila")
    void storageDown() {
        when(photos.save(any())).thenThrow(ReviewImageException.unavailable());

        assertThatThrownBy(() -> useCase.create(productId, peticion(), userId, List.of(new byte[]{1})))
                .isInstanceOfSatisfying(ReviewImageException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        verify(jpa, never()).save(any());
    }

    @Test
    @DisplayName("una reseña por usuario y producto: la segunda es 409 REVIEW_ALREADY_EXISTS y no toca las fotos")
    void secondReviewFromTheSameUser() {
        when(domain.existsCustomerReview(productId, userId)).thenReturn(true);

        assertThatThrownBy(() -> useCase.create(productId, peticion(), userId, List.of(new byte[]{1})))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.getCode()).isEqualTo("REVIEW_ALREADY_EXISTS"));
        // Rechazada ANTES de recodificar nada: un duplicado no cuesta CPU ni disco.
        verifyNoInteractions(photos);
        verify(jpa, never()).save(any());
    }

    @Test
    @DisplayName("la carrera de dos POST: la comprobación se repite DENTRO de la transacción, bajo cerrojo")
    void raceOfTwoRequests() {
        // Fuera de la transacción aún no había reseña; cuando el otro POST confirma, dentro SÍ.
        when(domain.existsCustomerReview(productId, userId)).thenReturn(false, true);

        assertThatThrownBy(() -> useCase.create(productId, peticion(), userId, List.of())).isInstanceOfSatisfying(
                ConflictException.class, e -> assertThat(e.getCode()).isEqualTo("REVIEW_ALREADY_EXISTS"));
        verify(jdbc).query(Mockito.contains("pg_advisory_xact_lock"),
                any(org.springframework.jdbc.core.RowCallbackHandler.class), any(Object[].class));
        verify(jpa, never()).save(any());
    }

    @Test
    @DisplayName("producto inexistente: 404 sin tocar las fotos")
    void nonexistentProduct() {
        UUID other = UUID.randomUUID();
        when(products.existsById(other)).thenReturn(false);
        assertThatThrownBy(() -> useCase.create(other, peticion(), userId, List.of()))
                .isInstanceOf(NotFoundException.class);
        verifyNoInteractions(photos);
    }

    @Test
    @DisplayName("ocultar una reseña la saca de la media y del contador del producto")
    void hidingReviewRecalculates() {
        UUID reviewId = UUID.randomUUID();
        ProductReviewEntity entity = ProductReviewEntity.builder().product(product).rating((short) 1).approved(true)
                .build();
        product.setReviewCount(2);
        product.setRating(new BigDecimal("3.00"));
        when(jpa.findById(reviewId)).thenReturn(Optional.of(entity));
        // Tras ocultar la de 1 estrella solo queda una de 5.
        when(domain.ratingDistribution(productId)).thenReturn(new HashMap<>(Map.of(5, 1L)));
        product.setId(productId);

        useCase.setApproved(reviewId, false);

        assertThat(entity.isApproved()).isFalse();
        assertThat(product.getReviewCount()).isEqualTo(1);
        assertThat(product.getRating()).isEqualByComparingTo("5.00");
        verify(products).save(product);
    }

    @Test
    @DisplayName("ocultar una foto solo marca hidden: ni borra la fila ni toca el almacén")
    void hidePhoto() {
        UUID reviewId = UUID.randomUUID();
        UUID photoId = UUID.randomUUID();
        ProductReviewEntity entity = ProductReviewEntity.builder().product(product).rating((short) 5).build();
        ProductReviewImageEntity photo = ProductReviewImageEntity.builder().review(entity).cdnUrl("https://cdn/a.webp")
                .build();
        photo.setId(photoId);
        entity.getImages().add(photo);
        when(jpa.findById(reviewId)).thenReturn(Optional.of(entity));

        useCase.hideImage(reviewId, photoId);

        assertThat(photo.isHidden()).isTrue();
        assertThat(entity.getImages()).hasSize(1);
        verify(jpa).save(entity);
        verifyNoInteractions(photos);
    }

    @Test
    @DisplayName("ocultar una foto que no es de esa reseña: 404")
    void someoneElsesPhoto() {
        UUID reviewId = UUID.randomUUID();
        ProductReviewEntity entity = ProductReviewEntity.builder().product(product).rating((short) 5).build();
        when(jpa.findById(reviewId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> useCase.hideImage(reviewId, UUID.randomUUID())).isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("moderar una reseña que no existe: 404")
    void nonexistentReview() {
        when(jpa.findById(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> useCase.setApproved(UUID.randomUUID(), false)).isInstanceOf(NotFoundException.class);
    }
}
