package com.nx036.dropshipping.identity.api.dto.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.With;

/**
 * Input payload to confirm a password reset. Two ways in: the {@code token} of the email link, or the
 * {@code email} + 6-digit {@code code} of the same email (mobile app). One of the two is required; the use case
 * decides, so a missing pair is the same generic error as a wrong one.
 */
@Data
@With
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PasswordResetConfirmDtoIn {

    @Schema(description = "Password reset token from the email link (alternative to email + code)")
    private String token;

    @Size(max = 254)
    @Schema(description = "Account email, together with `code` (alternative to `token`)")
    private String email;

    @Size(max = 16)
    @Schema(description = "6-digit code from the same email, together with `email` (alternative to `token`)")
    private String code;

    @NotBlank
    @Size(min = 8, max = 128)
    @Schema(description = "New account password (min 8 chars)")
    private String newPassword;
}
