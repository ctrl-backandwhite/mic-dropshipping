package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.application.usecase.impl.UserUseCaseImpl;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.messaging.infrastructure.email.EmailQueueService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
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
@Tag("identity")
@Tag("messaging")
class ActivationWithCodeIT extends BaseIntegration {

    private static final String PASSWORD = "Str0ngP@ssword!";
    private static final Pattern CODE = Pattern.compile(">(\\d{6})</p>");

    @MockitoBean
    private EmailQueueService emailQueue;
    @Autowired
    private UserUseCase userUseCase;

    private String email;

    @BeforeEach
    void signUp() {
        email = "activa-" + UUID.randomUUID() + "@nx036.test";
        userUseCase.register(User.builder().email(email).displayName("Ana").language("es").build(), PASSWORD);
    }

    @SuppressWarnings("unchecked")
    private String lastCode() {
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(emailQueue, atLeastOnce()).send(eq(email), anyString(), anyString(), vars.capture());
        Matcher m = CODE.matcher((String) vars.getValue().get("bodyHtml"));
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private static String another(String codeText) {
        return "000000".equals(codeText) ? "111111" : "000000";
    }

    private int attempts() {
        return jdbcTemplate.queryForObject("SELECT activation_attempts FROM users WHERE email = ?", Integer.class,
                email);
    }

    private boolean isActiveEntry() {
        return Boolean.TRUE
                .equals(jdbcTemplate.queryForObject("SELECT active FROM users WHERE email = ?", Boolean.class, email));
    }

    @Test
    @DisplayName("el código bueno activa y cada fallo queda escrito aunque la petición acabe en error")
    void everyFailureIsPersisted() {
        String goodCode = lastCode();
        assertThatThrownBy(() -> userUseCase.activate(email, another(goodCode))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> userUseCase.activate(email, another(goodCode))).isInstanceOf(BusinessException.class);

        assertThat(attempts()).isEqualTo(2);
        userUseCase.activate(email, goodCode);
        assertThat(isActiveEntry()).isTrue();
    }

    @Test
    @DisplayName("al 5.º fallo el código muere: el bueno ya no entra")
    void capPerCode() {
        String goodCode = lastCode();
        for (int i = 0; i < UserUseCaseImpl.ACTIVATION_CODE_MAX_ATTEMPTS; i++) {
            assertThatThrownBy(() -> userUseCase.activate(email, another(goodCode)))
                    .isInstanceOf(BusinessException.class);
        }

        assertThatThrownBy(() -> userUseCase.activate(email, goodCode)).isInstanceOf(BusinessException.class);
        assertThat(isActiveEntry()).isFalse();
    }

    @Test
    @DisplayName("pedir otro código da 5 intentos nuevos, pero no pasa de 10 en 24 h")
    void resendingDoesNotRestoreTheDailyCap() {
        for (int round = 0; round < 2; round++) {
            String bad = another(lastCode());
            for (int i = 0; i < UserUseCaseImpl.ACTIVATION_CODE_MAX_ATTEMPTS; i++) {
                assertThatThrownBy(() -> userUseCase.activate(email, bad)).isInstanceOf(BusinessException.class);
            }
            userUseCase.resendActivation(email);
            assertThat(attempts()).as("el reenvío devuelve los intentos del código").isZero();
        }

        assertThatThrownBy(() -> userUseCase.activate(email, lastCode())).isInstanceOf(BusinessException.class);
        assertThat(isActiveEntry()).as("10 intentos en 24 h: ni el código bueno entra").isFalse();
    }

    @Test
    @DisplayName("20 intentos A LA VEZ no prueban más de 5 códigos")
    void concurrentAttemptsDoNotExceedTheCap() throws Exception {
        String bad = another(lastCode());
        ExecutorService threads = Executors.newFixedThreadPool(20);
        try {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                tasks.add(() -> {
                    try {
                        userUseCase.activate(email, bad);
                        return true;
                    } catch (BusinessException e) {
                        return false;
                    }
                });
            }
            for (Future<Boolean> f : threads.invokeAll(tasks)) {
                assertThat(f.get()).isFalse();
            }
        } finally {
            threads.shutdownNow();
        }

        assertThat(attempts()).as("la reserva atómica no deja pasar de 5").isEqualTo(5);
        assertThatThrownBy(() -> userUseCase.activate(email, lastCode())).isInstanceOf(BusinessException.class);
    }
}
