package com.nexaplatform.dropshipping.api.dto.out;

import lombok.Builder;
import lombok.Value;

import java.time.Instant;
import java.util.UUID;

/**
 * El registro, por API, del pedido de consolidación/reempaquetado en Yunfulfillment: lo que el admin
 * necesita para saber si el almacén ya tiene las instrucciones del pedido o por qué no.
 */
@Value
@Builder
public class PackOrderRegistrationDtoOut {

    UUID orderId;

    /** SUBMITTING | DRAFT | REGISTERED | FAILED | UNCERTAIN | GAVE_UP (ver {@code PackOrderRegistrationStatus}). */
    String status;

    /** {@code order_code} devuelto por el almacén; null mientras no exista la orden. */
    String orderCode;

    /** Servicio contratado: REPACKAGING (un bulto) o CONSOLIDATE (varios). */
    String serviceType;

    String ytNumber;
    String domesticNumbers;

    /** Creada como borrador ({@code verify=0}): existe en el almacén pero no está enviada a revisión. */
    boolean draft;

    int attempts;

    /** Último motivo de fallo, tal cual lo dio el almacén; null si no hay error vigente. */
    String error;

    /** Cuándo se reintentará solo; null si no hay reintento programado (registrado, o GAVE_UP). */
    Instant nextAttemptAt;

    Instant registeredAt;
    Instant updatedAt;

    /** ¿Hace falta que un admin mire esto? FAILED, UNCERTAIN y GAVE_UP. */
    boolean needsAttention;
}
