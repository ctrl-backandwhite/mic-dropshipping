package com.nx036.dropshipping.catalog.api.mapper;

import com.nx036.dropshipping.catalog.api.dto.out.CatalogImageDtoOut;
import com.nx036.dropshipping.catalog.api.dto.out.CatalogPriceTierDtoOut;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductImageEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductPriceTierEntity;
import org.mapstruct.Mapper;
import org.mapstruct.NullValuePropertyMappingStrategy;

import java.util.List;

/**
 * MapStruct mapper for the storefront catalog image and price-tier projections.
 * Combined with Lombok: entity getters and DtoOut builders are Lombok-generated
 * and consumed by the MapStruct-generated implementation.
 */
@Mapper(componentModel = "spring", nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.IGNORE)
public interface CatalogStorefrontMapper {

    CatalogImageDtoOut toImageDto(ProductImageEntity entity);

    List<CatalogImageDtoOut> toImageDtos(List<ProductImageEntity> entities);

    CatalogPriceTierDtoOut toPriceTierDto(ProductPriceTierEntity entity);

    List<CatalogPriceTierDtoOut> toPriceTierDtos(List<ProductPriceTierEntity> entities);
}
