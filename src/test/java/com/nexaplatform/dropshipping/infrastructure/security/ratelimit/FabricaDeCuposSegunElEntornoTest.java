package com.nexaplatform.dropshipping.infrastructure.security.ratelimit;

import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.async.RedisAsyncCommands;
import io.lettuce.core.codec.RedisCodec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Cuál de las dos fábricas de cupo entra, y que la de Redis ARRANQUE.
 *
 * <p>QUÉ SE ROMPIÓ, y por qué esta prueba no existía. {@link DistributedBucketFactory} cuelga de
 * {@code nexadrop.ratelimit.redis-enabled=true}, y esa variable no se había puesto nunca en ningún
 * entorno. Un bean condicional que nadie enciende no lo prueba nadie: la clase es
 * {@code @Configuration} —Spring le da el nombre de la clase en minúscula— y su {@code @Bean} pedía
 * ese MISMO nombre, así que el contexto no levantaba. Al encender la variable en preproducción el
 * 20-oct-2026, el backend entró en CrashLoopBackOff con {@code BeanDefinitionOverrideException}.
 *
 * <p>Lo que lo hizo tolerable fue el despliegue progresivo: el pod viejo siguió sirviendo y la
 * tienda no se cayó. Pero el fallo llevaba escrito desde el primer día y se habría visto con esta
 * prueba, que cuesta milisegundos porque {@code ApplicationContextRunner} monta un contexto mínimo
 * sin levantar la aplicación entera.
 *
 * <p>La regla general: <b>una palanca que nunca se ha encendido no está probada, está sin
 * estrenar.</b>
 */
class FabricaDeCuposSegunElEntornoTest {

    private final ApplicationContextRunner contexto = new ApplicationContextRunner()
            .withBean(RedisClient.class, FabricaDeCuposSegunElEntornoTest::clienteRedisSimulado)
            .withUserConfiguration(DistributedBucketFactory.class, InMemoryBucketFactory.class);

    /**
     * Lettuce simulado hasta donde lo usa la fábrica: {@code connect} y de ahí {@code async}. No se
     * habla con ningún Redis — lo que se comprueba aquí es qué beans entran y que el contexto
     * levante, no que el cupo cuente bien, que eso ya lo cubre {@code Cov03RateLimitFilterTest}.
     */
    @SuppressWarnings("unchecked")
    private static RedisClient clienteRedisSimulado() {
        RedisClient cliente = mock(RedisClient.class);
        StatefulRedisConnection<String, byte[]> conexion = mock(StatefulRedisConnection.class);
        when(cliente.connect(any(RedisCodec.class))).thenReturn(conexion);
        when(conexion.async()).thenReturn(mock(RedisAsyncCommands.class));
        return cliente;
    }

    @Test
    @DisplayName("con el cupo compartido encendido entra la de Redis, y el contexto levanta")
    void conRedisEncendidoElCupoEsCompartido() {
        contexto.withPropertyValues("nexadrop.ratelimit.redis-enabled=true").run(ctx -> {
            // `hasNotFailed` es la mitad que importa: antes fallaba aquí, no en la aserción de abajo.
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasSingleBean(BucketFactory.class);
            assertThat(ctx).doesNotHaveBean(InMemoryBucketFactory.class);
        });
    }

    @Test
    @DisplayName("sin la variable entra la de memoria, que es el comportamiento de siempre")
    void sinLaVariableElCupoEsPorProceso() {
        contexto.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasSingleBean(InMemoryBucketFactory.class);
        });
    }

    @Test
    @DisplayName("nunca hay dos fábricas a la vez")
    void lasDosFabricasSeExcluyen() {
        // Si entraran las dos, quién limita quedaría a merced del orden de escaneo: el cupo sería
        // compartido o por proceso según el día, y eso no se diagnostica desde fuera.
        contexto.withPropertyValues("nexadrop.ratelimit.redis-enabled=true")
                .run(ctx -> assertThat(ctx.getBeansOfType(BucketFactory.class)).hasSize(1));
        contexto.withPropertyValues("nexadrop.ratelimit.redis-enabled=false")
                .run(ctx -> assertThat(ctx.getBeansOfType(BucketFactory.class)).hasSize(1));
    }
}
