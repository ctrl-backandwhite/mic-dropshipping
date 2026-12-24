package com.nx036.dropshipping.infrastructure.persistence.mapper;

import com.nx036.dropshipping.api.dto.CatalogDtos.SupplierView;
import com.nx036.dropshipping.infrastructure.persistence.entity.SupplierEntity;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring")
public interface SupplierMapper {
    SupplierView toView(SupplierEntity entity);
}
