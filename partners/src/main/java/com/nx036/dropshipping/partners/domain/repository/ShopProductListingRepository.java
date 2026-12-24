package com.nx036.dropshipping.partners.domain.repository;

import com.nx036.dropshipping.common.domain.repository.BaseRepository;
import com.nx036.dropshipping.partners.domain.model.ShopProductListing;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Domain repository port for the {@link ShopProductListing} sub-entity of the
 * {@link com.nx036.dropshipping.partners.domain.model.ShopConnection} aggregate.
 * Implemented by an infrastructure adapter bridging to Spring Data JPA. Distinct
 * from the legacy Spring Data interface in {@code infrastructure.persistence.repository}.
 */
public interface ShopProductListingRepository extends BaseRepository<ShopProductListing, ShopProductListing, UUID> {

    /** Lists every product listing of a connected shop. */
    List<ShopProductListing> findByShopConnectionId(UUID shopConnectionId);

    /** Counts the product listings of a connected shop. */
    int countByShopConnectionId(UUID shopConnectionId);

    /** Looks up the listing of a product within a shop (used to upsert on list-product). */
    Optional<ShopProductListing> findByShopConnectionIdAndProductId(UUID shopConnectionId, UUID productId);
}
