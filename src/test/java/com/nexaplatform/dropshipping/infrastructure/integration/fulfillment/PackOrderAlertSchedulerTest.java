package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.nexaplatform.dropshipping.application.service.PackOrderAlertService;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PackOrderAlertSchedulerTest {

    @Test
    void cadaDiaDelegaEnElServicioDeAvisos() {
        PackOrderAlertService alerts = mock(PackOrderAlertService.class);

        new PackOrderAlertScheduler(alerts).run();

        verify(alerts).sendDailySummary();
    }

    @Test
    void unFalloNoMataElCron() {
        PackOrderAlertService alerts = mock(PackOrderAlertService.class);
        when(alerts.sendDailySummary()).thenThrow(new IllegalStateException("smtp"));

        assertThatCode(() -> new PackOrderAlertScheduler(alerts).run()).doesNotThrowAnyException();
    }

    @Test
    void correUnaVezAlDiaALasNueveDeMadridYElCronEsConfigurable() throws NoSuchMethodException {
        // Qué se rompería: sin zona, en un contenedor en UTC el aviso saldría a las 10:00/11:00 de Madrid.
        Scheduled scheduled = PackOrderAlertScheduler.class.getMethod("run").getAnnotation(Scheduled.class);

        assertThat(scheduled.zone()).isEqualTo("Europe/Madrid");
        assertThat(scheduled.cron()).isEqualTo("${nexadrop.yunfulfillment.alert-cron:0 0 9 * * *}");
    }
}
