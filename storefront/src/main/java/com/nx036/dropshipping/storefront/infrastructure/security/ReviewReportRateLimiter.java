package com.nx036.dropshipping.storefront.infrastructure.security;

import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.infrastructure.security.CdnGeolocation;
import com.nx036.dropshipping.common.infrastructure.security.ClientIpResolver;
import com.nx036.dropshipping.common.infrastructure.security.ratelimit.BucketFactory;
import com.nx036.dropshipping.storefront.api.exception.ReviewRateLimitedException;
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

    static final long USER_PER_HOUR = 10;
    static final long USER_PER_DAY = 30;
    static final long IP_PER_HOUR = 30;

    private final BucketFactory bucketFactory;
    private final CdnGeolocation cdn;
    private final Map<String, Bucket> locales = new ConcurrentHashMap<>();

    @Value("${nexadrop.ratelimit.enabled:true}")
    private boolean enabled = true;

    @Value("${nexadrop.security.trusted-proxy-count:1}")
    private int trustedProxyCount;

    @Autowired
    public ReviewReportRateLimiter(BucketFactory bucketFactory, CdnGeolocation cdn) {
        this.cdn = cdn;
        this.bucketFactory = bucketFactory;
    }

    private record Rule(String name, String clave, long capacity, Duration period) {
    }

    /**
     * @param userId el sujeto AUTENTICADO
     * @throws ReviewRateLimitedException si algún cubo no admite la petición
     */
    public void check(HttpServletRequest req, String userId) {
        if (!enabled) {
            return;
        }
        List<Rule> rules = List.of(
                new Rule("report.ip", "report.ip:" + ClientIpResolver.resolve(req, trustedProxyCount, cdn), IP_PER_HOUR,
                        Duration.ofHours(1)),
                new Rule("report.user.hour", "report.user.hour:" + userId, USER_PER_HOUR, Duration.ofHours(1)),
                new Rule("report.user.day", "report.user.day:" + userId, USER_PER_DAY, Duration.ofDays(1)));
        List<Bucket> buckets = rules.stream().map(this::bucket).toList();
        for (int i = 0; i < rules.size(); i++) {
            EstimationProbe estimacion = buckets.get(i).estimateAbilityToConsume(1);
            if (!estimacion.canBeConsumed()) {
                throw rejection(rules.get(i), estimacion.getNanosToWaitForRefill());
            }
        }
        for (int i = 0; i < rules.size(); i++) {
            ConsumptionProbe probe = buckets.get(i).tryConsumeAndReturnRemaining(1);
            if (!probe.isConsumed()) {
                throw rejection(rules.get(i), probe.getNanosToWaitForRefill());
            }
        }
    }

    private static ReviewRateLimitedException rejection(Rule rule, long nanos) {
        return new ReviewRateLimitedException(ErrorCode.REVIEW_REPORT_RATE_LIMITED, rule.name(),
                Math.max(1, TimeUnit.NANOSECONDS.toSeconds(nanos)));
    }

    private Bucket bucket(Rule r) {
        try {
            if (bucketFactory != null) {
                return bucketFactory.resolve(r.clave(), r.capacity(), r.period());
            }
        } catch (RuntimeException e) {
            log.warn("::> [RATELIMIT] cupo distribuido no disponible para '{}', se degrada al cubo local: {}", r.name(),
                    e.toString());
        }
        return locales.computeIfAbsent(r.clave(),
                k -> Bucket.builder().addLimit(
                        Bandwidth.builder().capacity(r.capacity()).refillIntervally(r.capacity(), r.period()).build())
                        .build());
    }

    /** Gancho de pruebas, como {@code ReviewRateLimiter.reset()}. */
    public void reset() {
        locales.clear();
    }
}
