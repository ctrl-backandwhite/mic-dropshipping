package com.nexaplatform.dropshipping.infrastructure.security.ratelimit;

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
public class CubosEnMemoria {

    static final long TOPE = 100_000;
    private static final Duration SIN_USO = Duration.ofHours(25);

    private final long tope;
    private final Map<String, Cache<String, Bucket>> porRegla = new ConcurrentHashMap<>();

    public CubosEnMemoria() {
        this(TOPE);
    }

    CubosEnMemoria(long tope) {
        this.tope = tope;
    }

    public Bucket cubo(String clave, long capacidad, Duration periodo) {
        int corte = clave.indexOf(':');
        String regla = corte < 0 ? clave : clave.substring(0, corte);
        Cache<String, Bucket> cubos = porRegla.computeIfAbsent(regla, r -> Caffeine.newBuilder().maximumSize(tope)
                .expireAfterAccess(SIN_USO).executor(Runnable::run).build());
        return cubos.get(clave,
                k -> Bucket.builder()
                        .addLimit(Bandwidth.builder().capacity(capacidad).refillIntervally(capacidad, periodo).build())
                        .build());
    }

    public void vacia() {
        porRegla.clear();
    }
}
