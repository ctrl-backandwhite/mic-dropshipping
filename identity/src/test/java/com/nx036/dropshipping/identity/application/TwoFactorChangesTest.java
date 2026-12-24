package com.nx036.dropshipping.identity.application;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.identity.application.service.Reauthentication;
import com.nx036.dropshipping.identity.application.service.TotpService;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.TotpSecretRepository;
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
class TwoFactorChangesTest {

    @Mock
    TotpSecretRepository repo;
    @Mock
    Reauthentication reauthentication;
    @InjectMocks
    TotpService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID device = UUID.randomUUID();
    private final BusinessException no = new BusinessException(ErrorCode.REAUTH_REQUIRED);

    @Test
    @DisplayName("empezar el alta")
    void signUp() {
        doThrow(no).when(reauthentication).requirePasswordOrRecentSession(userId, "x", device);

        assertThatThrownBy(() -> service.setup(userId, "x", device)).isSameAs(no);
        verifyNoInteractions(repo);
    }

    @Test
    @DisplayName("activarla")
    void activation() {
        doThrow(no).when(reauthentication).requirePasswordOrRecentSession(userId, "x", device);

        assertThatThrownBy(() -> service.verifyAndEnable(userId, "123456", "x", device)).isSameAs(no);
        verifyNoInteractions(repo);
    }

    @Test
    @DisplayName("quitarla")
    void disable() {
        doThrow(no).when(reauthentication).requirePassword(userId, "x");

        assertThatThrownBy(() -> service.disableWithPassword(userId, "x")).isSameAs(no);
        verifyNoInteractions(repo);
    }

    @Test
    @DisplayName("generar códigos de respaldo nuevos")
    void newCodes() {
        doThrow(no).when(reauthentication).requirePasswordOrOtp(eq(userId), eq(null), eq("000000"), any());

        assertThatThrownBy(() -> service.regenerateBackupCodes(userId, null, "000000")).isSameAs(no);
    }
}
