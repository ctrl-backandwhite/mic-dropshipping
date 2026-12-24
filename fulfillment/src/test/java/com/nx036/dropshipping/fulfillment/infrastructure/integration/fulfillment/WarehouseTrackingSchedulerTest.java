package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WarehouseTrackingSchedulerTest {

    @Test
    void eachCronRunDelegatesToTheService() {
        YunfulfillmentPackOrderService service = mock(YunfulfillmentPackOrderService.class);

        new WarehouseTrackingScheduler(service).run();

        verify(service).trackOrders();
    }

    @Test
    void aFailedRunDoesNotKillTheCron() {
        // Qué se rompería: una excepción sin capturar en una réplica deja el cerrojo sin soltar y el seguimiento
        // sin hacerse hasta que caduca.
        YunfulfillmentPackOrderService service = mock(YunfulfillmentPackOrderService.class);
        when(service.trackOrders()).thenThrow(new IllegalStateException("bd caída"));

        assertThatCode(() -> new WarehouseTrackingScheduler(service).run()).doesNotThrowAnyException();
    }
}
