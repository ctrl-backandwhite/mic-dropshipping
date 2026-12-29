package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.customs.application.port.DestinationCoverage;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** Se llega a un país si lo cubre algún transportista encendido. */
@Component
@RequiredArgsConstructor
public class CarrierDestinationCoverage implements DestinationCoverage {

    /** Perezoso: los transportistas preguntan a su vez por la aduana, y pedirlos al arrancar cerraría un círculo. */
    private final ObjectProvider<FulfillmentRouter> router;

    @Override
    public boolean reaches(String countryCode) {
        return router.getObject().anyReaches(countryCode);
    }
}
