package com.nexaplatform.dropshipping.infrastructure.security.oauth;

import java.util.OptionalLong;

/** Las revocaciones que no se pueden perder: la copia en Redis es rápida, pero Redis puede desalojarla. */
public interface RevocacionesGuardadas {

    /** Anota que los testigos de {@code sujeto} emitidos en o antes de {@code epochSegundos} ya no valen. */
    void guarda(String sujeto, long epochSegundos);

    OptionalLong busca(String sujeto);
}
