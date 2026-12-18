package com.nexaplatform.dropshipping.infrastructure.scheduling;

import com.nexaplatform.dropshipping.application.service.CaducidadDePedidosService;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class PedidosSinPagarSchedulerTest {

    private final CaducidadDePedidosService service = mock(CaducidadDePedidosService.class);
    private final PedidosSinPagarScheduler scheduler = new PedidosSinPagarScheduler(service);

    @Test
    void cadaTickDelegaEnElServicioDeCaducidad() {
        scheduler.run();

        verify(service).caducarSinPagar();
    }

    @Test
    void unFalloDelServicioNoMataElCron() {
        // Un RuntimeException que escapara de un @Scheduled lo deja registrado, pero un error persistente
        // sin capturar llena el log cada 15 minutos; el servicio ya aísla cada pedido y aquí se traga el resto.
        doThrow(new IllegalStateException("base caída")).when(service).caducarSinPagar();

        assertThatCode(scheduler::run).doesNotThrowAnyException();
    }

    @Test
    void elCronLlevaCerrojoEntreReplicasYSePuedeConfigurar() throws NoSuchMethodException {
        // Cancelar anula el cobro en Stripe: seis réplicas a la vez repetirían la llamada sobre los mismos pedidos.
        var run = PedidosSinPagarScheduler.class.getMethod("run");

        assertThat(run.getAnnotation(SchedulerLock.class)).isNotNull();
        assertThat(run.getAnnotation(SchedulerLock.class).name()).isEqualTo("caducar-pedidos-sin-pagar");
        assertThat(run.getAnnotation(Scheduled.class).cron()).contains("nexadrop.orders.unpaid-expiry-cron");
    }
}
