package com.nexaplatform.dropshipping.infrastructure.scheduling;

import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/**
 * Que un trabajo programado ocurra UNA vez, no una por réplica.
 *
 * <p>QUÉ SE ROMPÍA. El backend tiene 22 métodos {@code @Scheduled} y el despliegue corre con 2 a 6
 * réplicas. Los que vacían una cola están bien —el outbox reclama filas con
 * {@code FOR UPDATE SKIP LOCKED} y la cola de correo con un {@code UPDATE} condicional, y ahí
 * repartir trabajo es exactamente lo que se quiere—, pero los que tienen que ocurrir una sola vez
 * se ejecutaban N veces a la vez.
 *
 * <p>Y tres servicios se «protegían» con un {@code AtomicBoolean}. Eso es un cerrojo POR JVM: entre
 * pods no hace absolutamente nada. Parece protección y no lo es, que es peor que no tener ninguna,
 * porque quien lo lee deja de buscar el problema.
 *
 * <p>NO SE PONE EN TODOS. Un cerrojo sobre un vaciador de cola lo empeora: pasa de seis réplicas
 * repartiéndose el trabajo a cinco mirando. La regla para decidir es «¿qué pasa si esto corre dos
 * veces a la vez?» — si la respuesta es «se reparten el trabajo», no lleva cerrojo; si es «se manda
 * el correo dos veces» o «se gasta la cuota dos veces», sí.
 *
 * <p>Cada trabajo declara su {@code lockAtMostFor}: el tiempo tras el cual el cerrojo se suelta
 * aunque la réplica que lo cogió haya muerto. Tiene que ser MAYOR que lo que el trabajo tarda —si
 * no, otra réplica entra mientras la primera sigue— y no mucho mayor, porque una réplica muerta
 * bloquea el trabajo hasta esa hora.
 */
@Configuration
@EnableSchedulerLock(defaultLockAtMostFor = "PT10M")
public class CerrojoDeTrabajosConfig {

    @Bean
    LockProvider lockProvider(DataSource dataSource) {
        return new JdbcTemplateLockProvider(
                JdbcTemplateLockProvider.Configuration.builder().withJdbcTemplate(new JdbcTemplate(dataSource))
                        // Con la hora de la BASE DE DATOS, no la de la JVM: con varias réplicas, un reloj
                        // desajustado en una de ellas suelta el cerrojo antes de tiempo o lo retiene de más,
                        // y eso es indistinguible de un fallo del trabajo.
                        .usingDbTime().build());
    }
}
