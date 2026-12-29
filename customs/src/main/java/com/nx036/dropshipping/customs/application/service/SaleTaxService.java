package com.nx036.dropshipping.customs.application.service;

import com.nx036.dropshipping.common.domain.model.SaleTax;
import com.nx036.dropshipping.common.infrastructure.cache.CacheNames;
import com.nx036.dropshipping.customs.application.port.DestinationCoverage;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Qué IVA lleva una venta según el país. Es la única regla: la usan el catálogo, la cesta y los cupones. */
@Service
@RequiredArgsConstructor
public class SaleTaxService {

    private final CountryTaxService taxes;
    private final CustomsValuationService customs;
    private final DestinationCoverage coverage;

    /**
     * El IVA con el que se enseñan los precios a quien compra desde ese país. Sin envío a ese país no hay IVA que poner:
     * no se sabe a dónde iría el pedido.
     *
     * <p>En memoria porque se pregunta por cada producto. Quien edita un tipo, un régimen o un destino avisa a todas las
     * réplicas.
     */
    @Cacheable(cacheNames = CacheNames.CACHE_CUSTOMS_RULE, key = "'saleTax:' + #country")
    @Transactional(readOnly = true)
    public SaleTax forBuyer(String country) {
        if (country == null || country.isBlank() || !coverage.reaches(country)) {
            return SaleTax.NONE;
        }
        return customs.taxModeFor(country).saleTax(taxes.rateBpsFor(country));
    }
}
