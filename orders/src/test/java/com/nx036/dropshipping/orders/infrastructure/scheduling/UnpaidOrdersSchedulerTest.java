package com.nx036.dropshipping.orders.infrastructure.scheduling;

import com.nx036.dropshipping.orders.application.service.OrderExpiryService;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class UnpaidOrdersSchedulerTest {

    private final OrderExpiryService service = mock(OrderExpiryService.class);
    private final UnpaidOrdersScheduler scheduler = new UnpaidOrdersScheduler(service);

    @Test
    void eachTickDelegatesToTheExpiryService() {
        scheduler.run();

        verify(service).expireUnpaid();
    }

    @Test
    void aServiceFailureDoesNotKillTheCron() {
        // Un RuntimeException que escapara de un @Scheduled lo deja registrado, pero un error persistente
        // sin capturar llena el log cada 15 minutos; el servicio ya aísla cada pedido y aquí se traga el resto.
        doThrow(new IllegalStateException("base caída")).when(service).expireUnpaid();

        assertThatCode(scheduler::run).doesNotThrowAnyException();
    }

    @Test
    void theCronIsLockedAcrossReplicasAndConfigurable() throws NoSuchMethodException {
        // Cancelar anula el cobro en Stripe: seis réplicas a la vez repetirían la llamada sobre los mismos pedidos.
        var run = UnpaidOrdersScheduler.class.getMethod("run");

        assertThat(run.getAnnotation(SchedulerLock.class)).isNotNull();
        assertThat(run.getAnnotation(SchedulerLock.class).name()).isEqualTo("caducar-pedidos-sin-pagar");
        assertThat(run.getAnnotation(Scheduled.class).cron()).contains("nexadrop.orders.unpaid-expiry-cron");
    }
}
