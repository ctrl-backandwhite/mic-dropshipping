package com.nx036.dropshipping.pricing.domain.enums;

/**
 * A qué canal va una promoción (decisión del titular, 16-dic-2026): solo la web, solo la app móvil o ambas.
 * Se guarda por NOMBRE en {@code promotion.audience}.
 */
public enum PromotionAudience {

    WEB,
    APP,
    BOTH;

    /** ¿Alcanza a una petición que viene de la app ({@code true}) o de la web ({@code false})? */
    public boolean alcanza(boolean peticionDeLaApp) {
        return this == BOTH || (peticionDeLaApp ? this == APP : this == WEB);
    }
}
