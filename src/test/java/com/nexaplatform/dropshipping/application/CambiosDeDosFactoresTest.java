package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.application.service.Reautenticacion;
import com.nexaplatform.dropshipping.application.service.TotpService;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.TotpSecretRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;

/** Antes de tocar la verificación en dos pasos se comprueba quién la toca: un testigo robado no basta. */
@ExtendWith(MockitoExtension.class)
class CambiosDeDosFactoresTest {

    @Mock
    TotpSecretRepository repo;
    @Mock
    Reautenticacion reautenticacion;
    @InjectMocks
    TotpService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID dispositivo = UUID.randomUUID();
    private final BusinessException no = new BusinessException("REAUTH_REQUIRED", "no");

    @Test
    @DisplayName("empezar el alta")
    void alta() {
        doThrow(no).when(reautenticacion).exigeContrasenaOSesionReciente(userId, "x", dispositivo);

        assertThatThrownBy(() -> service.setup(userId, "x", dispositivo)).isSameAs(no);
        verifyNoInteractions(repo);
    }

    @Test
    @DisplayName("activarla")
    void activacion() {
        doThrow(no).when(reautenticacion).exigeContrasenaOSesionReciente(userId, "x", dispositivo);

        assertThatThrownBy(() -> service.verifyAndEnable(userId, "123456", "x", dispositivo)).isSameAs(no);
        verifyNoInteractions(repo);
    }

    @Test
    @DisplayName("quitarla")
    void baja() {
        doThrow(no).when(reautenticacion).exigeContrasena(userId, "x");

        assertThatThrownBy(() -> service.disableWithPassword(userId, "x")).isSameAs(no);
        verifyNoInteractions(repo);
    }

    @Test
    @DisplayName("generar códigos de respaldo nuevos")
    void codigosNuevos() {
        doThrow(no).when(reautenticacion).exigeContrasenaUOtp(eq(userId), eq(null), eq("000000"), any());

        assertThatThrownBy(() -> service.regenerateBackupCodes(userId, null, "000000")).isSameAs(no);
    }
}
