package com.nexaplatform.dropshipping.infrastructure.security.ratelimit;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Implementación en memoria: el cupo es POR PROCESO, así que con N réplicas el límite real es N
 * veces el configurado. Vale para desarrollo y para una sola instancia; la cuota compartida la da
 * {@link DistributedBucketFactory}.
 *
 * <p>Las dos se excluyen por la MISMA propiedad, no por el nombre del bean. Antes esta llevaba
 * {@code @ConditionalOnMissingBean(name = "distributedBucketFactory")}, que depende del orden de
 * escaneo —Spring solo lo garantiza en autoconfiguración, no en un {@code @Component}— y además
 * ataba la exclusión a un nombre que la otra clase ya no usa.
 */
@Component
@ConditionalOnProperty(prefix = "nexadrop.ratelimit", name = "redis-enabled", havingValue = "false", matchIfMissing = true)
public class InMemoryBucketFactory implements BucketFactory {

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    @Override
    public Bucket resolve(String key, long capacity, Duration period) {
        return buckets.computeIfAbsent(key, k -> Bucket.builder()
                .addLimit(Bandwidth.builder().capacity(capacity).refillIntervally(capacity, period).build()).build());
    }

    /** Aquí es donde vive de verdad la cuota consumida, así que aquí es donde hay que vaciarla. */
    @Override
    public void clear() {
        buckets.clear();
    }
}
