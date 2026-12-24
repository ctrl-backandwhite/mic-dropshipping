package com.nx036.dropshipping.partners.infrastructure.integration.shop;

import com.nx036.dropshipping.common.application.service.PublicHttpUrl;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Anti-SSRF para los conectores de tienda: el host de destino lo controla el usuario (shopHandle), así que
 * antes de hacer la petición saliente hay que asegurarse de que NO apunta a la red interna. Rechaza hosts
 * que resuelven a direcciones loopback, privadas, link-local (incluida la metadata cloud 169.254.169.254),
 * multicast o reservadas. Sin esto, un usuario autenticado podía usar el conector para escanear/alcanzar
 * servicios internos y filtrar sus respuestas.
 */
final class ShopHostGuard {

    private ShopHostGuard() {
    }

    /** {@code true} solo si TODAS las IPs a las que resuelve el host son públicas y enrutables. */
    static boolean isPublicHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        try {
            InetAddress[] addrs = InetAddress.getAllByName(host);
            if (addrs.length == 0) {
                return false;
            }
            for (InetAddress addr : addrs) {
                if (PublicHttpUrl.isInternal(addr)) {
                    return false;
                }
            }
            return true;
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
