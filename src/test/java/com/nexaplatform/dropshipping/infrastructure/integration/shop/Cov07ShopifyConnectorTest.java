package com.nexaplatform.dropshipping.infrastructure.integration.shop;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.domain.model.ShopConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.IOException;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Publicación real de un producto en Shopify. Lo que se fija aquí es que sin credenciales o sin un
 * handle válido NO se sale a la red, que el error de Shopify llega al panel en lugar de fallar en
 * silencio, y qué payload se manda.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov07ShopifyConnectorTest {

    @Mock
    HttpClient httpClient;

    private ShopifyConnector connector;

    @BeforeEach
    void setUp() throws Exception {
        connector = new ShopifyConnector(new ObjectMapper());
        // El cliente HTTP se construye dentro de la clase (campo final): se sustituye por el doble.
        Field field = ShopifyConnector.class.getDeclaredField("httpClient");
        field.setAccessible(true);
        field.set(connector, httpClient);
    }

    @AfterEach
    void tearDown() {
        // Un test provoca una interrupción a propósito: hay que limpiar la marca del hilo.
        Thread.interrupted();
    }

    @Test
    void elConectorSeAnunciaComoShopifyYDisponible() {
        assertThat(connector.platform()).isEqualTo("shopify");
        assertThat(connector.available()).isTrue();
    }

    /* ==================== validaciones previas ==================== */

    @Test
    void sinTokenDeAccesoNoSeSaleALaRed() throws Exception {
        ShopConnector.PushResult sinToken = connector.push(shop("mi-tienda.myshopify.com"), null, datos());
        ShopConnector.PushResult tokenVacio = connector.push(shop("mi-tienda.myshopify.com"), "  ", datos());

        assertThat(sinToken.ok()).isFalse();
        assertThat(sinToken.error()).contains("token de acceso");
        assertThat(tokenVacio.ok()).isFalse();
        verify(httpClient, never()).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    void unHandleDeTiendaVacioSeRechazaAntesDeLlamar() throws Exception {
        assertThat(connector.push(shop(null), "tok", datos()).ok()).isFalse();
        assertThat(connector.push(shop("  "), "tok", datos()).ok()).isFalse();
        assertThat(connector.push(shop("https://"), "tok", datos()).error()).contains("Handle de tienda inválido");
        verify(httpClient, never()).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @ParameterizedTest
    @CsvSource({"mi-tienda.myshopify.com,mi-tienda.myshopify.com", "mi-tienda,mi-tienda.myshopify.com",
            "https://mi-tienda.myshopify.com,mi-tienda.myshopify.com",
            "http://mi-tienda.myshopify.com/admin/api,mi-tienda.myshopify.com"})
    void elHandleSeNormalizaAlHostDeLaTienda(String handle, String host) throws Exception {
        respond(201, "{\"product\":{\"id\":1}}");

        connector.push(shop(handle), "tok", datos());

        assertThat(sentRequest().uri()).hasToString("https://" + host + "/admin/api/2024-10/products.json");
    }

    /* ==================== respuesta de Shopify ==================== */

    @Test
    void unaPublicacionCorrectaDevuelveElIdRemotoPrefijado() throws Exception {
        respond(201, "{\"product\":{\"id\":987654321}}");

        ShopConnector.PushResult result = connector.push(shop("mi-tienda"), "tok", datos());

        assertThat(result.ok()).isTrue();
        assertThat(result.remoteProductId()).isEqualTo("shopify-987654321");
        assertThat(result.error()).isNull();
    }

    @Test
    void siShopifyNoDevuelveIdSeGuardaLaMarcaGenerica() throws Exception {
        respond(200, "{\"product\":{}}");

        ShopConnector.PushResult result = connector.push(shop("mi-tienda"), "tok", datos());

        assertThat(result.ok()).isTrue();
        assertThat(result.remoteProductId()).isEqualTo("shopify");
    }

    @Test
    void unErrorDeShopifyLlegaAlPanelConSuCodigoPeroSinElCuerpo() throws Exception {
        // El destino lo elige el usuario: devolverle el cuerpo era leer lo que contestara cualquier servidor.
        respond(422, "{\"errors\":\"secreto-interno\"}");

        ShopConnector.PushResult result = connector.push(shop("mi-tienda"), "tok", datos());

        assertThat(result.ok()).isFalse();
        assertThat(result.error()).contains("422").doesNotContain("secreto-interno");
    }

    @Test
    void unFalloDeRedSeReportaSinDetallesInternos() throws Exception {
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new IOException("host inalcanzable"));

        ShopConnector.PushResult result = connector.push(shop("mi-tienda"), "tok", datos());

        assertThat(result.ok()).isFalse();
        assertThat(result.error()).isEqualTo("No se pudo conectar con Shopify.");
    }

    @Test
    void unaInterrupcionSeReemiteAlHilo() throws Exception {
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new InterruptedException("parada"));

        assertThat(connector.push(shop("mi-tienda"), "tok", datos()).ok()).isFalse();
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    /* ==================== payload ==================== */

    @Test
    void elProductoViajaConSuTituloPrecioDeVentaYSinFabrica() throws Exception {
        respond(201, "{\"product\":{\"id\":1}}");

        connector.push(shop("mi-tienda"), "shpat_secreto", datos());

        HttpRequest request = sentRequest();
        assertThat(request.headers().firstValue("X-Shopify-Access-Token")).contains("shpat_secreto");
        assertThat(request.headers().firstValue("Content-Type")).contains("application/json");
        assertThat(bodyOf(request)).contains("\"title\":\"Camisa de lino\"").contains("\"price\":\"19.90\"")
                .contains("\"status\":\"active\"").doesNotContain("vendor");
    }

    /* ==================== divisa de la tienda ==================== */

    @Test
    void laDivisaSeLePreguntaALaTienda() throws Exception {
        respond(200, "{\"shop\":{\"currency\":\"MXN\"}}");

        assertThat(connector.shopCurrency(shop("mi-tienda"), "tok").code()).isEqualTo("MXN");
    }

    @Test
    void sinPoderLeerLaDivisaSeDevuelveElMotivoSinElCuerpoRemoto() throws Exception {
        respond(403, "secreto-interno");

        ShopConnector.CurrencyResult res = connector.shopCurrency(shop("mi-tienda"), "tok");

        assertThat(res.code()).isNull();
        assertThat(res.error()).contains("403").doesNotContain("secreto-interno");
    }

    /* ==================== helpers ==================== */

    private static ShopConnection shop(String handle) {
        return ShopConnection.builder().id(UUID.randomUUID()).platform("shopify").shopHandle(handle).build();
    }

    private static ShopProductData datos() {
        return new ShopProductData("Camisa de lino", "descripción", "corta", new BigDecimal("19.90"));
    }

    @SuppressWarnings("unchecked")
    private void respond(int status, String body) throws Exception {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
    }

    private HttpRequest sentRequest() throws Exception {
        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(captor.capture(), any(HttpResponse.BodyHandler.class));
        return captor.getValue();
    }

    /** Lee el cuerpo de la petición: {@code BodyPublishers.ofString} lo entrega de forma síncrona. */
    private static String bodyOf(HttpRequest request) {
        StringBuilder text = new StringBuilder();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer item) {
                text.append(StandardCharsets.UTF_8.decode(item));
            }

            @Override
            public void onError(Throwable throwable) {
                throw new IllegalStateException(throwable);
            }

            @Override
            public void onComplete() {
                // nada que hacer: el texto ya está completo
            }
        });
        return text.toString();
    }
}
