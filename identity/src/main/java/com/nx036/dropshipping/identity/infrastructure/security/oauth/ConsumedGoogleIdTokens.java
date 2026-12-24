package com.nx036.dropshipping.identity.infrastructure.security.oauth;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cada ID token de Google abre UNA sesión, y solo una.
 *
 * <p>El testigo ({@code nonce}) lo genera la app, así que no basta contra la repetición: quien se hiciera con un
 * token lo tendría también, porque va dentro. Lo que sí la impide es no aceptar el mismo token dos veces. Se
 * anota su huella (SHA-256, nunca el token) hasta que caduca; pasado ese momento ya no lo aceptaría la
 * comprobación de caducidad. Lo que se anota es el IDENTIFICADOR del token verificado ({@code jti}, o emisor,
 * cuenta, emisión y testigo), no su texto, que admite varias escrituras para la misma credencial.
 *
 * <p>Va en Redis para que valga entre réplicas. Si Redis no responde se anota en memoria —sirve para la réplica
 * que atiende— en vez de dejar a todo el mundo sin acceso con Google, el mismo criterio que
 * {@link JwtRevocationService}.
 */
@Slf4j
@Component
public class ConsumedGoogleIdTokens {

    private static final String PREFIX = "nx:google:id-token:";
    /** Margen sobre la caducidad, por la tolerancia de reloj con la que se valida. */
    private static final Duration SLACK = Duration.ofMinutes(2);

    private final StringRedisTemplate redis;
    private final ConcurrentHashMap<String, Instant> inMemory = new ConcurrentHashMap<>();

    public ConsumedGoogleIdTokens(@Autowired(required = false) StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** {@code true} solo la PRIMERA vez que se presenta este identificador de token. Atómico. */
    public boolean isFirstUse(String identifier, Instant expiresAt) {
        String fingerprint = fingerprint(identifier);
        Instant until = (expiresAt == null ? Instant.now().plus(Duration.ofHours(1)) : expiresAt).plus(SLACK);
        Duration lifetime = Duration.between(Instant.now(), until);
        if (lifetime.isNegative() || lifetime.isZero()) {
            lifetime = SLACK;
        }
        if (redis != null) {
            try {
                return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(PREFIX + fingerprint, "1", lifetime));
            } catch (RuntimeException e) {
                log.warn("::> [GOOGLE] Redis no responde al anotar un ID token ({}); se anota en memoria",
                        e.getMessage());
            }
        }
        Instant now = Instant.now();
        inMemory.values().removeIf(end -> end.isBefore(now));
        // Lo anotado vive lo mismo que en Redis: un token ya caducado se guarda la holgura, no cero.
        return inMemory.putIfAbsent(fingerprint, now.plus(lifetime)) == null;
    }

    private static String fingerprint(String identifier) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(identifier.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 no disponible", e);
        }
    }
}
