package com.nx036.dropshipping.messaging.api.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Cuerpo del formulario público "Contáctanos". Antes entraba como {@code Map<String,String>} crudo: sin
 * validación ni tope de tamaño, un cuerpo de hasta 20 MB (lo que acepta nginx) se procesaba y acababa en
 * la bandeja del administrador. Aquí se tipa y se acota: el email tiene que tener forma de email y cada
 * campo tiene un máximo razonable, así que basura u oversized se rechaza con 400 antes de tocar el
 * servicio (lo traduce {@code GlobalExceptionHandler}).
 */
public record ContactRequest(@NotBlank @Size(max = 200) String name, @NotBlank @Email @Size(max = 320) String email,
        @Size(max = 300) String subject, @NotBlank @Size(max = 5000) String message) {
}
