package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.fulfillment.domain.enums.PackOrderRegistrationStatus;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.PackOrderRegistrationRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * La migración v191 y la idempotencia del registro en Yunfulfillment contra un Postgres real: lo que
 * garantiza que un pedido no se registra dos veces no es la lógica de Java, es el índice único y el
 * UPDATE condicional, y esos solo se prueban en la base.
 */
@DisplayName("Registro en Yunfulfillment · índice único y reserva atómica")
@Tag("fulfillment")
class PackOrderRegistrationRepositoryIT extends BaseIntegration {

    @Autowired
    private PackOrderRegistrationRepository repository;

    private PackOrderRegistrationEntity row(UUID orderId, PackOrderRegistrationStatus status) {
        Instant now = Instant.now();
        return PackOrderRegistrationEntity.builder().orderId(orderId).status(status).attempts(1).createdAt(now)
                .updatedAt(now).build();
    }

    @Test
    @DisplayName("un mismo grupo de un pedido no puede registrarse dos veces: el índice único (pedido, grupo) lo impide")
    void aGroupCannotHaveTwoRegistrations() {
        UUID order = UUID.randomUUID();
        repository.saveAndFlush(row(order, PackOrderRegistrationStatus.SUBMITTING));

        assertThatThrownBy(() -> repository.saveAndFlush(row(order, PackOrderRegistrationStatus.SUBMITTING)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("un pedido repartido puede tener un registro por grupo, y vuelven en orden de grupo")
    void anOrderCanHaveOneRegistrationPerGroup() {
        // Qué se rompería: con el índice único antiguo (solo order_id) el segundo grupo de un pedido de
        // varias guías no podía guardarse, y el pedido se quedaba sin registrar en el almacén.
        UUID order = UUID.randomUUID();
        PackOrderRegistrationEntity segundo = row(order, PackOrderRegistrationStatus.PENDING);
        segundo.setDispatchGroup(2);
        repository.saveAndFlush(segundo);
        repository.saveAndFlush(row(order, PackOrderRegistrationStatus.REGISTERED));

        assertThat(repository.findByOrderIdOrderByDispatchGroupAsc(order))
                .extracting(PackOrderRegistrationEntity::getDispatchGroup).containsExactly(1, 2);
    }

    @Test
    @DisplayName("yt_number admite las guías de un grupo grande, más de 64 caracteres")
    void ytNumberAcceptsManyWaybills() {
        // Qué se rompería: con varchar(64), la cuarta guía (18 caracteres cada una y una coma) reventaba el alta.
        UUID order = UUID.randomUUID();
        PackOrderRegistrationEntity r = row(order, PackOrderRegistrationStatus.PENDING);
        String waybills = String.join(",", java.util.Collections.nCopies(6, "YT2985214858472369"));
        r.setYtNumber(waybills);
        repository.saveAndFlush(r);

        assertThat(repository.findByOrderIdOrderByDispatchGroupAsc(order).get(0).getYtNumber()).isEqualTo(waybills);
    }

    @Test
    @DisplayName("la migración v200 se puede aplicar dos veces sin romper y deja el índice único por (pedido, grupo)")
    void theMigrationIsIdempotent() throws Exception {
        // Qué se rompería: una migración que falla al repetirse tumba el despliegue si Liquibase la reaplica
        // tras una restauración o un cambio de checksum.
        String sql;
        try (java.io.InputStream in = getClass()
                .getResourceAsStream("/db/changelog/schema-v200-pedido-de-almacen-por-grupo.sql")) {
            sql = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String withoutComments = sql.lines().filter(l -> !l.startsWith("--"))
                .collect(java.util.stream.Collectors.joining("\n"));

        jdbcTemplate.execute(withoutComments);
        jdbcTemplate.execute(withoutComments);

        List<String> indices = jdbcTemplate.queryForList(
                "SELECT indexname FROM pg_indexes WHERE tablename = 'yunfulfillment_pack_order'", String.class);
        assertThat(indices).contains("uq_yunfulfillment_pack_order_order_grupo")
                .doesNotContain("uq_yunfulfillment_pack_order_order");
    }

    @Test
    @DisplayName("la reserva solo parte de los estados permitidos y cuenta el intento")
    void reservationOnlyStartsFromAllowedStatuses() {
        UUID order = UUID.randomUUID();
        PackOrderRegistrationEntity registered = repository
                .saveAndFlush(row(order, PackOrderRegistrationStatus.REGISTERED));

        int claimed = repository.claim(registered.getId(),
                EnumSet.of(PackOrderRegistrationStatus.FAILED, PackOrderRegistrationStatus.PENDING), Instant.now());

        assertThat(claimed).isZero();
        assertThat(repository.findByOrderIdOrderByDispatchGroupAsc(order).get(0).getStatus())
                .isEqualTo(PackOrderRegistrationStatus.REGISTERED);
    }

    @Test
    @DisplayName("con varios hilos pisándose, solo uno gana la reserva de un reintento")
    void onlyOneThreadWinsTheReservation() throws Exception {
        UUID order = UUID.randomUUID();
        PackOrderRegistrationEntity failed = repository.saveAndFlush(row(order, PackOrderRegistrationStatus.FAILED));
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch output = new CountDownLatch(1);
        try {
            List<Future<Integer>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<Integer> task = () -> {
                    output.await();
                    return repository.claim(failed.getId(), EnumSet.of(PackOrderRegistrationStatus.FAILED),
                            Instant.now());
                };
                futures.add(pool.submit(task));
            }
            output.countDown();
            int winners = 0;
            for (Future<Integer> f : futures) {
                winners += f.get();
            }
            // Qué se rompería: dos réplicas llamando a la vez al almacén con el mismo YT.
            assertThat(winners).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        PackOrderRegistrationEntity after = repository.findByOrderIdOrderByDispatchGroupAsc(order).get(0);
        assertThat(after.getStatus()).isEqualTo(PackOrderRegistrationStatus.SUBMITTING);
        assertThat(after.getAttempts()).isEqualTo(2);
    }

    @Test
    @DisplayName("busca por estado y por lista de pedidos")
    void searchesByStatusAndByOrders() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        repository.saveAndFlush(row(a, PackOrderRegistrationStatus.UNCERTAIN));
        repository.saveAndFlush(row(b, PackOrderRegistrationStatus.DRAFT));

        assertThat(repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.UNCERTAIN)))
                .extracting(PackOrderRegistrationEntity::getOrderId).containsExactly(a);
        assertThat(repository.findByOrderIdIn(List.of(a, b))).hasSize(2);
    }

    @Test
    @DisplayName("guarda pending_since y cancel_reason, y la bandeja pagina por estado")
    void savesNewColumnsAndPaginates() {
        UUID a = UUID.randomUUID();
        PackOrderRegistrationEntity pending = row(a, PackOrderRegistrationStatus.PENDING);
        pending.setPendingSince(Instant.now());
        repository.saveAndFlush(pending);
        PackOrderRegistrationEntity cancelled = row(UUID.randomUUID(), PackOrderRegistrationStatus.CANCELLED);
        cancelled.setCancelReason("motivo de prueba");
        repository.saveAndFlush(cancelled);

        assertThat(repository.findByOrderIdOrderByDispatchGroupAsc(a).get(0).getPendingSince()).isNotNull();
        var page = repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.CANCELLED),
                org.springframework.data.domain.PageRequest.of(0, 10));
        assertThat(page.getContent()).singleElement()
                .satisfies(r -> assertThat(r.getCancelReason()).isEqualTo("motivo de prueba"));
    }
}
