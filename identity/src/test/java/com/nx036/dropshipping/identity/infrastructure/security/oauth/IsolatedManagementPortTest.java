package com.nx036.dropshipping.identity.infrastructure.security.oauth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El puerto de gestión solo cuenta como aislado cuando LO ESTÁ de verdad.
 *
 * <p>QUÉ ESTÁ EN JUEGO, y por eso esta prueba existe. Para que las sondas de Kubernetes y el
 * raspado de métricas lleguen a {@code /actuator} sin pasar por {@code ROLE_ADMIN}, hay una cadena
 * de seguridad que <b>permite todo lo que entra por el puerto de gestión</b>. Eso es seguro
 * mientras ese puerto exista y el Ingress no lo enrute.
 *
 * <p>Si la propiedad no está puesta, el puerto de gestión ES el de la aplicación — y esa misma
 * regla abriría la tienda entera a cualquiera, sin sesión y sin aviso. No hay forma de notarlo
 * mirando: la aplicación arranca, responde, y simplemente deja de pedir credenciales.
 *
 * <p>Por eso el valor se valida en un sitio y se prueba aquí caso por caso. Cualquier cosa que no
 * sea un puerto distinto y positivo tiene que dar 0, que es «no hay puerto aparte».
 */
class IsolatedManagementPortTest {

    private static final int APPLICATION_PORT = 18082;

    private int resolves(String propertyValue) {
        DefaultSecurityConfig config = new DefaultSecurityConfig();
        ReflectionTestUtils.setField(config, "puertoDeGestion", propertyValue);
        ReflectionTestUtils.setField(config, "puertoDeLaAplicacion", APPLICATION_PORT);
        return config.managementPortIsolated();
    }

    @Test
    @DisplayName("con un puerto distinto, ese es el de gestión")
    void withADifferentPortItIsIsolated() {
        assertThat(resolves("9090")).isEqualTo(9090);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "0", "-1", "nueve mil", "9090a"})
    @DisplayName("cualquier valor que no sea un puerto válido significa «no hay puerto aparte»")
    void whatIsNotAPortDoesNotIsolate(String valor) {
        assertThat(resolves(valor)).as("con el valor «%s» NO puede haber cadena permisiva", valor).isZero();
    }

    @Test
    @DisplayName("sin la propiedad tampoco")
    void withoutPropertyDoesNotIsolate() {
        assertThat(resolves(null)).isZero();
    }

    @Test
    @DisplayName("el MISMO puerto que la aplicación no aísla nada")
    void theSamePortDoesNotIsolate() {
        // Es el caso que de verdad da miedo: la propiedad está puesta, parece configurado, y la
        // regla permisiva acabaría aplicándose al puerto por el que entra internet.
        assertThat(resolves(String.valueOf(APPLICATION_PORT)))
                .as("si el puerto de gestión es el de la aplicación, permitir todo ahí abre la tienda").isZero();
    }
}
