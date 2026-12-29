package com.nx036.dropshipping.customs.application.port;

/** Si se envía o no a un país. Lo contesta el módulo de envíos, que es quien conoce a los transportistas. */
public interface DestinationCoverage {

    boolean reaches(String countryCode);
}
