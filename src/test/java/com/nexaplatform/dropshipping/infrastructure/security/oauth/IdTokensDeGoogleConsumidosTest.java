package com.nexaplatform.dropshipping.infrastructure.security.oauth;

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

class IdTokensDeGoogleConsumidosTest {

    private static final Instant DENTRO_DE_UNA_HORA = Instant.now().plus(Duration.ofHours(1));

    @Test
    void sin_redis_el_mismo_token_solo_vale_una_vez() {
        IdTokensDeGoogleConsumidos consumidos = new IdTokensDeGoogleConsumidos(null);

        assertThat(consumidos.primerUso("token-a", DENTRO_DE_UNA_HORA)).isTrue();
        assertThat(consumidos.primerUso("token-a", DENTRO_DE_UNA_HORA)).isFalse();
        assertThat(consumidos.primerUso("token-b", DENTRO_DE_UNA_HORA)).isTrue();
    }

    @Test
    void sin_caducidad_o_ya_caducado_se_anota_igual() {
        IdTokensDeGoogleConsumidos consumidos = new IdTokensDeGoogleConsumidos(null);

        assertThat(consumidos.primerUso("sin-fecha", null)).isTrue();
        assertThat(consumidos.primerUso("sin-fecha", null)).isFalse();
        assertThat(consumidos.primerUso("viejo", Instant.now().minus(Duration.ofHours(2)))).isTrue();
        assertThat(consumidos.primerUso("viejo", Instant.now().minus(Duration.ofHours(2)))).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void con_redis_se_anota_la_huella_y_nunca_el_token() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valores = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valores);
        when(valores.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true, false);
        IdTokensDeGoogleConsumidos consumidos = new IdTokensDeGoogleConsumidos(redis);

        assertThat(consumidos.primerUso("eyJ.secreto.firma", DENTRO_DE_UNA_HORA)).isTrue();
        assertThat(consumidos.primerUso("eyJ.secreto.firma", DENTRO_DE_UNA_HORA)).isFalse();
        // Un token en claro en Redis sería una credencial en reposo: se guarda su SHA-256.
        verify(valores, times(2)).setIfAbsent(startsWith("nx:google:id-token:"), eq("1"), any(Duration.class));
        verify(valores, never()).setIfAbsent(eq("nx:google:id-token:eyJ.secreto.firma"), anyString(),
                any(Duration.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void si_redis_no_responde_se_anota_en_memoria_en_vez_de_dejar_a_todos_fuera() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valores = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valores);
        when(valores.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("caído"));
        IdTokensDeGoogleConsumidos consumidos = new IdTokensDeGoogleConsumidos(redis);

        assertThat(consumidos.primerUso("token", DENTRO_DE_UNA_HORA)).isTrue();
        assertThat(consumidos.primerUso("token", DENTRO_DE_UNA_HORA)).isFalse();
    }
}
