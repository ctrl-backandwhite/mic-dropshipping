package com.nexaplatform.dropshipping.infrastructure.integration.shop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.domain.model.ShopConnection;
import com.nexaplatform.dropshipping.infrastructure.integration.http.CuerpoAcotado;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * DROP-701: real Shopify connector using the Admin REST API. Publishes a catalog product as a
 * Shopify product (POST /admin/api/{version}/products.json) authenticated with the store access
 * token (X-Shopify-Access-Token). The store handle is the {@code *.myshopify.com} host.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ShopifyConnector implements ShopConnector {

    private static final String API_VERSION = "2024-10";
    private static final Duration PLAZO = Duration.ofSeconds(15);
    private static final String SIN_TOKEN = "Falta el token de acceso de Shopify (Admin API access token).";
    private static final String HANDLE_INVALIDO = "Handle de tienda inválido: se esperaba algo como mi-tienda.myshopify.com";
    private static final String SIN_CONEXION = "No se pudo conectar con Shopify.";
    private final ObjectMapper objectMapper;
    // Anti-SSRF: NUNCA seguir redirecciones automáticamente (solo se valida el host inicial; un 3xx a un
    // host interno se seguiría sin re-validar). La API de Shopify (*.myshopify.com) no redirige a red interna.
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    @Override
    public String platform() {
        return "shopify";
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public CurrencyResult shopCurrency(ShopConnection shop, String decryptedToken) {
        if (decryptedToken == null || decryptedToken.isBlank()) {
            return CurrencyResult.fail(SIN_TOKEN);
        }
        String host = normalizeHost(shop.getShopHandle());
        if (host == null) {
            return CurrencyResult.fail(HANDLE_INVALIDO);
        }
        try {
            HttpResponse<String> res = send(peticion(host, "/shop.json", decryptedToken).GET().build());
            if (res.statusCode() / 100 != 2) {
                return CurrencyResult.fail("Shopify respondió " + res.statusCode());
            }
            String code = objectMapper.readTree(res.body()).path("shop").path("currency").asText(null);
            return code == null ? CurrencyResult.fail(SIN_CONEXION) : CurrencyResult.of(code);
        } catch (Exception ex) {
            anotaFallo(shop, ex);
            return CurrencyResult.fail(SIN_CONEXION);
        }
    }

    @Override
    public PushResult push(ShopConnection shop, String decryptedToken, ShopProductData product) {
        if (decryptedToken == null || decryptedToken.isBlank()) {
            return PushResult.fail(SIN_TOKEN);
        }
        String host = normalizeHost(shop.getShopHandle());
        if (host == null) {
            return PushResult.fail(HANDLE_INVALIDO);
        }
        try {
            // Sin "vendor": la marca del catálogo es la fábrica.
            Map<String, Object> body = Map.of("product",
                    Map.of("title", product.title(), "body_html", product.description(), "status", "active", "variants",
                            List.of(Map.of("price", product.price().toPlainString()))));
            String json = objectMapper.writeValueAsString(body);
            HttpResponse<String> res = send(
                    peticion(host, "/products.json", decryptedToken).header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(json)).build());
            if (res.statusCode() / 100 == 2) {
                JsonNode root = objectMapper.readTree(res.body());
                String remoteId = root.path("product").path("id").asText(null);
                return PushResult.ok(remoteId != null ? "shopify-" + remoteId : "shopify");
            }
            // El cuerpo NO se devuelve ni se registra: el destino lo elige el usuario.
            log.warn("Shopify push failed for shop {}: {}", shop.getId(), res.statusCode());
            return PushResult.fail("Shopify respondió " + res.statusCode());
        } catch (Exception ex) {
            anotaFallo(shop, ex);
            return PushResult.fail(SIN_CONEXION);
        }
    }

    private static HttpRequest.Builder peticion(String host, String ruta, String token) {
        URI uri = URI.create("https://" + host + "/admin/api/" + API_VERSION + ruta);
        return HttpRequest.newBuilder(uri).timeout(PLAZO).header("X-Shopify-Access-Token", token);
    }

    private HttpResponse<String> send(HttpRequest req) throws IOException, InterruptedException {
        return httpClient.send(req, CuerpoAcotado.texto(CuerpoAcotado.CONFIRMACION, PLAZO));
    }

    private void anotaFallo(ShopConnection shop, Exception ex) {
        // Un fallo de red y una interrupción del hilo llegan por el mismo catch. Tragarse la
        // interrupción deja al pool sin enterarse de que le han pedido parar.
        if (ex instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }
        log.warn("Shopify error for shop {}: {}", shop.getId(), ex.getMessage());
    }

    /** Accepts "shop.myshopify.com", "https://shop.myshopify.com" or "shop" → "shop.myshopify.com". */
    private String normalizeHost(String handle) {
        if (handle == null || handle.isBlank()) {
            return null;
        }
        String h = handle.trim().replaceFirst("^https?://", "").replaceAll("/.*$", "").toLowerCase();
        if (h.isEmpty()) {
            return null;
        }
        String host = h.contains(".") ? h : h + ".myshopify.com";
        // Anti-SSRF: el host de una tienda Shopify SIEMPRE es *.myshopify.com (dominio de Shopify, público).
        // Exigirlo impide apuntar el conector a 169.254.169.254 u otros hosts internos. Doble comprobación:
        // que además resuelva a una IP pública.
        if (!host.endsWith(".myshopify.com") || !ShopHostGuard.isPublicHost(host)) {
            return null;
        }
        return host;
    }
}
