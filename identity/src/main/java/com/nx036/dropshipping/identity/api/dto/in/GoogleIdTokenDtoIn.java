package com.nx036.dropshipping.identity.api.dto.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Acceso con Google desde la app: el ID token del selector nativo de Android y el testigo del intento. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class GoogleIdTokenDtoIn {

    @Schema(description = "ID token (JWT) que Google entrega a la app; su audiencia es el cliente web de NX036")
    @NotBlank
    @Size(max = 8192)
    private String idToken;

    @Schema(description = "Testigo que la app generó para este intento y pasó a Google; tiene que volver dentro del token")
    @NotBlank
    @Size(max = 256)
    private String nonce;
}
