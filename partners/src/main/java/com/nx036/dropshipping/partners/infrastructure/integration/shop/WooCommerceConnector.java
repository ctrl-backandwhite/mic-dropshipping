package com.nx036.dropshipping.partners.infrastructure.integration.shop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.common.application.service.Texts;
import com.nx036.dropshipping.common.infrastructure.integration.http.BoundedBody;
import com.nx036.dropshipping.partners.domain.enums.PartnerMessage;
import com.nx036.dropshipping.partners.domain.model.ShopConnection;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/**
 * DROP-701: real WooCommerce connector using the WC REST API v3. Publishes a catalog product
 * (POST {storeUrl}/wp-json/wc/v3/products) authenticated with Basic auth, where the access token
 * is stored as {@code consumerKey:consumerSecret}. The store handle is the WordPress base URL.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WooCommerceConnector implements ShopConnector {

    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final String NAME = "WooCommerce";
    private static final String ADDRESS_EXAMPLE = "https://mi-tienda.com";
    private final ObjectMapper objectMapper;
    // Anti-SSRF: NUNCA seguir redirecciones automáticamente. Solo se valida el host INICIAL (ShopHostGuard);
    // un 3xx a un host interno (169.254.169.254, 10.x…) se seguiría sin re-validar y su cuerpo se reflejaría
    // en el error → exfiltración. Una API real de WooCommerce no redirige a la red interna.
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    @Override
    public String platform() {
        return "woocommerce";
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public CurrencyResult shopCurrency(ShopConnection shop, String decryptedToken) {
        if (decryptedToken == null || !decryptedToken.contains(":")) {
            return CurrencyResult.fail(PartnerMessage.SHOP_CREDENTIALS_INVALID, NAME);
        }
        String base = normalizeBase(shop.getShopHandle());
        if (base == null) {
            return CurrencyResult.fail(PartnerMessage.SHOP_ADDRESS_INVALID, ADDRESS_EXAMPLE);
        }
        try {
            HttpResponse<String> res = send(
                    request(base, "/wp-json/wc/v3/data/currencies/current", decryptedToken).GET().build());
            if (res.statusCode() / 100 != 2) {
                return CurrencyResult.fail(PartnerMessage.SHOP_REJECTED, NAME, res.statusCode());
            }
            String code = objectMapper.readTree(res.body()).path("code").asText(null);
            return code == null ? CurrencyResult.fail(PartnerMessage.SHOP_UNREACHABLE, NAME) : CurrencyResult.of(code);
        } catch (Exception ex) {
            recordFailure(shop, ex);
            return CurrencyResult.fail(PartnerMessage.SHOP_UNREACHABLE, NAME);
        }
    }

    @Override
    public PushResult push(ShopConnection shop, String decryptedToken, ShopProductData product) {
        if (decryptedToken == null || !decryptedToken.contains(":")) {
            return PushResult.fail(PartnerMessage.SHOP_CREDENTIALS_INVALID, NAME);
        }
        String base = normalizeBase(shop.getShopHandle());
        if (base == null) {
            return PushResult.fail(PartnerMessage.SHOP_ADDRESS_INVALID, ADDRESS_EXAMPLE);
        }
        try {
            Map<String, Object> body = Map.of("name", product.title(), "type", "simple", "regular_price",
                    product.price().toPlainString(), "description", product.description(), "short_description",
                    product.shortDescription());
            String json = objectMapper.writeValueAsString(body);
            HttpResponse<String> res = send(
                    request(base, "/wp-json/wc/v3/products", decryptedToken).header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(json)).build());
            if (res.statusCode() / 100 == 2) {
                JsonNode root = objectMapper.readTree(res.body());
                String remoteId = root.path("id").asText(null);
                return PushResult.ok(remoteId != null ? "woo-" + remoteId : "woo");
            }
            // El cuerpo NO se devuelve ni se registra: el destino lo elige el usuario.
            log.warn("WooCommerce push failed for shop {}: {}", shop.getId(), res.statusCode());
            return PushResult.fail(PartnerMessage.SHOP_REJECTED, NAME, res.statusCode());
        } catch (Exception ex) {
            recordFailure(shop, ex);
            return PushResult.fail(PartnerMessage.SHOP_UNREACHABLE, NAME);
        }
    }

    private static HttpRequest.Builder request(String base, String path, String token) {
        String basic = Base64.getEncoder().encodeToString(token.getBytes(StandardCharsets.UTF_8));
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(TIMEOUT).header("Authorization",
                "Basic " + basic);
    }

    private HttpResponse<String> send(HttpRequest req) throws IOException, InterruptedException {
        return httpClient.send(req, BoundedBody.text(BoundedBody.ACKNOWLEDGEMENT, TIMEOUT));
    }

    private void recordFailure(ShopConnection shop, Exception ex) {
        // Un fallo de red y una interrupción del hilo llegan por el mismo catch. Tragarse la
        // interrupción deja al pool sin enterarse de que le han pedido parar.
        if (ex instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }
        log.warn("WooCommerce error for shop {}: {}", shop.getId(), ex.getMessage());
    }

    private String normalizeBase(String handle) {
        if (handle == null || handle.isBlank()) {
            return null;
        }
        String h = Texts.stripTrailingSlashes(handle.trim());
        // Forzamos HTTPS: la petición lleva las credenciales del partner en Authorization: Basic. Un
        // http:// explícito las expondría en claro. Sin esquema o con http:// → https://.
        if (h.startsWith("http://")) {
            h = "https://" + h.substring("http://".length());
        } else if (!h.startsWith("https://")) {
            h = "https://" + h;
        }
        // Anti-SSRF: el host lo controla el usuario. Rechazamos cualquier destino que resuelva a la red
        // interna (loopback/privadas/metadata), para que el conector no pueda usarse para alcanzar servicios
        // internos ni escanear puertos.
        try {
            String host = URI.create(h).getHost();
            if (host == null || !ShopHostGuard.isPublicHost(host)) {
                return null;
            }
        } catch (IllegalArgumentException ex) {
            return null;
        }
        return h;
    }
}
