package com.nx036.dropshipping.partners.infrastructure.integration.shop;

import com.nx036.dropshipping.common.domain.enums.MessageCode;
import com.nx036.dropshipping.common.infrastructure.integration.locale.LocaleHolder;
import com.nx036.dropshipping.partners.domain.model.ShopConnection;

/**
 * DROP-701: port for a real e-commerce platform connector. Each implementation pushes a catalog
 * product into the connected external store (Shopify, WooCommerce…) and reports the outcome. The
 * registry picks the connector by {@link #platform()}; platforms without an {@code available}
 * connector are surfaced as "coming soon" in the storefront/panel (closing the marketing-vs-reality
 * gap reported in DROP-701) and produce a clear error instead of failing silently (DROP-693).
 */
public interface ShopConnector {

    /** Lowercase platform code this connector handles (e.g. {@code shopify}, {@code woocommerce}). */
    String platform();

    /** Whether the integration is fully implemented (vs. announced as "coming soon"). */
    boolean available();

    /**
     * Divisa en la que la tienda conectada interpreta los precios. El precio viaja sin divisa en las dos
     * plataformas, así que hay que preguntarla antes de calcularlo: mandar dólares a una tienda en pesos es
     * vender diecisiete veces por debajo.
     */
    CurrencyResult shopCurrency(ShopConnection shop, String decryptedToken);

    /**
     * Publishes (or upserts) the given product into the external store.
     *
     * @param shop           the connection (handle + status; ownership already checked)
     * @param decryptedToken the plaintext access token / credentials for the store
     * @param product        lo que se publica: textos en el idioma del cliente y precio de venta, sin nada del proveedor
     * @return a {@link PushResult} carrying the remote id on success, or a human-readable error
     */
    PushResult push(ShopConnection shop, String decryptedToken, ShopProductData product);

    /** La divisa de la tienda, o por qué no se ha podido saber. */
    record CurrencyResult(String code, String error) {
        public static CurrencyResult of(String code) {
            return new CurrencyResult(code, null);
        }

        public static CurrencyResult fail(String error) {
            return new CurrencyResult(null, error);
        }

        public static CurrencyResult fail(MessageCode reason, Object... params) {
            return fail(reason.of(LocaleHolder.get(), params));
        }
    }

    /** Outcome of a push: ok + remoteProductId, or a failure with an error message. */
    record PushResult(boolean ok, String remoteProductId, String error) {
        public static PushResult ok(String remoteProductId) {
            return new PushResult(true, remoteProductId, null);
        }

        public static PushResult fail(String error) {
            return new PushResult(false, null, error);
        }

        public static PushResult fail(MessageCode reason, Object... params) {
            return fail(reason.of(LocaleHolder.get(), params));
        }
    }
}
