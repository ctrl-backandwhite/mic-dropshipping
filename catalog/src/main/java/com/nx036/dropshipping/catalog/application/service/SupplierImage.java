package com.nx036.dropshipping.catalog.application.service;

import java.util.List;
import java.util.Locale;

/**
 * ¿Esta imagen está en casa del proveedor?
 *
 * <p>Una dirección de alicdn delata de qué oferta sale el producto, y además no se ve: el proveedor responde
 * 403 a quien enlaza sus fotos desde otra web. Al público no se le da nunca (10-dic-2026).
 */
public final class SupplierImage {

    private static final List<String> DOMAINS = List.of("alicdn.com", "1688.com", "taobao.com", "tmall.com");

    private SupplierImage() {
    }

    public static boolean es(String url) {
        if (url == null) {
            return false;
        }
        String lowerCased = url.toLowerCase(Locale.ROOT);
        return DOMAINS.stream().anyMatch(lowerCased::contains);
    }

    /** La dirección si es nuestra; nada si es del proveedor. */
    public static String onlyIfOurs(String url) {
        return es(url) ? null : url;
    }
}
