package com.nx036.dropshipping.common.infrastructure.integration.http;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Lectura acotada de lo que contesta un servidor que no es nuestro: la tienda de un cliente, el webhook de un
 * socio o el origen de una foto. Sin tope, un cuerpo de gigas se cargaba entero en memoria; sin plazo, un
 * cuerpo que se queda a medias retenía el hilo para siempre.
 */
class BoundedBodyTest {

    private final CountDownLatch fin = new CountDownLatch(1);
    private final HttpClient client = HttpClient.newHttpClient();
    private HttpServer server;

    @BeforeEach
    void starts() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/grande", request -> {
            request.sendResponseHeaders(200, 0);
            try (OutputStream output = request.getResponseBody()) {
                output.write("x".repeat(300_000).getBytes(StandardCharsets.UTF_8));
            } catch (IOException truncated) {
                // el cliente ha dejado de leer: es lo que se busca
            }
        });
        server.createContext("/atascado", request -> {
            request.sendResponseHeaders(200, 0);
            OutputStream output = request.getResponseBody();
            output.write('a');
            output.flush();
            try {
                fin.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            request.close();
        });
        server.start();
    }

    @AfterEach
    void forTarget() {
        fin.countDown();
        server.stop(0);
    }

    @Test
    void aHugeConfirmationIsCutAtTheCap() throws Exception {
        HttpResponse<String> res = client.send(peticion("/grande"), BoundedBody.text(1_000, Duration.ofSeconds(5)));

        assertThat(res.body()).hasSize(1_000);
    }

    @Test
    void aFileOverTheCapIsRejectedInsteadOfBeingStoredTruncated() {
        assertThatThrownBy(
                () -> client.send(peticion("/grande"), BoundedBody.fullBytes(1_000, Duration.ofSeconds(5))))
                .isInstanceOf(IOException.class).hasMessageContaining("1000");
    }

    @Test
    void aBodyThatNeverFinishesArrivingTimesOut() {
        long antes = System.nanoTime();

        assertThatThrownBy(
                () -> client.send(peticion("/atascado"), BoundedBody.text(1_000, Duration.ofMillis(300))))
                .isInstanceOf(IOException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - antes)).isLessThan(Duration.ofSeconds(10));
    }

    private HttpRequest peticion(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path))
                .timeout(Duration.ofSeconds(5)).build();
    }
}
