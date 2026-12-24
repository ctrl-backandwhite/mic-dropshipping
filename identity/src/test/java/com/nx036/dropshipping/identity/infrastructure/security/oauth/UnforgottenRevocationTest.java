package com.nx036.dropshipping.identity.infrastructure.security.oauth;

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
class UnforgottenRevocationTest {

    private final Map<String, Long> table = new HashMap<>();

    private final StoredRevocations storedOnes = new StoredRevocations() {
        @Override
        public void store(String subject, long epochSeconds) {
            table.merge(subject, epochSeconds, Math::max);
        }

        @Override
        public OptionalLong lookUp(String subject) {
            return table.containsKey(subject) ? OptionalLong.of(table.get(subject)) : OptionalLong.empty();
        }
    };

    @SuppressWarnings("unchecked")
    private static StringRedisTemplate emptyRedis() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
        return redis;
    }

    @Test
    @DisplayName("la revocación sigue en pie aunque Redis haya desalojado la clave y el proceso sea otro")
    void survivesEviction() {
        long before = Instant.now().getEpochSecond() - 60;
        new JwtRevocationService(emptyRedis(), storedOnes).revokeAllForClient("usuario");

        JwtRevocationService anotherReplica = new JwtRevocationService(emptyRedis(), storedOnes);

        assertThat(anotherReplica.isStillValid("usuario", before)).isFalse();
        assertThat(anotherReplica.isStillValid("otro", before)).isTrue();
    }

    @Test
    @DisplayName("si la base no contesta, no se deja a todo el mundo fuera")
    void withoutDatabase() {
        StoredRevocations broken = mock(StoredRevocations.class);
        when(broken.lookUp("usuario")).thenThrow(new IllegalStateException("sin conexión"));

        assertThat(new JwtRevocationService(emptyRedis(), broken).isStillValid("usuario", 1)).isTrue();
    }
}
