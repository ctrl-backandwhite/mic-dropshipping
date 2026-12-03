package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.domain.enums.PackOrderRegistrationStatus;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.PackOrderRegistrationEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PackOrderRegistrationRepository;
import org.junit.jupiter.api.DisplayName;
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
class PackOrderRegistrationRepositoryIT extends BaseIntegration {

    @Autowired
    private PackOrderRegistrationRepository repository;

    private PackOrderRegistrationEntity row(UUID orderId, PackOrderRegistrationStatus status) {
        Instant now = Instant.now();
        return PackOrderRegistrationEntity.builder().orderId(orderId).status(status).attempts(1).createdAt(now)
                .updatedAt(now).build();
    }

    @Test
    @DisplayName("un pedido no puede tener dos registros: el índice único lo impide")
    void unPedidoNoPuedeTenerDosRegistros() {
        UUID order = UUID.randomUUID();
        repository.saveAndFlush(row(order, PackOrderRegistrationStatus.SUBMITTING));

        assertThatThrownBy(() -> repository.saveAndFlush(row(order, PackOrderRegistrationStatus.SUBMITTING)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("la reserva solo parte de los estados permitidos y cuenta el intento")
    void laReservaSoloParteDeLosEstadosPermitidos() {
        UUID order = UUID.randomUUID();
        PackOrderRegistrationEntity registrado = repository
                .saveAndFlush(row(order, PackOrderRegistrationStatus.REGISTERED));

        int claimed = repository.claim(registrado.getId(),
                EnumSet.of(PackOrderRegistrationStatus.FAILED, PackOrderRegistrationStatus.PENDING), Instant.now());

        assertThat(claimed).isZero();
        assertThat(repository.findByOrderId(order).orElseThrow().getStatus())
                .isEqualTo(PackOrderRegistrationStatus.REGISTERED);
    }

    @Test
    @DisplayName("con varios hilos pisándose, solo uno gana la reserva de un reintento")
    void soloUnHiloGanaLaReserva() throws Exception {
        UUID order = UUID.randomUUID();
        PackOrderRegistrationEntity fallido = repository.saveAndFlush(row(order, PackOrderRegistrationStatus.FAILED));
        int hilos = 6;
        ExecutorService pool = Executors.newFixedThreadPool(hilos);
        CountDownLatch salida = new CountDownLatch(1);
        try {
            List<Future<Integer>> futuros = new java.util.ArrayList<>();
            for (int i = 0; i < hilos; i++) {
                Callable<Integer> tarea = () -> {
                    salida.await();
                    return repository.claim(fallido.getId(), EnumSet.of(PackOrderRegistrationStatus.FAILED),
                            Instant.now());
                };
                futuros.add(pool.submit(tarea));
            }
            salida.countDown();
            int ganadores = 0;
            for (Future<Integer> f : futuros) {
                ganadores += f.get();
            }
            // Qué se rompería: dos réplicas llamando a la vez al almacén con el mismo YT.
            assertThat(ganadores).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        PackOrderRegistrationEntity after = repository.findByOrderId(order).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(PackOrderRegistrationStatus.SUBMITTING);
        assertThat(after.getAttempts()).isEqualTo(2);
    }

    @Test
    @DisplayName("busca por estado y por lista de pedidos")
    void buscaPorEstadoYPorPedidos() {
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
    void guardaLasColumnasNuevasYPagina() {
        UUID a = UUID.randomUUID();
        PackOrderRegistrationEntity pendiente = row(a, PackOrderRegistrationStatus.PENDING);
        pendiente.setPendingSince(Instant.now());
        repository.saveAndFlush(pendiente);
        PackOrderRegistrationEntity cancelado = row(UUID.randomUUID(), PackOrderRegistrationStatus.CANCELLED);
        cancelado.setCancelReason("motivo de prueba");
        repository.saveAndFlush(cancelado);

        assertThat(repository.findByOrderId(a).orElseThrow().getPendingSince()).isNotNull();
        var page = repository.findByStatusIn(EnumSet.of(PackOrderRegistrationStatus.CANCELLED),
                org.springframework.data.domain.PageRequest.of(0, 10));
        assertThat(page.getContent()).singleElement()
                .satisfies(r -> assertThat(r.getCancelReason()).isEqualTo("motivo de prueba"));
    }
}
