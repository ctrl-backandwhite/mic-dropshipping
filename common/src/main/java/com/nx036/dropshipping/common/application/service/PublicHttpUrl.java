package com.nx036.dropshipping.common.application.service;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/**
 * Comprueba que una URL apunta de verdad a Internet antes de que el servidor la llame.
 *
 * <p>Sin esto, cualquiera que pueda registrar una dirección —el partner que da de alta su webhook, el
 * proveedor cuya imagen se espeja— consigue que el servidor haga peticiones desde DENTRO de la red: a
 * {@code 169.254.169.254}, que en la nube devuelve las credenciales de la instancia; a la base de
 * datos; o a la propia API interna. Y como la respuesta se guarda en el registro de entregas, el
 * atacante puede además leerla. Es la forma habitual de convertir un webhook en una puerta trasera.
 *
 * <p>Se rechaza todo lo que no sea http(s) y todo host que resuelva a una dirección no enrutable en
 * Internet: bucle local, enlace local (incluido el rango de metadatos), redes privadas, multidifusión y
 * el rango CGNAT, que {@code isSiteLocalAddress} no cubre.
 *
 * <p>Quien la use debe además NO seguir redirecciones automáticamente: un destino permitido puede
 * responder con un 302 hacia una dirección interna y saltarse la comprobación. Se valida cada salto.
 */
public final class PublicHttpUrl {

    private PublicHttpUrl() {
    }

    /**
     * Permite destinos internos. Sólo debe activarse donde se levanta un servidor de pruebas en
     * {@code 127.0.0.1}: los tests de los despachadores necesitan un destino real al que llamar. Vive
     * como interruptor explícito, y no como excepción escondida en la comprobación, para que activarlo
     * en un entorno de verdad sea una decisión visible.
     */
    private static volatile boolean allowPrivateTargets = false;

    /** true si estamos en runtime de PRUEBAS (JUnit en el classpath). En producción JUnit no está. */
    private static final boolean TEST_RUNTIME = isTestRuntime();

    private static boolean isTestRuntime() {
        try {
            Class.forName("org.junit.jupiter.api.Test");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * @param allow true sólo en pruebas: deja llamar a direcciones internas.
     * @throws IllegalStateException si se intenta activar FUERA de un runtime de pruebas — así activar la
     *         desprotección SSRF en un entorno real es imposible por accidente (JUnit no está en producción).
     */
    public static void allowPrivateTargets(boolean allow) {
        if (allow && !TEST_RUNTIME) {
            throw new IllegalStateException("allowPrivateTargets(true) solo se permite en pruebas");
        }
        allowPrivateTargets = allow;
    }

    /**
     * @throws SecurityException si el esquema no es http(s) o el host resuelve a una dirección interna
     * @throws UnknownHostException si el host no se puede resolver
     */
    public static void assertPublic(URI uri) throws UnknownHostException {
        String scheme = uri.getScheme();
        if (allowPrivateTargets) {
            // Sólo en pruebas. El esquema se sigue comprobando: ni siquiera ahí tiene sentido un file://
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                throw new SecurityException("Esquema no permitido: " + scheme);
            }
            return;
        }
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new SecurityException("Esquema no permitido: " + scheme);
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new SecurityException("URL sin host");
        }
        for (InetAddress addr : InetAddress.getAllByName(host)) {
            if (isInternal(addr)) {
                throw new SecurityException(
                        "El host resuelve a una dirección interna: " + host + " → " + addr.getHostAddress());
            }
        }
    }

    /**
     * ¿Es una dirección que no sale a Internet? Es la ÚNICA lista: la usan también los conectores de tienda.
     */
    public static boolean isInternal(InetAddress addr) {
        if (addr.isLoopbackAddress() || addr.isAnyLocalAddress() || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress() || addr.isMulticastAddress()) {
            return true;
        }
        byte[] b = addr.getAddress();
        return b.length == 4 ? isInternalV4(b) : isInternalV6(b);
    }

    /**
     * 0/8, 10/8, 100.64/10 (CGNAT), 127/8, 192.0.0/24, los tres de documentación, 198.18/15 (pruebas) y todo lo que
     * va de 224 en adelante (multidifusión y reservadas).
     */
    private static boolean isInternalV4(byte[] b) {
        int one = b[0] & 0xff;
        int dos = b[1] & 0xff;
        int tres = b[2] & 0xff;
        return one == 0 || one == 10 || one == 127 || one >= 224 || (one == 100 && dos >= 64 && dos <= 127)
                || (one == 169 && dos == 254) || (one == 172 && dos >= 16 && dos <= 31) || (one == 192 && dos == 168)
                || (one == 192 && dos == 0 && (tres == 0 || tres == 2)) || (one == 198 && (dos == 18 || dos == 19))
                || (one == 198 && dos == 51 && tres == 100) || (one == 203 && dos == 0 && tres == 113);
    }

    /**
     * Solo es público el espacio global 2000::/3, menos 6to4 y documentación. Fuera de él caen enteras las formas que
     * llevan una IPv4 dentro (::a.b.c.d, ::ffff:a.b.c.d, 64:ff9b::), las redes locales (fc00::/7) y lo reservado.
     */
    private static boolean isInternalV6(byte[] b) {
        int primero = ((b[0] & 0xff) << 8) | (b[1] & 0xff);
        int segundo = ((b[2] & 0xff) << 8) | (b[3] & 0xff);
        return (primero & 0xe000) != 0x2000 || primero == 0x2002 || (primero == 0x2001 && segundo == 0x0db8);
    }

    /** Igual que {@link #assertPublic}, pero devolviendo un booleano para quien no quiera capturar. */
    public static boolean isPublic(String url) {
        try {
            assertPublic(URI.create(url));
            return true;
        } catch (SecurityException | UnknownHostException | IllegalArgumentException e) {
            return false;
        }
    }
}
