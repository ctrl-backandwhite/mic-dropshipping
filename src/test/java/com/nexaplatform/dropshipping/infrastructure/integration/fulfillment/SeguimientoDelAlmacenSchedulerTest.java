package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.nexaplatform.dropshipping.application.service.YunfulfillmentPackOrderService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SeguimientoDelAlmacenSchedulerTest {

    @Test
    void cadaPasadaDelCronDelegaEnElServicio() {
        YunfulfillmentPackOrderService service = mock(YunfulfillmentPackOrderService.class);

        new SeguimientoDelAlmacenScheduler(service).run();

        verify(service).seguirOrdenes();
    }

    @Test
    void unFalloDeLaPasadaNoMataElCron() {
        // Qué se rompería: una excepción sin capturar en una réplica deja el cerrojo sin soltar y el seguimiento
        // sin hacerse hasta que caduca.
        YunfulfillmentPackOrderService service = mock(YunfulfillmentPackOrderService.class);
        when(service.seguirOrdenes()).thenThrow(new IllegalStateException("bd caída"));

        assertThatCode(() -> new SeguimientoDelAlmacenScheduler(service).run()).doesNotThrowAnyException();
    }
}
