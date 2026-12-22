package com.nexaplatform.dropshipping.infrastructure.security.oauth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Redis puede desalojar claves: una revocación desalojada no puede devolver la vida a un testigo. */
class RevocacionQueNoSeOlvidaTest {

    private final Map<String, Long> tabla = new HashMap<>();

    private final RevocacionesGuardadas guardadas = new RevocacionesGuardadas() {
        @Override
        public void guarda(String sujeto, long epochSegundos) {
            tabla.merge(sujeto, epochSegundos, Math::max);
        }

        @Override
        public OptionalLong busca(String sujeto) {
            return tabla.containsKey(sujeto) ? OptionalLong.of(tabla.get(sujeto)) : OptionalLong.empty();
        }
    };

    @SuppressWarnings("unchecked")
    private static StringRedisTemplate redisVacio() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
        return redis;
    }

    @Test
    @DisplayName("la revocación sigue en pie aunque Redis haya desalojado la clave y el proceso sea otro")
    void sobreviveAlDesalojo() {
        long antes = Instant.now().getEpochSecond() - 60;
        new JwtRevocationService(redisVacio(), guardadas).revokeAllForClient("usuario");

        JwtRevocationService otraReplica = new JwtRevocationService(redisVacio(), guardadas);

        assertThat(otraReplica.isStillValid("usuario", antes)).isFalse();
        assertThat(otraReplica.isStillValid("otro", antes)).isTrue();
    }

    @Test
    @DisplayName("si la base no contesta, no se deja a todo el mundo fuera")
    void sinBase() {
        RevocacionesGuardadas rota = mock(RevocacionesGuardadas.class);
        when(rota.busca("usuario")).thenThrow(new IllegalStateException("sin conexión"));

        assertThat(new JwtRevocationService(redisVacio(), rota).isStillValid("usuario", 1)).isTrue();
    }
}
