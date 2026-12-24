package com.nx036.dropshipping.identity.application.usecase.impl;

import com.nx036.dropshipping.identity.application.service.TotpService;
import com.nx036.dropshipping.identity.application.usecase.TotpUseCase;
import com.nx036.dropshipping.identity.domain.model.TotpSetup;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Default implementation of {@link TotpUseCase}. Orchestrates the 2FA flows and
 * returns domain values; the RFC-6238 crypto, secret encryption and recovery
 * code hashing/persistence remain in the {@code TotpService} collaborator.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TotpUseCaseImpl implements TotpUseCase {

    private final TotpService totpService;

    @Override
    public TotpSetup setup(UUID userId, String password, UUID device) {
        TotpService.SetupResult result = totpService.setup(userId, password, device);
        return TotpSetup.builder().base32Secret(result.base32Secret()).otpauthUrl(result.otpauthUrl()).build();
    }

    @Override
    public List<String> verifyAndEnable(UUID userId, String otp, String password, UUID device) {
        return totpService.verifyAndEnable(userId, otp, password, device).backupCodes();
    }

    @Override
    public void disableWithPassword(UUID userId, String rawPassword) {
        totpService.disableWithPassword(userId, rawPassword);
    }

    @Override
    public List<String> regenerateBackupCodes(UUID userId, String password, String otp) {
        return totpService.regenerateBackupCodes(userId, password, otp);
    }

    @Override
    public boolean isEnabled(UUID userId) {
        return totpService.isEnabled(userId);
    }
}
