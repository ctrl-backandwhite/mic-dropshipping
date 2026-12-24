package com.nx036.dropshipping.pricing.api.controller;

import com.nx036.dropshipping.catalog.domain.enums.CatalogErrorCode;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductGroupEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductGroupMemberEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductGroupMemberRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductGroupRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.common.api.exception.ArgumentException;
import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.infrastructure.cache.CrossReplicaPriceInvalidation;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRICING_AMOUNT;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_DETAIL;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_LIST;
import static com.nx036.dropshipping.common.infrastructure.cache.CacheNames.CACHE_PRODUCT_SUMMARY;

/**
 * Admin CRUD for product groups (collections of products that share a margin rule via the
 * PRODUCT_GROUP scope). Mutations evict the pricing/product caches and the margin-rule cache so a
 * group change is reflected in prices immediately, across every currency (margin is applied in USD).
 */
@RestController
@RequestMapping("/api/admin/product-groups")
@RequiredArgsConstructor
public class AdminProductGroupController {

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.
    private static final String DESCRIPTION = "description";
    private static final String ACTIVE = "active";

    private final ProductGroupRepository groupRepository;
    private final ProductGroupMemberRepository memberRepository;
    private final ProductRepository productRepository;
    private final MarginService marginService;
    /** Un grupo cambia qué regla de margen aplica: las demás réplicas deben enterarse tras el commit. */
    private final CrossReplicaPriceInvalidation invalidation;

    @GetMapping
    @Transactional(readOnly = true)
    public List<Map<String, Object>> list() {
        return groupRepository.findAllByOrderByNameAsc().stream().map(this::toMap).toList();
    }

    @PostMapping
    @Transactional
    @Caching(evict = {@CacheEvict(value = CACHE_PRICING_AMOUNT, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_DETAIL, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_SUMMARY, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_LIST, allEntries = true)})
    public ResponseEntity<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        ProductGroupEntity e = new ProductGroupEntity();
        apply(e, body);
        if (e.getName() == null || e.getName().isBlank()) {
            throw new BusinessException(CatalogErrorCode.PRODUCT_GROUP_NAME_REQUIRED);
        }
        marginService.invalidateCache();
        invalidation.invalidateEverywhereAfterCommit();
        return ResponseEntity.ok(toMap(groupRepository.save(e)));
    }

    @PutMapping("/{id}")
    @Transactional
    @Caching(evict = {@CacheEvict(value = CACHE_PRICING_AMOUNT, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_DETAIL, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_SUMMARY, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_LIST, allEntries = true)})
    public ResponseEntity<Map<String, Object>> update(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        ProductGroupEntity e = groupRepository.findById(id)
                .orElseThrow(() -> new NotFoundException(CatalogErrorCode.PRODUCT_GROUP_NOT_FOUND));
        apply(e, body);
        marginService.invalidateCache();
        invalidation.invalidateEverywhereAfterCommit();
        return ResponseEntity.ok(toMap(groupRepository.save(e)));
    }

    @DeleteMapping("/{id}")
    @Transactional
    @Caching(evict = {@CacheEvict(value = CACHE_PRICING_AMOUNT, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_DETAIL, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_SUMMARY, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_LIST, allEntries = true)})
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        memberRepository.deleteByIdGroupId(id);
        groupRepository.deleteById(id);
        marginService.invalidateCache();
        invalidation.invalidateEverywhereAfterCommit();
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/members")
    @Transactional(readOnly = true)
    public List<Map<String, Object>> members(@PathVariable UUID id) {
        List<UUID> ids = memberRepository.findProductIdsByGroupId(id);
        return productRepository.findAllById(ids).stream().map(this::productSummary).toList();
    }

    @PostMapping("/{id}/members")
    @Transactional
    @Caching(evict = {@CacheEvict(value = CACHE_PRICING_AMOUNT, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_DETAIL, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_SUMMARY, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_LIST, allEntries = true)})
    @SuppressWarnings("unchecked")
    public ResponseEntity<Map<String, Object>> addMembers(@PathVariable UUID id,
            @RequestBody Map<String, Object> body) {
        if (groupRepository.findById(id).isEmpty()) {
            throw new NotFoundException(CatalogErrorCode.PRODUCT_GROUP_NOT_FOUND);
        }
        Object raw = body.get("productIds");
        int added = 0;
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                UUID productId = parseProductId(o);
                if (!memberRepository.existsByIdGroupIdAndIdProductId(id, productId)
                        && productRepository.existsById(productId)) {
                    memberRepository.save(new ProductGroupMemberEntity(new ProductGroupMemberEntity.Id(id, productId)));
                    added++;
                }
            }
        }
        marginService.invalidateCache();
        invalidation.invalidateEverywhereAfterCommit();
        return ResponseEntity.ok(Map.of("added", added));
    }

    /**
     * Identificador de producto tal y como llega en el cuerpo (JSON libre, sin DTO).
     *
     * <p>{@code UUID.fromString} lanza IllegalArgumentException, que sale como 500: un id mal escrito es
     * culpa de quien llama, no del servidor.
     */
    private static UUID parseProductId(Object raw) {
        try {
            return UUID.fromString(String.valueOf(raw).trim());
        } catch (IllegalArgumentException e) {
            throw new ArgumentException(CatalogErrorCode.PRODUCT_ID_INVALID, raw);
        }
    }

    @DeleteMapping("/{id}/members/{productId}")
    @Transactional
    @Caching(evict = {@CacheEvict(value = CACHE_PRICING_AMOUNT, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_DETAIL, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_SUMMARY, allEntries = true),
            @CacheEvict(value = CACHE_PRODUCT_LIST, allEntries = true)})
    public ResponseEntity<Void> removeMember(@PathVariable UUID id, @PathVariable UUID productId) {
        memberRepository.deleteByIdGroupIdAndIdProductId(id, productId);
        marginService.invalidateCache();
        invalidation.invalidateEverywhereAfterCommit();
        return ResponseEntity.noContent().build();
    }

    private void apply(ProductGroupEntity e, Map<String, Object> b) {
        if (b.get("name") != null) {
            e.setName(b.get("name").toString().trim());
        }
        if (b.containsKey(DESCRIPTION)) {
            e.setDescription(b.get(DESCRIPTION) != null && !b.get(DESCRIPTION).toString().isBlank()
                    ? b.get(DESCRIPTION).toString()
                    : null);
        }
        if (b.get(ACTIVE) != null) {
            e.setActive(Boolean.parseBoolean(b.get(ACTIVE).toString()));
        }
    }

    private Map<String, Object> toMap(ProductGroupEntity e) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", e.getId());
        m.put("name", e.getName());
        m.put(DESCRIPTION, e.getDescription());
        m.put(ACTIVE, e.isActive());
        m.put("memberCount", memberRepository.countByIdGroupId(e.getId()));
        return m;
    }

    private Map<String, Object> productSummary(ProductEntity p) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", p.getId());
        m.put("title", p.getTitleZh() != null ? p.getTitleZh() : p.getSlug());
        m.put("slug", p.getSlug());
        return m;
    }
}
