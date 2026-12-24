package com.nx036.dropshipping.partners.infrastructure.integration.shop;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.partners.domain.enums.PartnerMessage;
import com.nx036.dropshipping.partners.domain.model.ShopConnection;
import com.nx036.dropshipping.partners.infrastructure.integration.shop.ShopConnector.PushResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Publicación de un producto en una tienda WooCommerce conectada.
 *
 * <p>Es una llamada a un servidor ajeno: nada de lo que devuelva (o deje de devolver) puede convertirse
 * en una excepción sin explicación. Cada fallo tiene que llegar al panel con un motivo que el comerciante
 * pueda entender y corregir.
 */
class Cov03WooCommerceConnectorTest {

    private HttpClient httpClient;
    private WooCommerceConnector connector;

    @BeforeEach
    void setUpConnector() {
        httpClient = mock(HttpClient.class);
        connector = new WooCommerceConnector(new ObjectMapper());
        ReflectionTestUtils.setField(connector, "httpClient", httpClient);
    }

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted(); // no arrastrar la marca de interrupción a otras pruebas
    }

    private static ShopConnection shop(String handle) {
        return ShopConnection.builder().id(UUID.randomUUID()).platform("woocommerce").shopHandle(handle).build();
    }

    private static ShopProductData producto() {
        return new ShopProductData("Chaqueta roja", "descripción", "corta", new BigDecimal("19.90"));
    }

    @SuppressWarnings("unchecked")
    private void responds(int status, String body) throws Exception {
        HttpResponse<String> res = mock(HttpResponse.class);
        when(res.statusCode()).thenReturn(status);
        when(res.body()).thenReturn(body);
        doReturn(res).when(httpClient).send(any(HttpRequest.class), any());
    }

    /* ==================== identidad del conector ==================== */

    @Test
    void theConnectorAnnouncesItselfAsWoocommerceAndAvailable() {
        // El registro elige por este código y el escaparate pinta "Próximamente" si no está disponible.
        assertThat(connector.platform()).isEqualTo("woocommerce");
        assertThat(connector.available()).isTrue();
    }

    /* ==================== credenciales ==================== */

    @ParameterizedTest
    @ValueSource(strings = {"solo-una-clave", ""})
    void aTokenNotShapedKeyColonSecretIsRejectedBeforeCalling(String token) throws Exception {
        PushResult res = connector.push(shop("https://mitienda.com"), token, producto());

        assertThat(res.ok()).isFalse();
        assertThat(res.error()).contains("consumerKey:consumerSecret");
        verify(httpClient, never()).send(any(), any());
    }

    @Test
    void withoutATokenPublishingIsNotAttempted() throws Exception {
        PushResult res = connector.push(shop("https://mitienda.com"), null, producto());

        assertThat(res.ok()).isFalse();
        verify(httpClient, never()).send(any(), any());
    }

    @Test
    void credentialsTravelAsBasicAuthInBase64() throws Exception {
        responds(201, "{\"id\":42}");

        connector.push(shop("https://mitienda.com"), "ck_abc:cs_xyz", producto());

        ArgumentCaptor<HttpRequest> req = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(req.capture(), any());
        String expected = Base64.getEncoder().encodeToString("ck_abc:cs_xyz".getBytes(StandardCharsets.UTF_8));
        assertThat(req.getValue().headers().firstValue("Authorization")).contains("Basic " + expected);
        assertThat(req.getValue().headers().firstValue("Content-Type")).contains("application/json");
    }

    /* ==================== dirección de la tienda ==================== */

    @ParameterizedTest
    @ValueSource(strings = {"https://mitienda.com", "https://mitienda.com///", "mitienda.com", "mitienda.com/"})
    void theShopUrlIsNormalizedBeforeBuildingTheApiPath(String handle) throws Exception {
        // Sin normalizar, "mitienda.com/" acabaría llamando a "…com//wp-json/…" y WooCommerce responde 404.
        responds(201, "{\"id\":1}");

        connector.push(shop(handle), "ck:cs", producto());

        ArgumentCaptor<HttpRequest> req = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(req.capture(), any());
        assertThat(req.getValue().uri()).hasToString("https://mitienda.com/wp-json/wc/v3/products");
    }

    @Test
    void withoutShopUrlItWarnsItIsMissingAndCallsNobody() throws Exception {
        assertThat(connector.push(shop(null), "ck:cs", producto()).error())
                .isEqualTo(PartnerMessage.SHOP_ADDRESS_INVALID.of("es", "https://mi-tienda.com"));
        assertThat(connector.push(shop("   "), "ck:cs", producto()).ok()).isFalse();
        verify(httpClient, never()).send(any(), any());
    }

    /* ==================== respuesta de WooCommerce ==================== */

    @Test
    void aSuccessfulListingReturnsTheRemoteIdSoItCanBeUpdated() throws Exception {
        // Sin el identificador remoto, la siguiente sincronización crearía un producto duplicado.
        responds(201, "{\"id\":9876,\"status\":\"publish\"}");

        PushResult res = connector.push(shop("https://mitienda.com"), "ck:cs", producto());

        assertThat(res.ok()).isTrue();
        assertThat(res.remoteProductId()).isEqualTo("woo-9876");
    }

    @Test
    void aSuccessfulReplyWithoutIdIsNotTreatedAsFailed() throws Exception {
        responds(200, "{}");

        PushResult res = connector.push(shop("https://mitienda.com"), "ck:cs", producto());

        assertThat(res.ok()).isTrue();
        assertThat(res.remoteProductId()).isEqualTo("woo");
    }

    @Test
    void aShopRejectionReachesThePanelWithItsCodeButWithoutTheBody() throws Exception {
        // El destino lo elige el usuario: devolverle el cuerpo era leer lo que contestara cualquier servidor.
        responds(401, "{\"code\":\"secreto-interno\"}");

        PushResult res = connector.push(shop("https://mitienda.com"), "ck:cs", producto());

        assertThat(res.ok()).isFalse();
        assertThat(res.error()).contains("401").doesNotContain("secreto-interno");
    }

    @Test
    void aNetworkFailureIsReportedAsConnectionErrorWithoutInternals() throws Exception {
        doThrow(new IOException("connection refused")).when(httpClient).send(any(HttpRequest.class), any());

        PushResult res = connector.push(shop("https://mitienda.com"), "ck:cs", producto());

        assertThat(res.ok()).isFalse();
        assertThat(res.error()).isEqualTo("No se pudo conectar con WooCommerce.");
    }

    @Test
    void ifTheThreadIsInterruptedTheFlagIsRestoredBeforeLeaving() throws Exception {
        // Tragarse la interrupción deja al pool de hilos sin enterarse de que le han pedido parar.
        doThrow(new InterruptedException("stop")).when(httpClient).send(any(HttpRequest.class), any());

        PushResult res = connector.push(shop("https://mitienda.com"), "ck:cs", producto());

        assertThat(res.ok()).isFalse();
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    /* ==================== divisa de la tienda ==================== */

    @Test
    void theShopIsAskedForItsCurrency() throws Exception {
        responds(200, "{\"code\":\"MXN\"}");

        assertThat(connector.shopCurrency(shop("https://mitienda.com"), "ck:cs").code()).isEqualTo("MXN");
    }

    @Test
    void ifCurrencyCannotBeReadTheReasonIsReturnedWithoutRemoteBody() throws Exception {
        responds(403, "secreto-interno");

        ShopConnector.CurrencyResult res = connector.shopCurrency(shop("https://mitienda.com"), "ck:cs");

        assertThat(res.code()).isNull();
        assertThat(res.error()).contains("403").doesNotContain("secreto-interno");
    }
}
