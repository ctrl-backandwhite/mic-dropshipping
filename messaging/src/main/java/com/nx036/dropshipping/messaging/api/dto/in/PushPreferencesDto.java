package com.nx036.dropshipping.messaging.api.dto.in;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/**
 * Los dos interruptores de push de la app, en la petición y en la respuesta de {@code /api/me/push-preferences}.
 * Los dos campos son obligatorios: un cuerpo a medias no apaga nada en silencio.
 */
public record PushPreferencesDto(
        @Schema(description = "«Ofertas y novedades» (MARKETING). Además respeta la baja de marketing del correo") @NotNull Boolean marketing,
        @Schema(description = "«Mis pedidos» (PEDIDO): pago, reembolso, envío y entrega") @NotNull Boolean orders) {
}
