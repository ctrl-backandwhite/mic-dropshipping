package com.nexaplatform.dropshipping.infrastructure.security.ratelimit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class CubosEnMemoriaTest {

    private static final Duration HORA = Duration.ofHours(1);

    @Test
    @DisplayName("llenar de claves una regla no expulsa los cubos de acceso")
    void unaReglaNoExpulsaAOtra() {
        CubosEnMemoria cubos = new CubosEnMemoria(2);
        cubos.cubo("auth.login.api:10:victima", 1, HORA).tryConsume(1);

        for (int i = 0; i < 50; i++) {
            cubos.cubo("inbound.shop:240:inventada-" + i, 240, HORA).tryConsume(1);
        }

        assertThat(cubos.cubo("auth.login.api:10:victima", 1, HORA).tryConsume(1)).isFalse();
    }

    @Test
    @DisplayName("dentro de una regla el tope se cumple, y vaciar devuelve el cupo")
    void topeYVaciado() {
        CubosEnMemoria cubos = new CubosEnMemoria(1);
        cubos.cubo("r:a", 1, HORA).tryConsume(1);
        cubos.vacia();

        assertThat(cubos.cubo("r:a", 1, HORA).tryConsume(1)).isTrue();
    }
}
