package com.nx036.dropshipping.common.infrastructure.integration.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Lee el cuerpo de una respuesta de un servidor AJENO con un tope de bytes que se aplica mientras se descarga y
 * un plazo que cubre el cuerpo entero.
 *
 * <p>El {@code timeout} de la petición solo llega hasta las cabeceras, y {@code ofString}/{@code ofByteArray}
 * guardan en memoria lo que les manden: la tienda de un cliente o el webhook de un socio podían dejarnos sin
 * memoria o con el hilo tomado.
 */
public final class CuerpoAcotado {

    /** Tope para una confirmación: un «recibido», un identificador, la divisa de una tienda. */
    public static final int CONFIRMACION = 64 * 1024;

    private CuerpoAcotado() {
    }

    /** Texto; lo que pase del tope se descarta, porque solo interesa el principio. */
    public static HttpResponse.BodyHandler<String> texto(int tope, Duration plazo) {
        return info -> new Lector<>(tope, plazo, false, bytes -> new String(bytes, StandardCharsets.UTF_8));
    }

    /** Fichero entero o nada: si pasa del tope falla, porque medio fichero no sirve. */
    public static HttpResponse.BodyHandler<byte[]> bytesCompletos(long tope, Duration plazo) {
        return info -> new Lector<>(tope, plazo, true, Function.identity());
    }

    private static final class Lector<T> implements HttpResponse.BodySubscriber<T> {

        private final CompletableFuture<T> cuerpo = new CompletableFuture<>();
        private final ByteArrayOutputStream leido = new ByteArrayOutputStream();
        private final long tope;
        private final Duration plazo;
        private final boolean entero;
        private final Function<byte[], T> conversion;
        private Flow.Subscription suscripcion;

        private Lector(long tope, Duration plazo, boolean entero, Function<byte[], T> conversion) {
            this.tope = tope;
            this.plazo = plazo;
            this.entero = entero;
            this.conversion = conversion;
        }

        @Override
        public CompletionStage<T> getBody() {
            return cuerpo;
        }

        @Override
        public void onSubscribe(Flow.Subscription nueva) {
            suscripcion = nueva;
            cuerpo.orTimeout(plazo.toMillis(), TimeUnit.MILLISECONDS).whenComplete((valor, error) -> {
                if (error != null) {
                    nueva.cancel();
                }
            });
            nueva.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> trozos) {
            for (ByteBuffer trozo : trozos) {
                if (cuerpo.isDone()) {
                    return;
                }
                long hueco = tope - leido.size();
                boolean sobra = trozo.remaining() > hueco;
                byte[] datos = new byte[(int) Math.min(trozo.remaining(), hueco)];
                trozo.get(datos);
                leido.writeBytes(datos);
                if (sobra) {
                    corta();
                }
            }
        }

        private void corta() {
            if (entero) {
                cuerpo.completeExceptionally(new IOException("La respuesta pasa del tope de " + tope + " bytes"));
            } else {
                cuerpo.complete(conversion.apply(leido.toByteArray()));
            }
            suscripcion.cancel();
        }

        @Override
        public void onError(Throwable fallo) {
            cuerpo.completeExceptionally(fallo);
        }

        @Override
        public void onComplete() {
            cuerpo.complete(conversion.apply(leido.toByteArray()));
        }
    }
}
