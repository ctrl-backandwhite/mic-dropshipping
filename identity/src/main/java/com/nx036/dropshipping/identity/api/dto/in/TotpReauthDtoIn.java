package com.nx036.dropshipping.identity.api.dto.in;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.With;

/** Lo que confirma que quien cambia la verificación en dos pasos es el titular. */
@Data
@With
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TotpReauthDtoIn {

    @Schema(description = "The user's current account password")
    private String password;

    @Schema(description = "Current one-time code; only used to regenerate the backup codes", example = "123456")
    private String otp;
}
