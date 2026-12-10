package com.nexaplatform.dropshipping.application.service;

import java.util.List;
import java.util.Locale;

/**
 * ¿Esta imagen está en casa del proveedor?
 *
 * <p>Una dirección de alicdn delata de qué oferta sale el producto, y además no se ve: el proveedor responde
 * 403 a quien enlaza sus fotos desde otra web. Al público no se le da nunca (10-dic-2026).
 */
public final class ImagenDelProveedor {

    private static final List<String> DOMINIOS = List.of("alicdn.com", "1688.com", "taobao.com", "tmall.com");

    private ImagenDelProveedor() {
    }

    public static boolean es(String url) {
        if (url == null) {
            return false;
        }
        String minuscula = url.toLowerCase(Locale.ROOT);
        return DOMINIOS.stream().anyMatch(minuscula::contains);
    }

    /** La dirección si es nuestra; nada si es del proveedor. */
    public static String soloSiEsNuestra(String url) {
        return es(url) ? null : url;
    }
}
