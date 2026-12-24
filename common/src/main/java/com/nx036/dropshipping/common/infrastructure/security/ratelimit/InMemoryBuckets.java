package com.nx036.dropshipping.common.infrastructure.security.ratelimit;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Los cubos en memoria, con tope y caducidad, en un almacén POR REGLA (lo que va en la clave antes del primer
 * {@code :}). Con uno solo, quien podía inventar claves —el identificador de tienda de los webhooks— llenaba el tope y
 * expulsaba los cubos del acceso, que volvían a nacer llenos. La caducidad supera al periodo más largo de cualquier
 * regla (un día): un cubo que se olvida ya se había vuelto a llenar.
 */
public class InMemoryBuckets {

    static final long TOPE = 100_000;
    private static final Duration UNUSED = Duration.ofHours(25);

    private final long tope;
    private final Map<String, Cache<String, Bucket>> byRule = new ConcurrentHashMap<>();

    public InMemoryBuckets() {
        this(TOPE);
    }

    InMemoryBuckets(long tope) {
        this.tope = tope;
    }

    public Bucket bucket(String clave, long capacity, Duration period) {
        int cutoff = clave.indexOf(':');
        String rule = cutoff < 0 ? clave : clave.substring(0, cutoff);
        Cache<String, Bucket> buckets = byRule.computeIfAbsent(rule, r -> Caffeine.newBuilder().maximumSize(tope)
                .expireAfterAccess(UNUSED).executor(Runnable::run).build());
        return buckets.get(clave,
                k -> Bucket.builder()
                        .addLimit(Bandwidth.builder().capacity(capacity).refillIntervally(capacity, period).build())
                        .build());
    }

    public void vacia() {
        byRule.clear();
    }
}
