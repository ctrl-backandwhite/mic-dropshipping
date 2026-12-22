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

    /** Una fila de la cola: qué compra es y cuántas tiene su comprador en TODA la cola, no solo en la página. */
    interface FilaDeLaCola {
        UUID getId();

        int getComprasDelComprador();
    }

    /** De quién es un pedido: la persona que lo hizo o, si entró por la API de socios, el socio. */
    interface CompradorDelPedido {
        UUID getPedidoId();

        UUID getCompradorId();

        String getNombre();

        String getCorreo();
    }

    /**
     * La cola PAGINADA y ordenada POR COMPRADOR: primero quien tenga la compra más antigua y, dentro, por fecha.
     * Solo por fecha, los pedidos de una misma persona salían repartidos entre páginas y no se podían procesar
     * juntos. {@code busca} casa con el nombre, el correo o el número de pedido; vacío no filtra.
     *
     * <p>Se busca con {@code strpos} y no con LIKE: un «_» o un «%» en un correo es una letra, no un comodín.
     */
    @Query(value = """
            SELECT c.id AS "id", CAST(count(*) OVER (PARTITION BY c.comprador) AS integer) AS "comprasDelComprador"
              FROM (SELECT p.id, p.created_at, COALESCE(o.user_id, o.partner_app_id, o.id) AS comprador
                      FROM supplier_purchase p
                      JOIN customer_order o ON o.id = p.order_id
                      LEFT JOIN users u ON u.id = o.user_id
                      LEFT JOIN partner_app s ON s.id = o.partner_app_id
                     WHERE p.status IN (:estados)
                       AND (:busca = '' OR strpos(lower(concat_ws(' ', o.order_number, u.email, u.first_name,
                            u.last_name_1, u.last_name_2, u.display_name, u.company_name, s.name)), lower(:busca)) > 0)
                   ) c
             ORDER BY min(c.created_at) OVER (PARTITION BY c.comprador), c.comprador, c.created_at, c.id
            """, countQuery = """
            SELECT count(*)
              FROM supplier_purchase p
              JOIN customer_order o ON o.id = p.order_id
              LEFT JOIN users u ON u.id = o.user_id
              LEFT JOIN partner_app s ON s.id = o.partner_app_id
             WHERE p.status IN (:estados)
               AND (:busca = '' OR strpos(lower(concat_ws(' ', o.order_number, u.email, u.first_name,
                    u.last_name_1, u.last_name_2, u.display_name, u.company_name, s.name)), lower(:busca)) > 0)
            """, nativeQuery = true)
    Page<FilaDeLaCola> colaPorComprador(@Param("estados") Collection<String> estados, @Param("busca") String busca,
            Pageable pageable);

    /** Los compradores de varios pedidos en UNA consulta. Un pedido sin dueño no devuelve fila. */
    @Query(value = """
            SELECT o.id AS "pedidoId", COALESCE(u.id, s.id) AS "compradorId",
                   COALESCE(NULLIF(trim(concat_ws(' ', u.first_name, u.last_name_1, u.last_name_2)), ''),
                            NULLIF(trim(u.display_name), ''), NULLIF(trim(u.company_name), ''), s.name) AS "nombre",
                   COALESCE(u.email, d.email) AS "correo"
              FROM customer_order o
              LEFT JOIN users u ON u.id = o.user_id
              LEFT JOIN partner_app s ON s.id = o.partner_app_id
              LEFT JOIN users d ON d.id = s.owner_user_id
             WHERE o.id IN (:pedidos) AND COALESCE(u.id, s.id) IS NOT NULL
            """, nativeQuery = true)
    List<CompradorDelPedido> compradoresDe(@Param("pedidos") Collection<UUID> pedidos);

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
