package com.nx036.dropshipping.messaging.api.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Cuerpos del alta/baja del boletín. Antes eran {@code Map<String,String>} crudos; se tipan y validan
 * para rechazar email mal formado o campos oversized con 400 antes de llegar al servicio.
 */
public final class NewsletterRequests {

    private NewsletterRequests() {
    }

    /** Alta: solo el email (el usuario, si lo hay, sale de la sesión, no del cuerpo). */
    public record Subscribe(@NotBlank @Email @Size(max = 320) String email) {
    }

    /** Baja: el token firmado del enlace del correo. */
    public record Unsubscribe(@NotBlank @Size(max = 500) String token) {
    }
}
