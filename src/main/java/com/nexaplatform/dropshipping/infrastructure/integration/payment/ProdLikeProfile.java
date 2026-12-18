package com.nexaplatform.dropshipping.infrastructure.integration.payment;

/**
 * Única definición de «entorno productivo» para los pagos: pro, pre, prod o production. Ahí lo
 * simulado está PROHIBIDO (fail-closed); en local/des se permite para poder probar el flujo.
 */
public final class ProdLikeProfile {

    private ProdLikeProfile() {
    }

    /** @param activeProfiles valor de {@code spring.profiles.active}, separado por comas (puede ser nulo). */
    public static boolean isActive(String activeProfiles) {
        if (activeProfiles == null) {
            return false;
        }
        for (String prof : activeProfiles.split(",")) {
            String t = prof.trim().toLowerCase();
            if (t.equals("pro") || t.equals("pre") || t.equals("prod") || t.equals("production")) {
                return true;
            }
        }
        return false;
    }
}
