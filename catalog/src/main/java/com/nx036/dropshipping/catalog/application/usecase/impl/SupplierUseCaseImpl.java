package com.nx036.dropshipping.catalog.application.usecase.impl;

import com.nx036.dropshipping.catalog.application.usecase.SupplierUseCase;
import com.nx036.dropshipping.catalog.domain.enums.CatalogErrorCode;
import com.nx036.dropshipping.catalog.domain.model.Supplier;
import com.nx036.dropshipping.catalog.domain.repository.SupplierRepository;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.SupplierIndexer;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.SupplierSearchService;
import com.nx036.dropshipping.catalog.infrastructure.integration.search.SupplierSearchService.IndexedSupplier;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.mapper.SupplierEntityMapper;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.application.service.PageSizeLimit;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Admin Suppliers use case. Operates on the {@link Supplier} model and delegates
 * persistence to the domain port. Holds the logic that used to live in
 * {@code AdminSupplierService}: listing with cached product counts and
 * rating-derived KPIs, plus the verified / trustPass toggles.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SupplierUseCaseImpl implements SupplierUseCase {

    private final SupplierRepository supplierRepository;
    private final SupplierIndexer supplierIndexer;
    private final SupplierSearchService supplierSearchService;
    private final SupplierEntityMapper supplierEntityMapper;
    // Infra JPA repo (FQN: coexiste con el puerto de dominio del mismo nombre simple) — usado SOLO para
    // el fallback SQL paginado (Pageable) cuando OpenSearch no responde.
    private final com.nx036.dropshipping.catalog.infrastructure.persistence.repository.SupplierRepository jpaSupplierRepository;

    @PersistenceContext
    private EntityManager em;

    @Override
    @Transactional(readOnly = true)
    public List<Supplier> findAll() {
        Map<UUID, Long> productCount = productCountBySupplier();
        return supplierRepository.findAll().stream()
                .map(s -> enrichKpis(s.withProductCount(productCount.getOrDefault(s.getId(), 0L)))).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public SupplierPage pageAdmin(String q, String country, Boolean verified, int page, int requested) {
        int size = PageSizeLimit.clamp(requested);
        // Primario: OpenSearch (índice `suppliers`, orden createdAt desc, productCount embebido).
        Optional<SupplierSearchService.IndexedPage> idx = supplierSearchService.pageFromIndex(q, country, verified,
                page, size);
        if (idx.isPresent()) {
            List<Supplier> items = idx.get().items().stream().map(this::fromIndex).map(this::enrichKpis).toList();
            return new SupplierPage(items, page, size, idx.get().total());
        }
        // Fallback: consulta SQL paginada (Pageable) ordenada por createdAt desc.
        Page<SupplierEntity> p = jpaSupplierRepository
                .findAll(PageRequest.of(Math.max(0, page), size, Sort.by(Sort.Direction.DESC, "createdAt")));
        Map<UUID, Long> counts = productCountBySupplier();
        List<Supplier> items = p.getContent().stream().map(supplierEntityMapper::toDomain)
                .map(s -> enrichKpis(s.withProductCount(counts.getOrDefault(s.getId(), 0L)))).toList();
        return new SupplierPage(items, page, size, p.getTotalElements());
    }

    /** Rellena los KPIs derivados de la valoración (mismo cálculo para la lista completa y la paginada). */
    private Supplier enrichKpis(Supplier s) {
        BigDecimal rating = s.getRating() != null ? s.getRating() : BigDecimal.valueOf(4.0);
        double r = rating.doubleValue();
        long onTimePct = Math.round(Math.min(99.5, 60 + r * 8)); // r=4.0 -> 92, r=5.0 -> 99
        double defectRate = Math.round((5.0 - r) * 80) / 100.0; // r=5.0 -> 0.0, r=4.0 -> 0.8
        // Tramos por valoración: excelente (>= 4,7), buena (>= 4,3) y el resto.
        int responseHours = byRating(r, 4, 12, 24);
        int leadTimeDays = byRating(r, 3, 7, 14);
        return s.withOnTimePct(onTimePct).withDefectRate(defectRate).withResponseHours(responseHours)
                .withLeadTimeDays(leadTimeDays);
    }

    /**
     * Valor según el tramo en que cae la valoración del proveedor: excelente (>= 4,7), buena (>= 4,3) o
     * el resto. Los umbrales son los mismos para todos los indicadores, así que vivir en un solo sitio
     * evita que se desincronicen.
     */
    private static int byRating(double rating, int excellent, int good, int rest) {
        if (rating >= 4.7) {
            return excellent;
        }
        return rating >= 4.3 ? good : rest;
    }

    /** Reconstruye el modelo de dominio desde una fila del índice OpenSearch (sin tocar la BD). */
    private Supplier fromIndex(IndexedSupplier i) {
        return Supplier.builder().id(i.id()).externalId(i.externalId()).name(i.name()).nameZh(i.nameZh())
                .country(i.country()).city(i.city()).rating(i.rating()).yearsActive(i.yearsActive())
                .verified(i.verified()).trustPass(i.trustPass()).productCount(i.productCount()).build();
    }

    /**
     * DROP-585: alterna el flag {@code verified} del proveedor desde el panel
     * admin.
     */
    @Override
    @Transactional
    public Supplier toggleVerified(UUID id) {
        Supplier s = getById(id);
        s.setVerified(!s.isVerified());
        Supplier updated = supplierRepository.update(s);
        supplierIndexer.indexSupplier(id);
        return updated;
    }

    @Override
    @Transactional
    public Supplier setVerified(UUID id, boolean verified) {
        Supplier s = getById(id);
        s.setVerified(verified);
        Supplier updated = supplierRepository.update(s);
        supplierIndexer.indexSupplier(id);
        return updated;
    }

    @Override
    @Transactional
    public Supplier toggleTrustPass(UUID id) {
        Supplier s = getById(id);
        s.setTrustPass(!s.isTrustPass());
        Supplier updated = supplierRepository.update(s);
        supplierIndexer.indexSupplier(id);
        return updated;
    }

    private Supplier getById(UUID id) {
        Supplier model = supplierRepository.getById(id);
        if (Objects.isNull(model)) {
            throw new NotFoundException(CatalogErrorCode.SUPPLIER_NOT_FOUND);
        }
        return model;
    }

    private Map<UUID, Long> productCountBySupplier() {
        @SuppressWarnings("unchecked")
        List<Object[]> counts = em.createQuery(
                "SELECT p.supplier.id, COUNT(p) FROM ProductEntity p WHERE p.supplier IS NOT NULL GROUP BY p.supplier.id")
                .getResultList();
        Map<UUID, Long> productCount = new HashMap<>();
        for (Object[] row : counts)
            productCount.put((UUID) row[0], (Long) row[1]);
        return productCount;
    }

    @Override
    @Transactional
    public Supplier create(Supplier model) {
        if (model.getName() == null || model.getName().isBlank()) {
            throw new BusinessException(CatalogErrorCode.SUPPLIER_NAME_REQUIRED);
        }
        model.setId(null);
        model.setSource(model.getSource() != null ? model.getSource() : "manual");
        if (model.getExternalId() == null || model.getExternalId().isBlank()) {
            model.setExternalId("manual-" + UUID.randomUUID().toString().substring(0, 8));
        }
        if (model.getCountry() == null || model.getCountry().isBlank()) {
            model.setCountry("CN");
        }
        Supplier saved = supplierRepository.save(model);
        supplierIndexer.indexSupplier(saved.getId());
        log.info("::> [SUPPLIER] Created id={}", saved.getId());
        return saved;
    }

    @Override
    @Transactional
    public Supplier update(UUID id, Supplier model) {
        Supplier existing = supplierRepository.getById(id);
        if (Objects.isNull(existing)) {
            throw new NotFoundException(CatalogErrorCode.SUPPLIER_NOT_FOUND);
        }
        if (model.getName() != null && !model.getName().isBlank())
            existing.setName(model.getName());
        if (model.getNameZh() != null)
            existing.setNameZh(model.getNameZh());
        if (model.getCountry() != null && !model.getCountry().isBlank())
            existing.setCountry(model.getCountry());
        if (model.getCity() != null)
            existing.setCity(model.getCity());
        if (model.getRating() != null)
            existing.setRating(model.getRating());
        if (model.getYearsActive() != null)
            existing.setYearsActive(model.getYearsActive());
        if (model.getProfileUrl() != null)
            existing.setProfileUrl(model.getProfileUrl());
        existing.setVerified(model.isVerified());
        existing.setTrustPass(model.isTrustPass());
        Supplier updated = supplierRepository.update(existing);
        supplierIndexer.indexSupplier(id);
        return updated;
    }

    @Override
    @Transactional
    public void delete(UUID id) {
        Supplier existing = supplierRepository.getById(id);
        if (Objects.isNull(existing)) {
            throw new NotFoundException(CatalogErrorCode.SUPPLIER_NOT_FOUND);
        }
        Long products = em.createQuery("SELECT count(p) FROM ProductEntity p WHERE p.supplier.id = :id", Long.class)
                .setParameter("id", id).getSingleResult();
        if (products != null && products > 0) {
            throw new BusinessException(CatalogErrorCode.SUPPLIER_HAS_PRODUCTS, products);
        }
        supplierRepository.delete(id);
        supplierIndexer.deleteFromIndex(id);
        log.info("::> [SUPPLIER] Deleted id={}", id);
    }

}
