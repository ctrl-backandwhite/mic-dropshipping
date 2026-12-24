package com.nx036.dropshipping.identity.infrastructure.security.captcha;

import com.nx036.dropshipping.identity.api.dto.out.CaptchaChallengeDtoOut;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifica el protocolo ALTCHA del {@link CaptchaService}: un reto legítimo se resuelve y valida una
 * sola vez; cualquier manipulación (número, firma), la reutilización, la caducidad y el modo desactivado
 * se comportan como toca.
 */
class CaptchaServiceTest {

    private CaptchaService service(long maxNumber, long expirySeconds, boolean enabled) {
        CaptchaService s = new CaptchaService();
        ReflectionTestUtils.setField(s, "configuredKey", "clave-fija-de-test-para-hmac");
        ReflectionTestUtils.setField(s, "maxNumber", maxNumber);
        ReflectionTestUtils.setField(s, "expirySeconds", expirySeconds);
        ReflectionTestUtils.setField(s, "enabled", enabled);
        ReflectionTestUtils.invokeMethod(s, "init");
        return s;
    }

    /** Resuelve el proof-of-work por fuerza bruta (maxNumber pequeño en los tests) y arma el payload. */
    private String solve(CaptchaChallengeDtoOut c) {
        long number = -1;
        for (long n = 0; n <= c.maxnumber(); n++) {
            if (sha256Hex(c.salt() + n).equals(c.challenge())) {
                number = n;
                break;
            }
        }
        String json = "{\"algorithm\":\"" + c.algorithm() + "\",\"challenge\":\"" + c.challenge() + "\",\"number\":"
                + number + ",\"salt\":\"" + c.salt() + "\",\"signature\":\"" + c.signature() + "\"}";
        return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(String in) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(in.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aLegitimateChallengeIsSolvedAndValidOnlyOnce() {
        CaptchaService s = service(2000, 300, true);
        String payload = solve(s.createChallenge());

        assertThat(s.verify(payload)).isTrue();
        // Segundo intento con el mismo payload: rechazado (anti-reutilización).
        assertThat(s.verify(payload)).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aSolutionSpentOnOneReplicaIsInvalidOnTheOthers() {
        Set<String> spentOnes = new HashSet<>();
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(i -> spentOnes.add(i.getArgument(0)));
        CaptchaService one = service(2000, 300, true);
        CaptchaService other = service(2000, 300, true);
        ReflectionTestUtils.setField(one, "redis", redis);
        ReflectionTestUtils.setField(other, "redis", redis);
        String payload = solve(one.createChallenge());

        assertThat(one.verify(payload)).isTrue();
        assertThat(other.verify(payload)).isFalse();
    }

    @Test
    void withoutRedisItIsStillSingleUseOnThisReplica() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenThrow(new QueryTimeoutException("caído"));
        CaptchaService s = service(2000, 300, true);
        ReflectionTestUtils.setField(s, "redis", redis);
        String payload = solve(s.createChallenge());

        assertThat(s.verify(payload)).isTrue();
        assertThat(s.verify(payload)).isFalse();
    }

    @Test
    void aTamperedNumberIsInvalid() {
        CaptchaService s = service(2000, 300, true);
        String payload = solve(s.createChallenge());
        String tampered = new String(Base64.getDecoder().decode(payload), StandardCharsets.UTF_8)
                .replaceFirst("\"number\":\\d+", "\"number\":999999");
        assertThat(s.verify(Base64.getEncoder().encodeToString(tampered.getBytes(StandardCharsets.UTF_8)))).isFalse();
    }

    @Test
    void aTamperedSignatureIsInvalid() {
        CaptchaService s = service(2000, 300, true);
        CaptchaChallengeDtoOut c = s.createChallenge();
        String json = new String(Base64.getDecoder().decode(solve(c)), StandardCharsets.UTF_8).replace(c.signature(),
                "0000" + c.signature().substring(4));
        assertThat(s.verify(Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)))).isFalse();
    }

    @Test
    void anExpiredChallengeIsInvalid() {
        CaptchaService s = service(2000, -10, true); // 'expires' ya en el pasado al crearlo
        assertThat(s.verify(solve(s.createChallenge()))).isFalse();
    }

    @Test
    void disabledAcceptsAnything() {
        CaptchaService s = service(2000, 300, false);
        assertThat(s.verify(null)).isTrue();
        assertThat(s.verify("basura")).isTrue();
    }

    @Test
    void anEmptyOrNullPayloadIsInvalidWhenActive() {
        CaptchaService s = service(2000, 300, true);
        assertThat(s.verify(null)).isFalse();
        assertThat(s.verify("")).isFalse();
        assertThat(s.verify("no-es-base64-valido!!")).isFalse();
    }
}
