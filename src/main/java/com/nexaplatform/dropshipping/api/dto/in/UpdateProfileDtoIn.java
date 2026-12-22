package com.nexaplatform.dropshipping.api.dto.in;

import com.nexaplatform.dropshipping.api.validation.SinMarcado;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.With;

/** Input payload to update the authenticated user's profile. */
@Data
@With
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateProfileDtoIn {

    @Size(max = 120)
    @Schema(description = "Display name (se recompone desde firstName + apellidos si se envían estos)")
    @Pattern(regexp = SinMarcado.REGEXP, message = SinMarcado.CODIGO)
    private String displayName;

    @Size(max = 80)
    @Schema(description = "First name / nombre de pila")
    @Pattern(regexp = SinMarcado.REGEXP, message = SinMarcado.CODIGO)
    private String firstName;

    @Size(max = 80)
    @Schema(description = "First surname / primer apellido")
    @Pattern(regexp = SinMarcado.REGEXP, message = SinMarcado.CODIGO)
    private String lastName1;

    @Size(max = 80)
    @Schema(description = "Second surname / segundo apellido")
    @Pattern(regexp = SinMarcado.REGEXP, message = SinMarcado.CODIGO)
    private String lastName2;

    @Size(max = 180)
    @Schema(description = "Company name")
    @Pattern(regexp = SinMarcado.REGEXP, message = SinMarcado.CODIGO)
    private String companyName;

    @Schema(description = "Teléfono en formato internacional (E.164, p. ej. +34600123456)")
    private String phone;

    @Size(max = 60)
    @Schema(description = "Country")
    private String country;

    @Pattern(regexp = "^(es|en|pt|zh|fr|de|it|nl)$", message = "language must be one of es|en|pt|zh|fr|de|it|nl")
    @Schema(description = "Preferred language", example = "es")
    private String language;
}
