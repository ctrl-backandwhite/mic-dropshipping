package com.nexaplatform.dropshipping.infrastructure.security.ratelimit;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Plan 300k req/min — Fase 2: bucket de rate limit en Redis, compartido entre
 * todas las instancias. Cuota global consistente vía operaciones CAS en Lettuce.
 * Activable con {@code nexadrop.ratelimit.redis-enabled=true}.
 *
 * <p>NUNCA HABÍA ARRANCADO. Al encenderlo por primera vez en preproducción el 20-oct-2026 la
 * aplicación entró en CrashLoopBackOff: esta clase es {@code @Configuration}, así que Spring ya
 * registra un bean con el nombre de la clase en minúscula —{@code distributedBucketFactory}— y el
 * {@code @Bean} de abajo pedía EXACTAMENTE ese mismo nombre. {@code BeanDefinitionOverrideException}
 * y el contexto no levanta. Un bean condicional que nadie enciende tampoco se prueba: el fallo
 * llevaba ahí desde que se escribió y solo se ve el día que alguien pone la variable.
 *
 * <p>El bean pasa a llamarse {@code bucketFactoryEnRedis}, y la exclusión con
 * {@link InMemoryBucketFactory} ya no va por el NOMBRE del bean sino por la misma propiedad, que es
 * el patrón que este repositorio usa para la caché. {@code @ConditionalOnMissingBean} sobre un
 * {@code @Component} depende del orden de escaneo y Spring solo lo garantiza en autoconfiguración.
 */
@Configuration
@ConditionalOnProperty(prefix = "nexadrop.ratelimit", name = "redis-enabled", havingValue = "true")
public class DistributedBucketFactory {

    @Bean
    BucketFactory bucketFactoryEnRedis(RedisClient redisClient) {
        StatefulRedisConnection<String, byte[]> connection = redisClient
                .connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE));
        ProxyManager<String> proxy = LettuceBasedProxyManager.builderFor(connection)
                .withExpirationStrategy(
                        ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(Duration.ofMinutes(10)))
                .build();

        return (key, capacity, period) -> {
            BucketConfiguration cfg = BucketConfiguration.builder()
                    .addLimit(Bandwidth.builder().capacity(capacity).refillIntervally(capacity, period).build())
                    .build();
            return proxy.builder().build("nx036:rl:" + key, () -> cfg);
        };
    }
}
