package com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository;

import com.nx036.dropshipping.fulfillment.domain.enums.PackOrderRegistrationStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface PackOrderRegistrationRepository extends JpaRepository<PackOrderRegistrationEntity, UUID> {

    Page<PackOrderRegistrationEntity> findByStatusIn(Collection<PackOrderRegistrationStatus> statuses,
            Pageable pageable);

    /** Todos los pedidos de almacén de un pedido de cliente, por grupo. */
    List<PackOrderRegistrationEntity> findByOrderIdOrderByDispatchGroupAsc(UUID orderId);

    List<PackOrderRegistrationEntity> findByOrderIdIn(Collection<UUID> orderIds);

    List<PackOrderRegistrationEntity> findByStatusIn(Collection<PackOrderRegistrationStatus> statuses);

    /** Las órdenes vivas en el almacén que aún no han salido: las que el seguimiento sigue consultando. */
    List<PackOrderRegistrationEntity> findByStatusAndOutboundAtIsNull(PackOrderRegistrationStatus status);

    /**
     * Reserva atómica para la llamada: pasa a {@code SUBMITTING} solo si la fila sigue en uno de los
     * estados de partida. Devuelve 1 a quien la gana y 0 al resto; con dos réplicas (o el cron y el botón
     * del admin) a la vez, solo una llama al almacén.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update PackOrderRegistrationEntity r
               set r.status = com.nx036.dropshipping.fulfillment.domain.enums.PackOrderRegistrationStatus.SUBMITTING,
                   r.claimedAt = :now, r.updatedAt = :now, r.attempts = r.attempts + 1
             where r.id = :id and r.status in :from
            """)
    int claim(@Param("id") UUID id, @Param("from") Collection<PackOrderRegistrationStatus> from,
            @Param("now") Instant now);
}
