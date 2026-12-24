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
public final class BoundedBody {

    /** Tope para una confirmación: un «recibido», un identificador, la divisa de una tienda. */
    public static final int ACKNOWLEDGEMENT = 64 * 1024;

    private BoundedBody() {
    }

    /** Texto; lo que pase del tope se descarta, porque solo interesa el principio. */
    public static HttpResponse.BodyHandler<String> text(int tope, Duration deadline) {
        return info -> new Reader<>(tope, deadline, false, bytes -> new String(bytes, StandardCharsets.UTF_8));
    }

    /** Fichero entero o nada: si pasa del tope falla, porque medio fichero no sirve. */
    public static HttpResponse.BodyHandler<byte[]> fullBytes(long tope, Duration deadline) {
        return info -> new Reader<>(tope, deadline, true, Function.identity());
    }

    private static final class Reader<T> implements HttpResponse.BodySubscriber<T> {

        private final CompletableFuture<T> body = new CompletableFuture<>();
        private final ByteArrayOutputStream readNotice = new ByteArrayOutputStream();
        private final long tope;
        private final Duration deadline;
        private final boolean whole;
        private final Function<byte[], T> conversion;
        private Flow.Subscription subscription;

        private Reader(long tope, Duration deadline, boolean whole, Function<byte[], T> conversion) {
            this.tope = tope;
            this.deadline = deadline;
            this.whole = whole;
            this.conversion = conversion;
        }

        @Override
        public CompletionStage<T> getBody() {
            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription newOne) {
            subscription = newOne;
            body.orTimeout(deadline.toMillis(), TimeUnit.MILLISECONDS).whenComplete((valor, error) -> {
                if (error != null) {
                    newOne.cancel();
                }
            });
            newOne.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> chunks) {
            for (ByteBuffer chunk : chunks) {
                if (body.isDone()) {
                    return;
                }
                long gap = tope - readNotice.size();
                boolean surplus = chunk.remaining() > gap;
                byte[] data = new byte[(int) Math.min(chunk.remaining(), gap)];
                chunk.get(data);
                readNotice.writeBytes(data);
                if (surplus) {
                    cutShort();
                }
            }
        }

        private void cutShort() {
            if (whole) {
                body.completeExceptionally(new IOException("La respuesta pasa del tope de " + tope + " bytes"));
            } else {
                body.complete(conversion.apply(readNotice.toByteArray()));
            }
            subscription.cancel();
        }

        @Override
        public void onError(Throwable failure) {
            body.completeExceptionally(failure);
        }

        @Override
        public void onComplete() {
            body.complete(conversion.apply(readNotice.toByteArray()));
        }
    }
}
