package com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity;

import com.nx036.dropshipping.catalog.domain.enums.WarehouseStatus;
import com.nx036.dropshipping.fulfillment.domain.enums.PackOrderRegistrationStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Un pedido de almacén (consolidación, división o reempaquetado) de un pedido de cliente en Yunfulfillment
 * (tabla {@code yunfulfillment_pack_order}). La unidad es el GRUPO DE SALIDA: un pedido de cliente repartido
 * en varios bultos puede necesitar varios pedidos de almacén (ver {@code DispatchGroups}); uno de un solo
 * bulto tiene exactamente uno, con {@code grupo = 1}.
 */
@Entity
@Table(name = "yunfulfillment_pack_order")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PackOrderRegistrationEntity {

    @Id
    @GeneratedValue
    @Column(columnDefinition = "uuid")
    private UUID id;

    /** Con {@link #dispatchGroup}, único en base de datos: es lo que impide registrar dos veces el mismo grupo. */
    @Column(name = "order_id", nullable = false, columnDefinition = "uuid")
    private UUID orderId;

    /** Grupo de salida dentro del pedido, de 1 en adelante. */
    @Column(name = "grupo", nullable = false)
    @Builder.Default
    private int dispatchGroup = 1;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private PackOrderRegistrationStatus status;

    /** {@code order_code} que devolvió el almacén al crear la orden. */
    @Column(name = "order_code", length = 64)
    private String orderCode;

    @Column(name = "service_type", length = 40)
    private String serviceType;

    /** Guías YT del grupo, separadas por comas. */
    @Column(name = "yt_number", columnDefinition = "text")
    private String ytNumber;

    /** Seguimientos nacionales enviados, separados por comas, tal cual viajaron. */
    @Column(name = "domestic_numbers", columnDefinition = "text")
    private String domesticNumbers;

    /** Creada con {@code verify=0}: existe en el almacén pero no está enviada a revisión. */
    @Column(nullable = false)
    private boolean draft;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "last_error", columnDefinition = "text")
    private String lastError;

    /** No antes de este instante se vuelve a intentar. NULL = no hay reintento automático programado. */
    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    /** Cuándo se reservó el pedido para la llamada en curso (detecta una reserva huérfana). */
    @Column(name = "claimed_at")
    private Instant claimedAt;

    /** Cuándo el cron lo detectó listo (base del aviso por días pendiente). */
    @Column(name = "pending_since")
    private Instant pendingSince;

    /** Motivo que dio el admin al cancelar. */
    @Column(name = "cancel_reason", length = 200)
    private String cancelReason;

    @Column(name = "registered_at")
    private Instant registeredAt;

    /** Estado de la orden en el almacén en la última consulta con éxito; null = nunca consultada o código desconocido. */
    @Enumerated(EnumType.STRING)
    @Column(name = "warehouse_status", length = 30)
    private WarehouseStatus warehouseStatus;

    /** Bultos (seguimientos nacionales) que el almacén ya recibió, y cuántos esperaba. */
    @Column(name = "arrived_count")
    private Integer arrivedCount;

    @Column(name = "expected_count")
    private Integer expectedCount;

    /** Cuándo el almacén reempaquetó (date_packed). */
    @Column(name = "packed_at")
    private Instant packedAt;

    /** Cuándo salió del almacén (date_outbound). Con esto la orden deja de consultarse. */
    @Column(name = "outbound_at")
    private Instant outboundAt;

    /** La incidencia vigente que da el almacén; null si no hay. Sirve de huella para avisar una sola vez. */
    @Column(name = "exception_info", columnDefinition = "text")
    private String exceptionInfo;

    /** Lo que cobra el almacén por la orden, en céntimos de yuan (solo tarifas en CNY). */
    @Column(name = "warehouse_fee_cny_cents")
    private Long warehouseFeeCnyCents;

    /** Última consulta que obtuvo respuesta. */
    @Column(name = "checked_at")
    private Instant checkedAt;

    @Column(name = "check_error", columnDefinition = "text")
    private String checkError;

    /** Desde cuándo falla la consulta sin interrupción; null si la última fue bien. */
    @Column(name = "check_failing_since")
    private Instant checkFailingSince;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
