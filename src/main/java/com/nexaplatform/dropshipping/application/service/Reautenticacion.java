package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.api.exception.NotFoundException;
import com.nexaplatform.dropshipping.application.usecase.UserUseCase;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.UserEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Confirma que quien pide un cambio delicado es el titular y no solo alguien con su testigo. Cada contraseña o código
 * mal escrito cuenta para el mismo bloqueo que el acceso; por eso, quien llame desde una transacción no debe
 * deshacerla ante {@link BusinessException}, o el fallo no quedaría contado.
 */
@Service
@RequiredArgsConstructor
public class Reautenticacion {

    private static final Duration RECIEN = Duration.ofMinutes(15);

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final UserUseCase userUseCase;
    private final DeviceSessionService dispositivos;

    public void exigeContrasena(UUID userId, String contrasena) {
        UserEntity usuario = sinBloqueo(userId);
        if (!passwordEncoder.matches(contrasena, usuario.getPasswordHash())) {
            throw fallo(usuario, ErrorCode.INVALID_PASSWORD);
        }
    }

    /** La contraseña, o haberse identificado en este dispositivo hace un momento (las cuentas de Google). */
    public void exigeContrasenaOSesionReciente(UUID userId, String contrasena, UUID dispositivo) {
        if (contrasena != null && !contrasena.isBlank()) {
            exigeContrasena(userId, contrasena);
        } else if (dispositivo == null || !dispositivos.recienIdentificado(userId, dispositivo, RECIEN)) {
            throw error(ErrorCode.REAUTH_REQUIRED);
        }
    }

    /** La contraseña o el código actual de la aplicación de verificación. */
    public void exigeContrasenaUOtp(UUID userId, String contrasena, String otp, BooleanSupplier otpValido) {
        if (contrasena != null && !contrasena.isBlank()) {
            exigeContrasena(userId, contrasena);
            return;
        }
        if (otp == null || otp.isBlank()) {
            throw error(ErrorCode.REAUTH_REQUIRED);
        }
        UserEntity usuario = sinBloqueo(userId);
        if (!otpValido.getAsBoolean()) {
            throw fallo(usuario, ErrorCode.INVALID_OTP);
        }
    }

    private UserEntity sinBloqueo(UUID userId) {
        UserEntity usuario = users.findById(userId).orElseThrow(() -> new NotFoundException("User"));
        if (usuario.getLockedUntil() != null && usuario.getLockedUntil().isAfter(Instant.now())) {
            throw error(ErrorCode.ACCOUNT_LOCKED);
        }
        return usuario;
    }

    private BusinessException fallo(UserEntity usuario, ErrorCode codigo) {
        userUseCase.recordFailedLogin(usuario.getEmail());
        return error(codigo);
    }

    private static BusinessException error(ErrorCode codigo) {
        return new BusinessException(codigo.name(), codigo.name());
    }
}
