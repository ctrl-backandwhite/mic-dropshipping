package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.SesionWebService;
import com.nexaplatform.dropshipping.application.usecase.UserUseCase;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.WebSessionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.WebSessionRepository;
import com.nexaplatform.dropshipping.infrastructure.security.crypto.TokenCryptoService;
import com.nexaplatform.dropshipping.infrastructure.security.jwt.UserTokenService;
import com.nexaplatform.dropshipping.infrastructure.security.oauth.JwtRevocationService;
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
class SesionWebSoloCifradaTest {

    @ParameterizedTest
    @ValueSource(strings = {"testigo-en-claro", "enc:dGVzdGlnbw=="})
    @DisplayName("un testigo sin cifrar escrito en la fila no abre sesión")
    void sinCifrar(String guardado) {
        WebSessionRepository repositorio = mock(WebSessionRepository.class);
        TokenCryptoService cifrado = new TokenCryptoService("", false);
        ReflectionTestUtils.invokeMethod(cifrado, "init");
        JwtRevocationService revocacion = mock(JwtRevocationService.class);
        when(revocacion.isStillValid(any(), anyLong())).thenReturn(true);
        Instant ahora = Instant.now();
        when(repositorio.findById(any()))
                .thenReturn(Optional.of(WebSessionEntity.builder().userId(UUID.randomUUID()).accessToken(guardado)
                        .refreshToken(guardado).accessIssuedAt(ahora).accessExpiresAt(ahora.plusSeconds(3600))
                        .lastUsedAt(ahora).expiresAt(ahora.plusSeconds(3600)).build()));
        SesionWebService sesiones = new SesionWebService(repositorio, cifrado, mock(UserTokenService.class), revocacion,
                mock(UserUseCase.class), mock(PlatformTransactionManager.class));

        assertThat(sesiones.accesoDe("a".repeat(43))).isEmpty();
    }
}
