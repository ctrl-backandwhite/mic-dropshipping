package com.nexaplatform.dropshipping.integration;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.application.usecase.UserUseCase;
import com.nexaplatform.dropshipping.application.usecase.impl.UserUseCaseImpl;
import com.nexaplatform.dropshipping.config.BaseIntegration;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.infrastructure.email.EmailQueueService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

/**
 * Los topes del código de activación, contra Postgres real (17-dic-2026, revisión de seguridad de la v206).
 *
 * <p>Lo que el unitario no puede probar: que el intento se reserva con un UPDATE condicionado en la base. Antes se leía
 * el contador y se subía después, y varias peticiones a la vez probaban más de 5 códigos; y pedir otro código
 * devolvía los intentos, así que reenviando sin fin se probaban 5 de cada correo nuevo.
 */
@DisplayName("Activar el alta con código · topes por código, por día y con peticiones a la vez")
class ActivacionConCodigoIT extends BaseIntegration {

    private static final String PASSWORD = "Str0ngP@ssword!";
    private static final Pattern CODIGO = Pattern.compile(">(\\d{6})</p>");

    @MockitoBean
    private EmailQueueService emailQueue;
    @Autowired
    private UserUseCase userUseCase;

    private String email;

    @BeforeEach
    void alta() {
        email = "activa-" + UUID.randomUUID() + "@nx036.test";
        userUseCase.register(User.builder().email(email).displayName("Ana").language("es").build(), PASSWORD);
    }

    @SuppressWarnings("unchecked")
    private String ultimoCodigo() {
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue, atLeastOnce()).enqueue(eq(email), anyString(), anyString(), vars.capture());
        Matcher m = CODIGO.matcher((String) vars.getValue().get("bodyHtml"));
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private static String otro(String codigo) {
        return "000000".equals(codigo) ? "111111" : "000000";
    }

    private int intentos() {
        return jdbcTemplate.queryForObject("SELECT activation_attempts FROM users WHERE email = ?", Integer.class,
                email);
    }

    private boolean activa() {
        return Boolean.TRUE
                .equals(jdbcTemplate.queryForObject("SELECT active FROM users WHERE email = ?", Boolean.class, email));
    }

    @Test
    @DisplayName("el código bueno activa y cada fallo queda escrito aunque la petición acabe en error")
    void cadaFalloQuedaEscrito() {
        String bueno = ultimoCodigo();
        assertThatThrownBy(() -> userUseCase.activate(email, otro(bueno))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> userUseCase.activate(email, otro(bueno))).isInstanceOf(BusinessException.class);

        assertThat(intentos()).isEqualTo(2);
        userUseCase.activate(email, bueno);
        assertThat(activa()).isTrue();
    }

    @Test
    @DisplayName("al 5.º fallo el código muere: el bueno ya no entra")
    void topePorCodigo() {
        String bueno = ultimoCodigo();
        for (int i = 0; i < UserUseCaseImpl.ACTIVATION_CODE_MAX_ATTEMPTS; i++) {
            assertThatThrownBy(() -> userUseCase.activate(email, otro(bueno))).isInstanceOf(BusinessException.class);
        }

        assertThatThrownBy(() -> userUseCase.activate(email, bueno)).isInstanceOf(BusinessException.class);
        assertThat(activa()).isFalse();
    }

    @Test
    @DisplayName("pedir otro código da 5 intentos nuevos, pero no pasa de 10 en 24 h")
    void reenviarNoDevuelveElTopeDiario() {
        for (int vuelta = 0; vuelta < 2; vuelta++) {
            String malo = otro(ultimoCodigo());
            for (int i = 0; i < UserUseCaseImpl.ACTIVATION_CODE_MAX_ATTEMPTS; i++) {
                assertThatThrownBy(() -> userUseCase.activate(email, malo)).isInstanceOf(BusinessException.class);
            }
            userUseCase.resendActivation(email);
            assertThat(intentos()).as("el reenvío devuelve los intentos del código").isZero();
        }

        assertThatThrownBy(() -> userUseCase.activate(email, ultimoCodigo())).isInstanceOf(BusinessException.class);
        assertThat(activa()).as("10 intentos en 24 h: ni el código bueno entra").isFalse();
    }

    @Test
    @DisplayName("20 intentos A LA VEZ no prueban más de 5 códigos")
    void intentosALaVezNoPasanDelTope() throws Exception {
        String malo = otro(ultimoCodigo());
        ExecutorService hilos = Executors.newFixedThreadPool(20);
        try {
            List<Callable<Boolean>> tareas = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                tareas.add(() -> {
                    try {
                        userUseCase.activate(email, malo);
                        return true;
                    } catch (BusinessException e) {
                        return false;
                    }
                });
            }
            for (Future<Boolean> f : hilos.invokeAll(tareas)) {
                assertThat(f.get()).isFalse();
            }
        } finally {
            hilos.shutdownNow();
        }

        assertThat(intentos()).as("la reserva atómica no deja pasar de 5").isEqualTo(5);
        assertThatThrownBy(() -> userUseCase.activate(email, ultimoCodigo())).isInstanceOf(BusinessException.class);
    }
}
