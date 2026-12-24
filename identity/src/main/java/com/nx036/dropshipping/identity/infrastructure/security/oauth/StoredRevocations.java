package com.nx036.dropshipping.identity.infrastructure.security.oauth;

import java.util.OptionalLong;

/** Las revocaciones que no se pueden perder: la copia en Redis es rápida, pero Redis puede desalojarla. */
public interface StoredRevocations {

    /** Anota que los testigos de {@code sujeto} emitidos en o antes de {@code epochSegundos} ya no valen. */
    void store(String subject, long epochSeconds);

    OptionalLong lookUp(String subject);
}
