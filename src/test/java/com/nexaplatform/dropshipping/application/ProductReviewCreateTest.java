package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.exception.ConflictException;
import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.api.exception.ReviewImageException;
import com.nexaplatform.dropshipping.application.usecase.impl.ProductReviewUseCaseImpl;
import com.nexaplatform.dropshipping.domain.enums.ReviewSource;
import com.nexaplatform.dropshipping.domain.model.ProductReview;
import com.nexaplatform.dropshipping.domain.model.StoredReviewImage;
import com.nexaplatform.dropshipping.domain.port.ReviewImageStore;
import com.nexaplatform.dropshipping.domain.repository.ProductReviewRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductReviewEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductReviewImageEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.UserEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.mapper.ProductReviewEntityMapper;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductReviewJpaRepositoryAdapter;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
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

    private ProductReviewRepository dominio;
    private ProductRepository productos;
    private ProductReviewJpaRepositoryAdapter jpa;
    private ProductReviewEntityMapper mapeador;
    private UserRepository usuarios;
    private ReviewImageStore fotos;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private ProductReviewUseCaseImpl useCase;
    private ProductEntity producto;

    @BeforeEach
    void montar() {
        dominio = mock(ProductReviewRepository.class);
        productos = mock(ProductRepository.class);
        jpa = mock(ProductReviewJpaRepositoryAdapter.class);
        mapeador = mock(ProductReviewEntityMapper.class);
        usuarios = mock(UserRepository.class);
        fotos = mock(ReviewImageStore.class);
        jdbc = mock(JdbcTemplate.class);
        tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(i -> ((TransactionCallback<?>) i.getArgument(0)).doInTransaction(null));
        useCase = new ProductReviewUseCaseImpl(dominio, productos, jpa, mapeador, usuarios, fotos, jdbc, tx);

        producto = new ProductEntity();
        producto.setId(productId);
        when(productos.existsById(productId)).thenReturn(true);
        when(productos.findById(productId)).thenReturn(Optional.of(producto));
        UserEntity autor = UserEntity.builder().displayName("Ana").country("ES").build();
        when(usuarios.findById(userId)).thenReturn(Optional.of(autor));
        when(jpa.save(any(ProductReviewEntity.class))).thenAnswer(i -> i.getArgument(0));
        when(mapeador.toDomain(any())).thenAnswer(i -> ProductReview.builder().build());
        when(dominio.ratingDistribution(productId)).thenReturn(new HashMap<>(Map.of(5, 1L)));
    }

    private ProductReview peticion() {
        return ProductReview.builder().rating((short) 5).title("Bien").body("Muy bien").language("es").build();
    }

    @Test
    @DisplayName("sin fotos: nace CUSTOMER y aprobada, a nombre del perfil, y recalcula la nota")
    void sinFotos() {
        when(fotos.guardar(List.of())).thenReturn(List.of());

        useCase.create(productId, peticion(), userId, List.of());

        ArgumentCaptor<ProductReviewEntity> guardada = ArgumentCaptor.forClass(ProductReviewEntity.class);
        verify(jpa).save(guardada.capture());
        assertThat(guardada.getValue().getSource()).isEqualTo(ReviewSource.CUSTOMER);
        assertThat(guardada.getValue().isApproved()).isTrue();
        assertThat(guardada.getValue().getAuthorName()).isEqualTo("Ana");
        assertThat(guardada.getValue().getImages()).isEmpty();
        assertThat(producto.getReviewCount()).isEqualTo(1);
        assertThat(producto.getRating()).isEqualByComparingTo("5.00");
    }

    @Test
    @DisplayName("con 4 fotos: las cuatro filas, por orden y con sus medidas")
    void conCuatroFotos() {
        List<byte[]> brutas = List.of(new byte[]{1}, new byte[]{2}, new byte[]{3}, new byte[]{4});
        List<StoredReviewImage> guardadas = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            guardadas.add(new StoredReviewImage("https://cdn/f" + i + ".webp", 800 + i, 600));
        }
        when(fotos.guardar(brutas)).thenReturn(guardadas);

        useCase.create(productId, peticion(), userId, brutas);

        ArgumentCaptor<ProductReviewEntity> guardada = ArgumentCaptor.forClass(ProductReviewEntity.class);
        verify(jpa).save(guardada.capture());
        List<ProductReviewImageEntity> filas = guardada.getValue().getImages();
        assertThat(filas).hasSize(4);
        assertThat(filas).extracting(ProductReviewImageEntity::getPosition).containsExactly(0, 1, 2, 3);
        assertThat(filas).extracting(ProductReviewImageEntity::getCdnUrl).containsExactly("https://cdn/f0.webp",
                "https://cdn/f1.webp", "https://cdn/f2.webp", "https://cdn/f3.webp");
        assertThat(filas.get(3).getWidth()).isEqualTo(803);
        assertThat(filas).allMatch(f -> !f.isHidden() && f.getReview() == guardada.getValue());
    }

    @Test
    @DisplayName("si una foto se rechaza no se crea la reseña")
    void fotoInvalidaNoCreaResena() {
        when(fotos.guardar(any())).thenThrow(ReviewImageException.invalid("no es imagen"));

        assertThatThrownBy(() -> useCase.create(productId, peticion(), userId, List.of(new byte[]{1})))
                .isInstanceOfSatisfying(ReviewImageException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
        verify(jpa, never()).save(any());
        verify(productos, never()).save(any());
    }

    @Test
    @DisplayName("almacén caído: 503 y ninguna fila")
    void almacenCaido() {
        when(fotos.guardar(any())).thenThrow(ReviewImageException.unavailable());

        assertThatThrownBy(() -> useCase.create(productId, peticion(), userId, List.of(new byte[]{1})))
                .isInstanceOfSatisfying(ReviewImageException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        verify(jpa, never()).save(any());
    }

    @Test
    @DisplayName("una reseña por usuario y producto: la segunda es 409 REVIEW_ALREADY_EXISTS y no toca las fotos")
    void segundaResenaDelMismoUsuario() {
        when(dominio.existsCustomerReview(productId, userId)).thenReturn(true);

        assertThatThrownBy(() -> useCase.create(productId, peticion(), userId, List.of(new byte[]{1})))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.getCode()).isEqualTo("REVIEW_ALREADY_EXISTS"));
        // Rechazada ANTES de recodificar nada: un duplicado no cuesta CPU ni disco.
        verifyNoInteractions(fotos);
        verify(jpa, never()).save(any());
    }

    @Test
    @DisplayName("la carrera de dos POST: la comprobación se repite DENTRO de la transacción, bajo cerrojo")
    void carreraDeDosPeticiones() {
        // Fuera de la transacción aún no había reseña; cuando el otro POST confirma, dentro SÍ.
        when(dominio.existsCustomerReview(productId, userId)).thenReturn(false, true);

        assertThatThrownBy(() -> useCase.create(productId, peticion(), userId, List.of())).isInstanceOfSatisfying(
                ConflictException.class, e -> assertThat(e.getCode()).isEqualTo("REVIEW_ALREADY_EXISTS"));
        verify(jdbc).query(Mockito.contains("pg_advisory_xact_lock"),
                any(org.springframework.jdbc.core.RowCallbackHandler.class), any(Object[].class));
        verify(jpa, never()).save(any());
    }

    @Test
    @DisplayName("producto inexistente: 404 sin tocar las fotos")
    void productoInexistente() {
        UUID otro = UUID.randomUUID();
        when(productos.existsById(otro)).thenReturn(false);
        assertThatThrownBy(() -> useCase.create(otro, peticion(), userId, List.of()))
                .isInstanceOf(NotFoundException.class);
        verifyNoInteractions(fotos);
    }

    @Test
    @DisplayName("ocultar una reseña la saca de la media y del contador del producto")
    void ocultarResenaRecalcula() {
        UUID resenaId = UUID.randomUUID();
        ProductReviewEntity entidad = ProductReviewEntity.builder().product(producto).rating((short) 1).approved(true)
                .build();
        producto.setReviewCount(2);
        producto.setRating(new BigDecimal("3.00"));
        when(jpa.findById(resenaId)).thenReturn(Optional.of(entidad));
        // Tras ocultar la de 1 estrella solo queda una de 5.
        when(dominio.ratingDistribution(productId)).thenReturn(new HashMap<>(Map.of(5, 1L)));
        producto.setId(productId);

        useCase.setApproved(resenaId, false);

        assertThat(entidad.isApproved()).isFalse();
        assertThat(producto.getReviewCount()).isEqualTo(1);
        assertThat(producto.getRating()).isEqualByComparingTo("5.00");
        verify(productos).save(producto);
    }

    @Test
    @DisplayName("ocultar una foto solo marca hidden: ni borra la fila ni toca el almacén")
    void ocultarFoto() {
        UUID resenaId = UUID.randomUUID();
        UUID fotoId = UUID.randomUUID();
        ProductReviewEntity entidad = ProductReviewEntity.builder().product(producto).rating((short) 5).build();
        ProductReviewImageEntity foto = ProductReviewImageEntity.builder().review(entidad).cdnUrl("https://cdn/a.webp")
                .build();
        foto.setId(fotoId);
        entidad.getImages().add(foto);
        when(jpa.findById(resenaId)).thenReturn(Optional.of(entidad));

        useCase.hideImage(resenaId, fotoId);

        assertThat(foto.isHidden()).isTrue();
        assertThat(entidad.getImages()).hasSize(1);
        verify(jpa).save(entidad);
        verifyNoInteractions(fotos);
    }

    @Test
    @DisplayName("ocultar una foto que no es de esa reseña: 404")
    void fotoAjena() {
        UUID resenaId = UUID.randomUUID();
        ProductReviewEntity entidad = ProductReviewEntity.builder().product(producto).rating((short) 5).build();
        when(jpa.findById(resenaId)).thenReturn(Optional.of(entidad));

        assertThatThrownBy(() -> useCase.hideImage(resenaId, UUID.randomUUID())).isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("moderar una reseña que no existe: 404")
    void resenaInexistente() {
        when(jpa.findById(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> useCase.setApproved(UUID.randomUUID(), false)).isInstanceOf(NotFoundException.class);
    }
}
