package com.nexaplatform.dropshipping.api.dto.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.With;

/**
 * Activa una cuenta con el código de 6 cifras del correo de bienvenida y el correo de la cuenta (17-dic-2026).
 *
 * <p>Sin correo solo se acepta el testigo largo de los enlaces enviados antes de esa fecha (transición; se retira un
 * día después de que esto llegue a PRO, cuando allí hayan caducado todos).
 */
@Data
@With
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ActivateDtoIn {

    @Email
    @Size(max = 254)
    @Schema(description = "Correo de la cuenta. Obligatorio con el código de 6 cifras", example = "ana@example.com")
    private String email;

    @NotBlank
    @Size(max = 64)
    @Schema(description = "Código de 6 cifras del correo de bienvenida", example = "042913")
    private String code;
}
