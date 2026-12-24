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
class CuerpoAcotadoTest {

    private final CountDownLatch fin = new CountDownLatch(1);
    private final HttpClient cliente = HttpClient.newHttpClient();
    private HttpServer servidor;

    @BeforeEach
    void arranca() throws IOException {
        servidor = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        servidor.setExecutor(Executors.newCachedThreadPool());
        servidor.createContext("/grande", peticion -> {
            peticion.sendResponseHeaders(200, 0);
            try (OutputStream salida = peticion.getResponseBody()) {
                salida.write("x".repeat(300_000).getBytes(StandardCharsets.UTF_8));
            } catch (IOException cortado) {
                // el cliente ha dejado de leer: es lo que se busca
            }
        });
        servidor.createContext("/atascado", peticion -> {
            peticion.sendResponseHeaders(200, 0);
            OutputStream salida = peticion.getResponseBody();
            salida.write('a');
            salida.flush();
            try {
                fin.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            peticion.close();
        });
        servidor.start();
    }

    @AfterEach
    void para() {
        fin.countDown();
        servidor.stop(0);
    }

    @Test
    void unaConfirmacionEnormeSeCortaEnElTope() throws Exception {
        HttpResponse<String> res = cliente.send(peticion("/grande"), CuerpoAcotado.texto(1_000, Duration.ofSeconds(5)));

        assertThat(res.body()).hasSize(1_000);
    }

    @Test
    void unFicheroQuePasaDelTopeSeRechazaEnLugarDeGuardarseCortado() {
        assertThatThrownBy(
                () -> cliente.send(peticion("/grande"), CuerpoAcotado.bytesCompletos(1_000, Duration.ofSeconds(5))))
                .isInstanceOf(IOException.class).hasMessageContaining("1000");
    }

    @Test
    void unCuerpoQueNoTerminaDeLlegarAgotaElPlazo() {
        long antes = System.nanoTime();

        assertThatThrownBy(
                () -> cliente.send(peticion("/atascado"), CuerpoAcotado.texto(1_000, Duration.ofMillis(300))))
                .isInstanceOf(IOException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - antes)).isLessThan(Duration.ofSeconds(10));
    }

    private HttpRequest peticion(String ruta) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + servidor.getAddress().getPort() + ruta))
                .timeout(Duration.ofSeconds(5)).build();
    }
}
