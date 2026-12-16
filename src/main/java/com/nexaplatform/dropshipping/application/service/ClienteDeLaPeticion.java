package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.enums.PaymentClientTarget;
import com.nexaplatform.dropshipping.infrastructure.integration.payment.PaymentClientHolder;

/**
 * LA ÚNICA respuesta a «¿esta petición viene de la app móvil?». La app manda {@code X-Client: mobile} en todas sus
 * peticiones y {@code PaymentClientFilter} lo deja en {@link PaymentClientHolder}; sin cabecera es la web.
 *
 * <p>La usan las categorías ocultas en la app y las promociones por canal. Cualquier caché cuya respuesta dependa de
 * ello debe llevar {@link #clave()} en su clave: si no, la web serviría lo de la app o al revés.
 */
public final class ClienteDeLaPeticion {

    private ClienteDeLaPeticion() {
    }

    public static boolean esApp() {
        return PaymentClientHolder.get() == PaymentClientTarget.MOBILE;
    }

    /** {@code app} o {@code web}, para las claves de caché. */
    public static String clave() {
        return esApp() ? "app" : "web";
    }
}
