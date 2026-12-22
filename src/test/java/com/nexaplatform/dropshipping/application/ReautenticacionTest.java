package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.application.service.DeviceSessionService;
import com.nexaplatform.dropshipping.application.service.Reautenticacion;
import com.nexaplatform.dropshipping.application.usecase.UserUseCase;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.UserEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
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
class ReautenticacionTest {

    private static final Duration RECIEN = Duration.ofMinutes(15);

    @Mock
    UserRepository users;
    @Mock
    PasswordEncoder passwordEncoder;
    @Mock
    UserUseCase userUseCase;
    @Mock
    DeviceSessionService dispositivos;
    @InjectMocks
    Reautenticacion reautenticacion;

    private final UUID userId = UUID.randomUUID();
    private final UUID dispositivo = UUID.randomUUID();
    private final UserEntity usuario = UserEntity.builder().email("ana@nx036.test").passwordHash("h").build();

    @BeforeEach
    void usuario() {
        when(users.findById(userId)).thenReturn(Optional.of(usuario));
        when(passwordEncoder.matches("buena", "h")).thenReturn(true);
    }

    private static void rechaza(Runnable accion, ErrorCode codigo) {
        assertThatThrownBy(accion::run).isInstanceOf(BusinessException.class).extracting("code")
                .isEqualTo(codigo.name());
    }

    @Test
    @DisplayName("una contraseña mala cuenta para el mismo bloqueo que el acceso")
    void falloContado() {
        rechaza(() -> reautenticacion.exigeContrasena(userId, "mala"), ErrorCode.INVALID_PASSWORD);

        verify(userUseCase).recordFailedLogin("ana@nx036.test");
    }

    @Test
    @DisplayName("con la cuenta bloqueada ni la contraseña buena pasa")
    void cuentaBloqueada() {
        usuario.setLockedUntil(Instant.now().plusSeconds(60));

        rechaza(() -> reautenticacion.exigeContrasena(userId, "buena"), ErrorCode.ACCOUNT_LOCKED);
        verify(passwordEncoder, never()).matches(anyString(), anyString());
    }

    @Test
    @DisplayName("sin contraseña vale haberse identificado hace un momento en este dispositivo")
    void sesionReciente() {
        when(dispositivos.recienIdentificado(userId, dispositivo, RECIEN)).thenReturn(true);

        assertThatCode(() -> reautenticacion.exigeContrasenaOSesionReciente(userId, null, dispositivo))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("sin contraseña y con la sesión vieja se pide confirmar")
    void sesionVieja() {
        rechaza(() -> reautenticacion.exigeContrasenaOSesionReciente(userId, " ", dispositivo),
                ErrorCode.REAUTH_REQUIRED);
        verify(userUseCase, never()).recordFailedLogin(any());
    }

    @Test
    @DisplayName("una contraseña mala no se salva por tener la sesión reciente")
    void malaConSesionReciente() {
        when(dispositivos.recienIdentificado(userId, dispositivo, RECIEN)).thenReturn(true);

        rechaza(() -> reautenticacion.exigeContrasenaOSesionReciente(userId, "mala", dispositivo),
                ErrorCode.INVALID_PASSWORD);
    }

    @Test
    @DisplayName("para nuevos códigos de respaldo vale el código actual de la app, y el malo cuenta como fallo")
    void conOtp() {
        assertThatCode(() -> reautenticacion.exigeContrasenaUOtp(userId, null, "123456", () -> true))
                .doesNotThrowAnyException();
        rechaza(() -> reautenticacion.exigeContrasenaUOtp(userId, null, "000000", () -> false), ErrorCode.INVALID_OTP);
        verify(userUseCase).recordFailedLogin("ana@nx036.test");
    }

    @Test
    @DisplayName("sin contraseña ni código no se regeneran")
    void sinNada() {
        rechaza(() -> reautenticacion.exigeContrasenaUOtp(userId, null, null, () -> true), ErrorCode.REAUTH_REQUIRED);
    }
}
