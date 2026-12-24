package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.fulfillment.application.service.YunfulfillmentPackOrderService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PackOrderRegistrationSchedulerTest {

    @Test
    void eachCronRunDelegatesToTheService() {
        YunfulfillmentPackOrderService service = mock(YunfulfillmentPackOrderService.class);

        new PackOrderRegistrationScheduler(service).run();

        verify(service).runPending();
    }

    @Test
    void aFailedRunDoesNotKillTheCron() {
        // Qué se rompería: una excepción sin capturar en un @Scheduled no para el cron, pero ensucia el log
        // con un stack por pasada; aquí se anota una vez y la siguiente pasada vuelve a intentarlo.
        YunfulfillmentPackOrderService service = mock(YunfulfillmentPackOrderService.class);
        when(service.runPending()).thenThrow(new IllegalStateException("bd caída"));

        assertThatCode(() -> new PackOrderRegistrationScheduler(service).run()).doesNotThrowAnyException();
    }
}
