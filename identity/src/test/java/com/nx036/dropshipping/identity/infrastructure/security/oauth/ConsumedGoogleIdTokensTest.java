package com.nx036.dropshipping.identity.infrastructure.security.oauth;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConsumedGoogleIdTokensTest {

    private static final Instant IN_ONE_HOUR = Instant.now().plus(Duration.ofHours(1));

    @Test
    void without_redis_the_same_token_works_only_once() {
        ConsumedGoogleIdTokens consumed = new ConsumedGoogleIdTokens(null);

        assertThat(consumed.isFirstUse("token-a", IN_ONE_HOUR)).isTrue();
        assertThat(consumed.isFirstUse("token-a", IN_ONE_HOUR)).isFalse();
        assertThat(consumed.isFirstUse("token-b", IN_ONE_HOUR)).isTrue();
    }

    @Test
    void without_expiry_or_already_expired_it_is_recorded_anyway() {
        ConsumedGoogleIdTokens consumed = new ConsumedGoogleIdTokens(null);

        assertThat(consumed.isFirstUse("sin-fecha", null)).isTrue();
        assertThat(consumed.isFirstUse("sin-fecha", null)).isFalse();
        assertThat(consumed.isFirstUse("viejo", Instant.now().minus(Duration.ofHours(2)))).isTrue();
        assertThat(consumed.isFirstUse("viejo", Instant.now().minus(Duration.ofHours(2)))).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void with_redis_the_fingerprint_is_recorded_and_never_the_token() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true, false);
        ConsumedGoogleIdTokens consumed = new ConsumedGoogleIdTokens(redis);

        assertThat(consumed.isFirstUse("eyJ.secreto.firma", IN_ONE_HOUR)).isTrue();
        assertThat(consumed.isFirstUse("eyJ.secreto.firma", IN_ONE_HOUR)).isFalse();
        // Un token en claro en Redis sería una credencial en reposo: se guarda su SHA-256.
        verify(values, times(2)).setIfAbsent(startsWith("nx:google:id-token:"), eq("1"), any(Duration.class));
        verify(values, never()).setIfAbsent(eq("nx:google:id-token:eyJ.secreto.firma"), anyString(),
                any(Duration.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void if_redis_does_not_respond_memory_is_used_instead_of_locking_everyone_out() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("caído"));
        ConsumedGoogleIdTokens consumed = new ConsumedGoogleIdTokens(redis);

        assertThat(consumed.isFirstUse("token", IN_ONE_HOUR)).isTrue();
        assertThat(consumed.isFirstUse("token", IN_ONE_HOUR)).isFalse();
    }
}
