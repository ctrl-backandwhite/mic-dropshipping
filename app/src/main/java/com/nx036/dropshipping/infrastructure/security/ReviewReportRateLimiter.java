package com.nx036.dropshipping.infrastructure.security;

import com.nx036.dropshipping.common.infrastructure.security.ClientIpResolver;
import com.nx036.dropshipping.common.infrastructure.security.GeolocalizacionDelCdn;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Freno de las DENUNCIAS de reseñas: 10 por hora y 30 por día por usuario, 30 por hora por IP.
 *
 * <p>Sin freno, una cuenta podría inundar la bandeja de moderación y el buzón del equipo. Se invoca desde el
 * controlador, con la identidad ya verificada por la seguridad (nunca con un {@code sub} leído de un token sin
 * verificar). Misma {@link BucketFactory} que el resto de límites: en PRO es Redis, compartido entre réplicas, y
 * si falla se degrada al cubo local en vez de abrir sin freno.
 *
 * <p>Se comprueba en todos los cubos antes de consumir en ninguno: una petición rechazada por uno no gasta los
 * otros.
 */
@Slf4j
@Component
public class ReviewReportRateLimiter {

    static final long USUARIO_POR_HORA = 10;
    static final long USUARIO_POR_DIA = 30;
    static final long IP_POR_HORA = 30;

    private final BucketFactory bucketFactory;
    private final GeolocalizacionDelCdn cdn;
    private final Map<String, Bucket> locales = new ConcurrentHashMap<>();

    @Value("${nexadrop.ratelimit.enabled:true}")
    private boolean enabled = true;

    @Value("${nexadrop.security.trusted-proxy-count:1}")
    private int trustedProxyCount;

    @Autowired
    public ReviewReportRateLimiter(BucketFactory bucketFactory, GeolocalizacionDelCdn cdn) {
        this.cdn = cdn;
        this.bucketFactory = bucketFactory;
    }

    private record Regla(String nombre, String clave, long capacidad, Duration periodo) {
    }

    /**
     * @param userId el sujeto AUTENTICADO
     * @throws ReviewRateLimitedException si algún cubo no admite la petición
     */
    public void comprueba(HttpServletRequest req, String userId) {
        if (!enabled) {
            return;
        }
        List<Regla> reglas = List.of(
                new Regla("report.ip", "report.ip:" + ClientIpResolver.resolve(req, trustedProxyCount, cdn),
                        IP_POR_HORA, Duration.ofHours(1)),
                new Regla("report.user.hour", "report.user.hour:" + userId, USUARIO_POR_HORA, Duration.ofHours(1)),
                new Regla("report.user.day", "report.user.day:" + userId, USUARIO_POR_DIA, Duration.ofDays(1)));
        List<Bucket> cubos = reglas.stream().map(this::cubo).toList();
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
        return new ReviewRateLimitedException(ErrorCode.REVIEW_REPORT_RATE_LIMITED, regla.nombre(),
                Math.max(1, TimeUnit.NANOSECONDS.toSeconds(nanos)));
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

    /** Gancho de pruebas, como {@code ReviewRateLimiter.reset()}. */
    public void reset() {
        locales.clear();
    }
}
