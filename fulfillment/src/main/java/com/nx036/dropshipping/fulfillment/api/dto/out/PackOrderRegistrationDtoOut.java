package com.nx036.dropshipping.fulfillment.api.dto.out;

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

    /** Número de pedido legible; null si no se pudo resolver. */
    String orderNumber;

    /** PENDING | SUBMITTING | DRAFT | REGISTERED | FAILED | UNCERTAIN | CANCELLED (ver {@code PackOrderRegistrationStatus}). */
    String status;

    /** {@code order_code} devuelto por el almacén; null mientras no exista la orden. */
    String orderCode;

    /** Servicio contratado: REPACKAGING (un paquete, una YT), SPLIT (un paquete, varias YT) o CONSOLIDATE (varios paquetes, una YT). */
    String serviceType;

    /**
     * Grupo de salida dentro del pedido (1 en adelante). Un pedido de un solo bulto tiene el grupo 1; uno
     * repartido en varios puede tener varios pedidos de almacén. En los endpoints por pedido va el que más
     * atención pide; la bandeja trae uno por grupo.
     */
    int grupo;

    /** Guías YT del grupo, separadas por comas. */
    String ytNumber;
    String domesticNumbers;

    /** Creada como borrador ({@code verify=0}): existe en el almacén pero no está enviada a revisión. */
    boolean draft;

    int attempts;

    /** Último motivo de fallo, tal cual lo dio el almacén; null si no hay error vigente. */
    String error;

    /** Cuándo se reintentará solo; null si no hay reintento programado (ya no hay reintentos automáticos: solo el botón). */
    Instant nextAttemptAt;

    /** Cuándo el cron lo detectó listo. */
    Instant pendingSince;

    /** Días que lleva PENDING; null en cualquier otro estado. */
    Integer daysPending;

    /** Motivo de la cancelación; null si no está cancelado. */
    String cancelReason;

    Instant registeredAt;
    Instant updatedAt;

    /** ¿Hace falta que un admin mire esto? PENDING con más días que el umbral, FAILED y UNCERTAIN. */
    boolean needsAttention;

    /** Estado de la orden en el almacén (EN_REVISION, PENDIENTE_DE_ENVIO, ENVIO_PARCIAL, ENVIADA, INCIDENCIA, ANULADA); null si aún no se consultó. */
    String warehouseStatus;

    /** Bultos que el almacén ya recibió y cuántos espera; null si aún no se consultó. */
    Integer arrivedCount;
    Integer expectedCount;

    /** Cuándo reempaquetó el almacén; null si aún no. */
    Instant packedAt;

    /** Cuándo salió del almacén; null si aún no. */
    Instant outboundAt;

    /** Incidencia vigente que da el almacén; null si no hay. */
    String exceptionInfo;

    /** Lo que cobra el almacén por la orden, en céntimos de yuan; null si no lo ha informado. */
    Long warehouseFeeCnyCents;

    /** Última consulta al almacén que obtuvo respuesta. */
    Instant checkedAt;

    /** Desde cuándo el almacén no responde a la consulta; null si la última fue bien. */
    Instant checkFailingSince;

    /** Último motivo por el que no se pudo consultar; null si la última fue bien. */
    String checkError;
}
