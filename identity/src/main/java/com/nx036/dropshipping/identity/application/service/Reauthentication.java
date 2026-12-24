package com.nx036.dropshipping.identity.application.service;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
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
public class Reauthentication {

    private static final Duration RECIEN = Duration.ofMinutes(15);

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final UserUseCase userUseCase;
    private final DeviceSessionService devices;

    public void exigeContrasena(UUID userId, String contrasena) {
        UserEntity user = withoutLock(userId);
        if (!passwordEncoder.matches(contrasena, user.getPasswordHash())) {
            throw failure(user, ErrorCode.INVALID_PASSWORD);
        }
    }

    /** La contraseña, o haberse identificado en este dispositivo hace un momento (las cuentas de Google). */
    public void requirePasswordOrRecentSession(UUID userId, String contrasena, UUID device) {
        if (contrasena != null && !contrasena.isBlank()) {
            exigeContrasena(userId, contrasena);
        } else if (device == null || !devices.recienIdentificado(userId, device, RECIEN)) {
            throw error(ErrorCode.REAUTH_REQUIRED);
        }
    }

    /** La contraseña o el código actual de la aplicación de verificación. */
    public void exigeContrasenaUOtp(UUID userId, String contrasena, String otp, BooleanSupplier otpValid) {
        if (contrasena != null && !contrasena.isBlank()) {
            exigeContrasena(userId, contrasena);
            return;
        }
        if (otp == null || otp.isBlank()) {
            throw error(ErrorCode.REAUTH_REQUIRED);
        }
        UserEntity user = withoutLock(userId);
        if (!otpValid.getAsBoolean()) {
            throw failure(user, ErrorCode.INVALID_OTP);
        }
    }

    private UserEntity withoutLock(UUID userId) {
        UserEntity user = users.findById(userId)
                .orElseThrow(() -> new NotFoundException(IdentityErrorCode.USER_NOT_FOUND));
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(Instant.now())) {
            throw error(ErrorCode.ACCOUNT_LOCKED);
        }
        return user;
    }

    private BusinessException failure(UserEntity user, ErrorCode codigo) {
        userUseCase.recordFailedLogin(user.getEmail());
        return error(codigo);
    }

    private static BusinessException error(ErrorCode codigo) {
        return new BusinessException(codigo);
    }
}
