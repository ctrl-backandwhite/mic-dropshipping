package com.nx036.dropshipping.infrastructure;

import com.nx036.dropshipping.application.service.StartupWarmup;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.FileSystemResource;

import java.beans.Introspector;
import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La sonda de disponibilidad solo puede depender de lo que de verdad impide atender.
 *
 * <p>QUÉ SE ROMPÍA. El grupo {@code readiness} incluía {@code db,redis,opensearch}. Ese grupo decide
 * a quién manda peticiones el Service de Kubernetes, así que una caída de Redis o de OpenSearch
 * sacaba de rotación a TODAS las réplicas a la vez y la tienda devolvía 503 con la JVM y Postgres
 * sanos.
 *
 * <p>Y lo que lo hace absurdo es que los dos son opcionales POR DISEÑO: la búsqueda degrada a SQL y
 * la caché a Caffeine. El código sabía seguir funcionando sin ellos; la sonda lo mataba antes de que
 * pudiera demostrarlo.
 *
 * <p>Esta prueba existe porque el error se comete al revés de como se piensa: añadir una dependencia
 * a {@code readiness} PARECE más riguroso —«si Redis no está, no estamos listos»— y es precisamente
 * lo que convierte una degradación en una caída total. Quien añada la siguiente tiene que justificar
 * por qué su ausencia impide atender, no solo que sea importante.
 */
class ReadinessProbeTest {

    @Test
    @DisplayName("readiness solo depende de la base de datos y del calentamiento de arranque")
    void theProbeDoesNotTakeOutOfRotationOverAnOptionalDependency() {
        Properties configuration = loadApplicationYml();

        String readiness = configuration.getProperty("management.endpoint.health.group.readiness.include");

        // `startupWarmup` (18-dic-2026) pasa la vara de arriba: NO es una dependencia externa que
        // pueda caerse con el pod ya atendiendo. Solo retiene a un pod RECIÉN arrancado hasta tener calientes
        // sus precios, con un tope (120 s) y aceptando igual si falla, así que no puede sacar de rotación a las
        // réplicas que ya sirven ni dejar a ninguna fuera para siempre. Sin él, cada despliegue dejaba la
        // tienda en pods fríos durante minutos.
        assertThat(readiness).as("grupo readiness de application.yml")
                .isEqualTo("db," + Introspector.decapitalize(StartupWarmup.class.getSimpleName()));
    }

    @Test
    @DisplayName("liveness no mira dependencias externas: solo que el proceso esté vivo")
    void theLivenessProbeDoesNotKillTheJvmOverADownDependency() {
        // Si `liveness` mirase la base de datos, un corte de red con Postgres haría que Kubernetes
        // REINICIARA los pods en bucle en vez de esperar a que la base volviera.
        Properties configuration = loadApplicationYml();

        String liveness = configuration.getProperty("management.endpoint.health.group.liveness.include");

        assertThat(liveness).as("grupo liveness de application.yml").isEqualTo("livenessState");
    }

    private Properties loadApplicationYml() {
        YamlPropertiesFactoryBean factoria = new YamlPropertiesFactoryBean();
        factoria.setResources(new FileSystemResource(Path.of("src/main/resources/application.yml").toFile()));
        Properties properties = factoria.getObject();
        assertThat(properties).as("application.yml").isNotNull();
        return properties;
    }
}
