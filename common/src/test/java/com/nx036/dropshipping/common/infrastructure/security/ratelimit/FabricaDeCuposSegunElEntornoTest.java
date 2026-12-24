package com.nx036.dropshipping.common.infrastructure.security.ratelimit;

import io.lettuce.core.RedisClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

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

    /**
     * El contexto recibe lo MISMO que recibe la aplicación: los datos de conexión que autoconfigura
     * Spring Boot. Nada más.
     *
     * <p>Antes aquí se inyectaba un {@code RedisClient} simulado, y eso tapó el segundo fallo: la
     * aplicación NO tiene ningún bean de ese tipo —Spring Boot autoconfigura
     * {@code LettuceConnectionFactory}, nunca el cliente crudo de Lettuce— así que la prueba pasaba
     * y el contexto real seguía sin levantar. Regalarle a una prueba una dependencia que el sistema
     * no tiene es prueba de otra cosa.
     */
    private final ApplicationContextRunner contexto = new ApplicationContextRunner()
            .withBean(DataRedisConnectionDetails.class, () -> new DataRedisConnectionDetails() {
                @Override
                public DataRedisConnectionDetails.Standalone getStandalone() {
                    return DataRedisConnectionDetails.Standalone.of("localhost", 6379);
                }
            }).withUserConfiguration(DistributedBucketFactory.class, InMemoryBucketFactory.class);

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
    @DisplayName("la configuración se trae su propio cliente de Lettuce")
    void laConfiguracionCreaElClienteQueLaAplicacionNoTiene() {
        // ESTE es el agujero que costó el segundo CrashLoopBackOff. Bucket4j pide un RedisClient
        // crudo; Spring Boot no lo autoconfigura. Si algún día alguien lo quita de aquí creyendo que
        // viene de serie, esta prueba lo dice antes que Kubernetes.
        contexto.withPropertyValues("nexadrop.ratelimit.redis-enabled=true").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasSingleBean(RedisClient.class);
        });
    }

    @Test
    @DisplayName("montar la fábrica no abre la conexión: Redis no es dependencia del arranque")
    void elArranqueNoDependeDeQueRedisEsteVivo() {
        // El contexto de esta prueba apunta a localhost:6379, donde no hay nada. Que levante es la
        // prueba de que la conexión es perezosa. Si volviera a abrirse al crear el bean, la
        // aplicación no arrancaría con Redis caído — justo después de haberlo sacado de `readiness`
        // por ser una dependencia opcional.
        contexto.withPropertyValues("nexadrop.ratelimit.redis-enabled=true").run(ctx -> assertThat(ctx).hasNotFailed());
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
