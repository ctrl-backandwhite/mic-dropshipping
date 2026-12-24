package com.nx036.dropshipping.identity.api.dto.out;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Respuesta del login. La app y los scripts reciben el par de testigos y mandan {@code Authorization: Bearer}. La web
 * ({@code X-Client: web}) recibe SOLO el perfil: sus testigos se quedan en el servidor y ella lleva una cookie.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LoginDtoOut {

    @Schema(description = "Access token (JWT) — enviar en Authorization: Bearer")
    private String token;

    @Schema(description = "Refresh token (JWT) — canjear en /api/auth/refresh cuando el access expire")
    private String refreshToken;

    @Schema(description = "Tipo de token", example = "Bearer")
    private String tokenType;

    @Schema(description = "Segundos hasta que expira el access token")
    private long expiresIn;

    @Schema(description = "Perfil del usuario autenticado")
    private MeDtoOut user;
}
