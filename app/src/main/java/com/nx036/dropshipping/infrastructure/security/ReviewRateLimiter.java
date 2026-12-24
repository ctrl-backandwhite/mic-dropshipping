package com.nx036.dropshipping.infrastructure.security;

import com.nx036.dropshipping.common.infrastructure.security.ClientIpResolver;
import com.nx036.dropshipping.common.infrastructure.security.GeolocalizacionDelCdn;
import com.nx036.dropshipping.api.exception.ReviewRateLimitedException;
import com.nx036.dropshipping.common.infrastructure.security.ratelimit.BucketFactory;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.EstimationProbe;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Freno de la PUBLICACIÓN de reseñas: 3 por hora y 10 por día por usuario, 10 por hora por IP.
 *
 * <p>Publicar una reseña con fotos cuesta CPU (decodificar y codificar WebP), memoria y disco del bucket.
 *
 * <p><b>Por qué no vive en {@link RateLimitFilter}.</b> El filtro decide sobre la URI CRUDA y con un
 * {@code sub} leído de un JWT sin verificar. Lo primero se esquivaba con {@code /%72eviews} (Spring casa la
 * ruta ya decodificada y llegaba igualmente al controlador); lo segundo dejaba a cualquiera gastar el cupo
 * de otro usuario con un token inventado. Aquí se invoca desde un interceptor que corre cuando el
 * despachador YA resolvió la ruta y la seguridad YA verificó la identidad ({@code Authentication}), y antes
 * de que el multipart se lea (ver {@code spring.servlet.multipart.resolve-lazily}).
 *
 * <p>Usa la misma {@link BucketFactory} que el resto de límites: en PRO es Redis, compartido entre réplicas.
 * Si el cupo distribuido falla, degrada al cubo local en vez de abrir sin freno.
 *
 * <p><b>Orden de cobro.</b> Primero se COMPRUEBA en los tres cubos ({@code estimateAbilityToConsume}, que no
 * gasta) y solo si los tres admiten se consume en los tres: una petición rechazada por un cubo no gasta los
 * otros. No es atómico entre cubos —Bucket4j no ofrece transacciones multi-cubo—: dos peticiones simultáneas
 * pueden pasar la comprobación a la vez, y la segunda que no consiga consumir se rechaza igualmente tras
 * haber gastado los cubos anteriores. Es un error por exceso, hacia el lado seguro.
 */
@Slf4j
@Component
public class ReviewRateLimiter {

    static final long USUARIO_POR_HORA = 3;
    static final long USUARIO_POR_DIA = 10;
    static final long IP_POR_HORA = 10;

    private final BucketFactory bucketFactory;
    private final GeolocalizacionDelCdn cdn;
    private final Map<String, Bucket> locales = new ConcurrentHashMap<>();

    @Value("${nexadrop.ratelimit.enabled:true}")
    private boolean enabled = true;

    @Value("${nexadrop.security.trusted-proxy-count:1}")
    private int trustedProxyCount;

    @Autowired
    public ReviewRateLimiter(BucketFactory bucketFactory, GeolocalizacionDelCdn cdn) {
        this.cdn = cdn;
        this.bucketFactory = bucketFactory;
    }

    private record Regla(String nombre, String clave, long capacidad, Duration periodo) {
    }

    /**
     * @param userId el sujeto AUTENTICADO (verificado por la seguridad), o {@code null} si no hay sesión
     * @throws ReviewRateLimitedException si algún cubo no admite la petición
     */
    public void comprueba(HttpServletRequest req, String userId) {
        if (!enabled) {
            return;
        }
        List<Regla> reglas = new ArrayList<>();
        reglas.add(new Regla("review.ip", "review.ip:" + ClientIpResolver.resolve(req, trustedProxyCount, cdn),
                IP_POR_HORA, Duration.ofHours(1)));
        if (userId != null) {
            reglas.add(
                    new Regla("review.user.hour", "review.user.hour:" + userId, USUARIO_POR_HORA, Duration.ofHours(1)));
            reglas.add(new Regla("review.user.day", "review.user.day:" + userId, USUARIO_POR_DIA, Duration.ofDays(1)));
        }
        List<Bucket> cubos = new ArrayList<>();
        for (Regla r : reglas) {
            cubos.add(cubo(r));
        }
        for (int i = 0; i < reglas.size(); i++) {
            EstimationProbe estimacion = cubos.get(i).estimateAbilityToConsume(1);
            if (!estimacion.canBeConsumed()) {
                throw rechazo(reglas.get(i), estimacion.getNanosToWaitForRefill());
            }
        }
        for (int i = 0; i < reglas.size(); i++) {
            ConsumptionProbe sonda = cubos.get(i).tryConsumeAndReturnRemaining(1);
            if (!sonda.isConsumed()) {
                throw rechazo(reglas.get(i), sonda.getNanosToWaitForRefill());
            }
        }
    }

    private static ReviewRateLimitedException rechazo(Regla regla, long nanos) {
        return new ReviewRateLimitedException(regla.nombre(), Math.max(1, TimeUnit.NANOSECONDS.toSeconds(nanos)));
    }

    private Bucket cubo(Regla r) {
        try {
            if (bucketFactory != null) {
                return bucketFactory.resolve(r.clave(), r.capacidad(), r.periodo());
            }
        } catch (RuntimeException e) {
            log.warn("::> [RATELIMIT] cupo distribuido no disponible para '{}', se degrada al cubo local: {}",
                    r.nombre(), e.toString());
        }
        return locales.computeIfAbsent(r.clave(), k -> Bucket.builder().addLimit(
                Bandwidth.builder().capacity(r.capacidad()).refillIntervally(r.capacidad(), r.periodo()).build())
                .build());
    }

    /** Gancho de pruebas, como {@code RateLimitFilter.reset()}. */
    public void reset() {
        locales.clear();
    }
}
