package com.nx036.dropshipping.catalog.infrastructure.persistence.mapper;

import com.nx036.dropshipping.catalog.api.dto.CatalogDtos.SupplierView;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.SupplierEntity;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring")
public interface SupplierMapper {
    SupplierView toView(SupplierEntity entity);
}
