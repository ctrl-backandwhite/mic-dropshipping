package com.nx036.dropshipping.identity.application;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.identity.application.service.DeviceSessionService;
import com.nx036.dropshipping.identity.application.service.Reauthentication;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReauthenticationTest {

    private static final Duration RECIEN = Duration.ofMinutes(15);

    @Mock
    UserRepository users;
    @Mock
    PasswordEncoder passwordEncoder;
    @Mock
    UserUseCase userUseCase;
    @Mock
    DeviceSessionService devices;
    @InjectMocks
    Reauthentication reauthentication;

    private final UUID userId = UUID.randomUUID();
    private final UUID device = UUID.randomUUID();
    private final UserEntity user = UserEntity.builder().email("ana@nx036.test").passwordHash("h").build();

    @BeforeEach
    void user() {
        when(users.findById(userId)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("buena", "h")).thenReturn(true);
    }

    private static void rechaza(Runnable action, ErrorCode codigo) {
        assertThatThrownBy(action::run).isInstanceOf(BusinessException.class).extracting("code")
                .isEqualTo(codigo.name());
    }

    @Test
    @DisplayName("una contraseña mala cuenta para el mismo bloqueo que el acceso")
    void countedFailure() {
        rechaza(() -> reauthentication.exigeContrasena(userId, "mala"), ErrorCode.INVALID_PASSWORD);

        verify(userUseCase).recordFailedLogin("ana@nx036.test");
    }

    @Test
    @DisplayName("con la cuenta bloqueada ni la contraseña buena pasa")
    void lockedAccount() {
        user.setLockedUntil(Instant.now().plusSeconds(60));

        rechaza(() -> reauthentication.exigeContrasena(userId, "buena"), ErrorCode.ACCOUNT_LOCKED);
        verify(passwordEncoder, never()).matches(anyString(), anyString());
    }

    @Test
    @DisplayName("sin contraseña vale haberse identificado hace un momento en este dispositivo")
    void recentSession() {
        when(devices.recienIdentificado(userId, device, RECIEN)).thenReturn(true);

        assertThatCode(() -> reauthentication.requirePasswordOrRecentSession(userId, null, device))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("sin contraseña y con la sesión vieja se pide confirmar")
    void oldSession() {
        rechaza(() -> reauthentication.requirePasswordOrRecentSession(userId, " ", device), ErrorCode.REAUTH_REQUIRED);
        verify(userUseCase, never()).recordFailedLogin(any());
    }

    @Test
    @DisplayName("una contraseña mala no se salva por tener la sesión reciente")
    void wrongWithRecentSession() {
        when(devices.recienIdentificado(userId, device, RECIEN)).thenReturn(true);

        rechaza(() -> reauthentication.requirePasswordOrRecentSession(userId, "mala", device),
                ErrorCode.INVALID_PASSWORD);
    }

    @Test
    @DisplayName("para nuevos códigos de respaldo vale el código actual de la app, y el malo cuenta como fallo")
    void withOtp() {
        assertThatCode(() -> reauthentication.exigeContrasenaUOtp(userId, null, "123456", () -> true))
                .doesNotThrowAnyException();
        rechaza(() -> reauthentication.exigeContrasenaUOtp(userId, null, "000000", () -> false), ErrorCode.INVALID_OTP);
        verify(userUseCase).recordFailedLogin("ana@nx036.test");
    }

    @Test
    @DisplayName("sin contraseña ni código no se regeneran")
    void withNothing() {
        rechaza(() -> reauthentication.exigeContrasenaUOtp(userId, null, null, () -> true), ErrorCode.REAUTH_REQUIRED);
    }
}
