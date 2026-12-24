package com.nx036.dropshipping.identity.application.usecase;

import com.nx036.dropshipping.identity.domain.model.TotpSetup;

import java.util.List;
import java.util.UUID;

/**
 * Use-case port for the TOTP second factor of the {@link com.nx036.dropshipping.identity.domain.model.User}
 * aggregate. Operates on/returns domain values; the controller's
 * {@code TotpDtoMapper} converts to the transport DtoOuts. Wraps the crypto and
 * recovery-code logic kept in the {@code TotpService} collaborator.
 */
public interface TotpUseCase {

    /** Start 2FA setup: returns the secret + otpauth URL (does not enable yet). */
    TotpSetup setup(UUID userId, String password, UUID device);

    /** Verify the OTP, enable 2FA and return the freshly generated backup codes. */
    List<String> verifyAndEnable(UUID userId, String otp, String password, UUID device);

    /** Disable 2FA after re-checking the user's account password. */
    void disableWithPassword(UUID userId, String rawPassword);

    /** Regenerate the backup codes (previous become invalid) and return them. */
    List<String> regenerateBackupCodes(UUID userId, String password, String otp);

    /** Whether 2FA is currently enabled for the user. */
    boolean isEnabled(UUID userId);
}
