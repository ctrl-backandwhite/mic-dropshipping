package com.nexaplatform.dropshipping.infrastructure.security.ratelimit;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;

import java.time.Duration;

/**
 * El almacén de cubos en memoria, con tope y caducidad. La caducidad supera al periodo más largo de cualquier regla
 * (un día): un cubo que se olvida ya se había vuelto a llenar.
 */
public final class CubosEnMemoria {

    static final long TOPE = 100_000;
    private static final Duration SIN_USO = Duration.ofHours(25);

    private CubosEnMemoria() {
    }

    public static Cache<String, Bucket> nuevos() {
        return Caffeine.newBuilder().maximumSize(TOPE).expireAfterAccess(SIN_USO).build();
    }
}
