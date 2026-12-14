package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.domain.enums.ProductStatus;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA adapter backing the {@code ProductRepository} domain port.
 * Carries the legacy derived finders and {@code @Query} definitions copied from
 * the legacy {@code ProductRepository} so the use case keeps identical SQL/index
 * coverage (storefront search, trend listings, detail entity-graphs).
 */
public interface ProductJpaRepositoryAdapter extends JpaRepository<ProductEntity, UUID> {

    Optional<ProductEntity> findBySlug(String slug);

    Optional<ProductEntity> findBySourceAndExternalId(String source, String externalId);

    /** Resolución de SKU/external id sin saber la fuente — útil para inbound webhooks de tiendas. */
    Optional<ProductEntity> findFirstByExternalId(String externalId);

    @EntityGraph(attributePaths = {"supplier", "category"})
    Optional<ProductEntity> findWithDetailsBySlug(String slug);

    @EntityGraph(attributePaths = {"supplier", "category"})
    Optional<ProductEntity> findWithDetailsById(UUID id);

    Page<ProductEntity> findByStatus(ProductStatus status, Pageable pageable);

    // Filtro de escaparate: solo productos con al menos UNA imagen ya espejada a nuestro storage
    // (cdn_url no nulo). Así garantizamos que lo que se lista SIEMPRE renderiza una imagen y se
    // ocultan los productos sin imagen utilizable, sin borrarlos: el admin los sigue viendo y, en
    // cuanto se les espeje una imagen, reaparecen solos en el escaparate.
    @Query("""
            SELECT p FROM ProductEntity p
            WHERE p.status = :status
              AND EXISTS (SELECT 1 FROM ProductImageEntity i WHERE i.product = p AND i.cdnUrl IS NOT NULL)
              AND (p.category IS NULL OR p.category.id NOT IN :#{@categoriasOcultasEnLaApp.idsParaConsulta()})
            ORDER BY p.trendScore DESC NULLS LAST
            """)
    Page<ProductEntity> findTopByTrendScore(@Param("status") ProductStatus status, Pageable pageable);

    @Query("""
            SELECT p FROM ProductEntity p
            WHERE p.status = :status AND p.category.id = :categoryId
              AND EXISTS (SELECT 1 FROM ProductImageEntity i WHERE i.product = p AND i.cdnUrl IS NOT NULL)
              AND (p.category IS NULL OR p.category.id NOT IN :#{@categoriasOcultasEnLaApp.idsParaConsulta()})
            ORDER BY p.trendScore DESC NULLS LAST
            """)
    Page<ProductEntity> findByCategoryOrderByTrend(@Param("categoryId") UUID categoryId,
            @Param("status") ProductStatus status, Pageable pageable);
}
