package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.messaging.application.port.CatalogNames;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
class NoticeCatalogNames implements CatalogNames {

    private final ProductRepository products;
    private final CategoryRepository categories;

    @Override
    public List<Object[]> titlesBySlug(Collection<String> slugs, String lang) {
        return products.titlesBySlug(slugs, lang);
    }

    @Override
    public List<Object[]> categoryNames(Collection<UUID> ids, String lang) {
        return categories.namesById(ids, lang);
    }
}
