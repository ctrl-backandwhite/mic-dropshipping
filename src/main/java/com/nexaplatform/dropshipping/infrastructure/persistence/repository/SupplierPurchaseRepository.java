package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.domain.enums.SupplierPurchaseStatus;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Acceso a las compras a proveedores de 1688. */
public interface SupplierPurchaseRepository extends JpaRepository<SupplierPurchaseEntity, UUID> {

    List<SupplierPurchaseEntity> findByOrderId(UUID orderId);

    Optional<SupplierPurchaseEntity> findByOrderIdAndSupplierId(UUID orderId, UUID supplierId);

    /** La cola de trabajo del admin, de lo más antiguo a lo más reciente. */
    List<SupplierPurchaseEntity> findByStatusInOrderByCreatedAtAsc(Collection<SupplierPurchaseStatus> statuses);

    /** Igual, pero PAGINADA en servidor: el tablero no puede cargar la cola entera a volumen alto. */
    Page<SupplierPurchaseEntity> findByStatusInOrderByCreatedAtAsc(Collection<SupplierPurchaseStatus> statuses,
            Pageable pageable);

    /**
     * La cola de EXPORTACIÓN: como la de trabajo, pero solo lo que aún no se ha volcado a un fichero
     * descargado ({@code exported_at IS NULL}). Así el .xls no repite un YT que el OMS ya importó.
     */
    List<SupplierPurchaseEntity> findByStatusInAndExportedAtIsNullOrderByCreatedAtAsc(
            Collection<SupplierPurchaseStatus> statuses);

    boolean existsByOrderId(UUID orderId);

    /**
     * Crea la compra (pedido, proveedor) SOLO si no existe, sin lanzar nada si otra transacción se adelantó.
     *
     * <p>Un {@code save} que choca con {@code uq_supplier_purchase} lanza 23505, y en PostgreSQL eso deja
     * ABORTADA la transacción entera: aunque se capture, el cobro que la contiene acaba en rollback-only
     * (PRO, 18-dic-2026: el comprador vio «No pudimos confirmar el pago» con el dinero ya cobrado).
     * {@code ON CONFLICT DO NOTHING} espera si la otra transacción aún no ha confirmado y devuelve 0 en
     * vez de fallar.
     *
     * @return 1 si la fila se creó aquí; 0 si ya existía
     */
    @Modifying
    @Query(value = """
            INSERT INTO supplier_purchase (id, order_id, supplier_id, status, warehouse_code, created_at)
            VALUES (gen_random_uuid(), :orderId, :supplierId, 'PENDING', :warehouseCode, :createdAt)
            ON CONFLICT (order_id, supplier_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("orderId") UUID orderId, @Param("supplierId") UUID supplierId,
            @Param("warehouseCode") String warehouseCode, @Param("createdAt") Instant createdAt);

    /**
     * Las compras de VARIOS pedidos en los estados dados, en una sola consulta.
     *
     * <p>Es lo que permite marcar la lista de «Mis pedidos» sin preguntar una vez por pedido: con
     * treinta pedidos en pantalla, treinta consultas se notan.
     */
    List<SupplierPurchaseEntity> findByOrderIdInAndStatusIn(Collection<UUID> orderIds,
            Collection<SupplierPurchaseStatus> statuses);

    /**
     * ¿Queda alguna compra de este pedido sin salir hacia el almacén?
     *
     * <p>Es el freno de la guía internacional: mientras haya un bulto sin comprar o sin despachar, no
     * hay mercancía completa que enviar y crear la guía solo arranca el reloj del seguimiento en falso.
     */
    boolean existsByOrderIdAndStatusIn(UUID orderId, Collection<SupplierPurchaseStatus> statuses);
}
