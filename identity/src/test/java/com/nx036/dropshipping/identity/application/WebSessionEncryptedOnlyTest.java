package com.nx036.dropshipping.identity.application;

import com.nx036.dropshipping.common.infrastructure.security.crypto.TokenCryptoService;
import com.nx036.dropshipping.identity.application.service.WebSessionService;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.WebSessionEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.WebSessionRepository;
import com.nx036.dropshipping.identity.infrastructure.security.jwt.UserTokenService;
import com.nx036.dropshipping.identity.infrastructure.security.oauth.JwtRevocationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Quien pueda escribir en la base no debe poder fabricarse una sesión web: el testigo de la fila solo vale si está
 * cifrado con nuestra clave.
 */
class WebSessionEncryptedOnlyTest {

    @ParameterizedTest
    @ValueSource(strings = {"testigo-en-claro", "enc:dGVzdGlnbw=="})
    @DisplayName("un testigo sin cifrar escrito en la fila no abre sesión")
    void unencrypted(String stored) {
        WebSessionRepository repository = mock(WebSessionRepository.class);
        TokenCryptoService encrypted = new TokenCryptoService("", false);
        ReflectionTestUtils.invokeMethod(encrypted, "init");
        JwtRevocationService revocation = mock(JwtRevocationService.class);
        when(revocation.isStillValid(any(), anyLong())).thenReturn(true);
        Instant now = Instant.now();
        when(repository.findById(any())).thenReturn(Optional.of(WebSessionEntity.builder().userId(UUID.randomUUID())
                .accessToken(stored).refreshToken(stored).accessIssuedAt(now).accessExpiresAt(now.plusSeconds(3600))
                .lastUsedAt(now).expiresAt(now.plusSeconds(3600)).build()));
        WebSessionService sessions = new WebSessionService(repository, encrypted, mock(UserTokenService.class),
                revocation, mock(UserUseCase.class), mock(PlatformTransactionManager.class));

        assertThat(sessions.accessTokenOf("a".repeat(43))).isEmpty();
    }
}
