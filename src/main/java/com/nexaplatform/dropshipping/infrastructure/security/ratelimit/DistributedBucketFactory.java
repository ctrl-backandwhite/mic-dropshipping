package com.nexaplatform.dropshipping.infrastructure.security.ratelimit;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.function.SingletonSupplier;

import java.time.Duration;
import java.util.function.Supplier;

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
 *
 * <p>Y DEBAJO DE ESE FALLO HABÍA OTRO. Con los nombres ya arreglados, el contexto siguió sin
 * levantar: {@code No qualifying bean of type 'io.lettuce.core.RedisClient'}. Spring Boot
 * autoconfigura {@code LettuceConnectionFactory} y {@code RedisTemplate}, pero NUNCA el cliente
 * crudo de Lettuce, que es lo que pide Bucket4j. Esta clase llevaba desde el primer día pidiendo
 * un bean que la aplicación no tiene y nadie se había enterado.
 *
 * <p>Así que lo crea ella, desde {@link DataRedisConnectionDetails} — la MISMA fuente que usa la
 * autoconfiguración para su propia conexión, no un juego aparte de {@code @Value}. Si mañana el
 * host sale de un secreto o de una conexión de servicio en vez de una variable, esto lo sigue.
 */
@Configuration
@ConditionalOnProperty(prefix = "nexadrop.ratelimit", name = "redis-enabled", havingValue = "true")
public class DistributedBucketFactory {

    /**
     * El cliente crudo de Lettuce que pide Bucket4j, que la aplicación no tenía.
     *
     * <p>{@code destroyMethod} explícito: sin cerrarlo al apagar quedan hilos de E/S y una conexión
     * abierta en cada reinicio, y con los despliegues de este proyecto eso se acumula.
     */
    @Bean(destroyMethod = "shutdown")
    RedisClient clienteDeLettuceParaElCupo(DataRedisConnectionDetails conexion) {
        DataRedisConnectionDetails.Standalone servidor = conexion.getStandalone();
        RedisURI.Builder uri = RedisURI.builder().withHost(servidor.getHost()).withPort(servidor.getPort())
                .withDatabase(servidor.getDatabase()).withSsl(conexion.getSslBundle() != null);

        // La contraseña puede venir vacía —en local Redis no la pide— y Lettuce rechaza una cadena
        // vacía como credencial, así que solo se pone cuando hay algo que poner.
        String clave = conexion.getPassword();
        if (clave != null && !clave.isBlank()) {
            String usuario = conexion.getUsername();
            uri = usuario == null || usuario.isBlank()
                    ? uri.withPassword(clave.toCharArray())
                    : uri.withAuthentication(usuario, clave.toCharArray());
        }
        return RedisClient.create(uri.build());
    }

    /**
     * La fábrica de cupos sobre Redis. <b>La conexión se abre en la PRIMERA petición, no al
     * arrancar.</b>
     *
     * <p>Conectar aquí convertiría a Redis en dependencia dura del arranque: con Redis caído la
     * aplicación no levantaría. Eso contradice la decisión que se acaba de tomar en
     * `application.yml` al sacar `redis` del grupo `readiness` —es una dependencia opcional y el
     * resto del sistema sabe degradar sin ella—, así que no puede serlo por la puerta de atrás.
     */
    @Bean
    BucketFactory bucketFactoryEnRedis(RedisClient redisClient) {
        Supplier<ProxyManager<String>> conexionPerezosa = SingletonSupplier.of(() -> {
            StatefulRedisConnection<String, byte[]> conexion = redisClient
                    .connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE));
            return LettuceBasedProxyManager.builderFor(conexion)
                    .withExpirationStrategy(
                            ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(Duration.ofMinutes(10)))
                    .build();
        });

        return (key, capacity, period) -> {
            BucketConfiguration cfg = BucketConfiguration.builder()
                    .addLimit(Bandwidth.builder().capacity(capacity).refillIntervally(capacity, period).build())
                    .build();
            return conexionPerezosa.get().builder().build("nx036:rl:" + key, () -> cfg);
        };
    }
}
