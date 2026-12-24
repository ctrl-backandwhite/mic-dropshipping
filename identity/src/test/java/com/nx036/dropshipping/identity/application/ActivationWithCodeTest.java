package com.nx036.dropshipping.identity.application;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.application.service.AuditLogger;
import com.nx036.dropshipping.identity.application.mapper.UserUpdateMapper;
import com.nx036.dropshipping.identity.application.port.AccountMailer;
import com.nx036.dropshipping.identity.application.service.PasswordPolicy;
import com.nx036.dropshipping.identity.application.usecase.impl.UserUseCaseImpl;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.PasswordResetTokenRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserAddressRepository;
import com.nx036.dropshipping.identity.infrastructure.security.oauth.JwtRevocationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * La cuenta se activa con un código de 6 cifras y el correo, en la web y en la app (17-dic-2026).
 *
 * <p>Lo que se rompería en producción: hasta esa fecha el correo traía un ENLACE a la web y la app pedía un código
 * que el correo no traía, así que quien se daba de alta en la app acababa en la web. Y con un código de 6 cifras el
 * límite de intentos es lo único que impide adivinarlo: si dejara de contar, un millón de intentos abrirían
 * cualquier cuenta pendiente con el correo de otro.
 */
class ActivationWithCodeTest {

    private static final String EMAIL = "ana@example.com";
    private static final Pattern CODE = Pattern.compile(">(\\d{6})</p>");

    private UserRepository userRepository;
    private AccountMailer accountMailer;
    private UserUseCaseImpl useCase;
    /** La cuenta de la prueba y los intentos de su ventana de 24 h: el doble de la reserva atómica de la base. */
    private User account;
    private int dailyAttempts;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        accountMailer = mock(AccountMailer.class);
        useCase = new UserUseCaseImpl(userRepository, mock(PasswordResetTokenRepository.class),
                mock(com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository.class),
                new BCryptPasswordEncoder(4), new PasswordPolicy(), accountMailer, mock(AuditLogger.class),
                mock(UserUpdateMapper.class), mock(UserAddressRepository.class), mock(JwtRevocationService.class),
                mock(com.nx036.dropshipping.identity.infrastructure.persistence.repository.WebSessionRepository.class));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(UUID.randomUUID());
            return u;
        });
        when(userRepository.update(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        // Reproduce el UPDATE condicionado: 5 por código (lo devuelve el reenvío) y 10 por cuenta en 24 h (no).
        when(userRepository.reserveActivationAttempt(any(UUID.class), anyInt(), anyInt())).thenAnswer(inv -> {
            if (account.getActivationAttempts() >= (int) inv.getArgument(1)
                    || dailyAttempts >= (int) inv.getArgument(2)) {
                return false;
            }
            account.setActivationAttempts(account.getActivationAttempts() + 1);
            dailyAttempts++;
            return true;
        });
    }

    /** Da de alta a Ana y devuelve el código que le ha llegado por correo. */
    private User annaSignup() {
        User ana = useCase.register(User.builder().email(EMAIL).displayName("Ana").language("es").build(),
                "Str0ngP@ssword!");
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(ana));
        account = ana;
        return ana;
    }

    private String codeFromEmail() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(accountMailer, atLeastOnce()).send(anyString(), anyString(), anyString(), vars.capture());
        Matcher m = CODE.matcher((String) vars.getValue().get("bodyHtml"));
        assertThat(m.find()).as("el correo tiene que traer un código de 6 cifras").isTrue();
        return m.group(1);
    }

    @Test
    @DisplayName("el correo trae un código de 6 cifras y NINGÚN enlace; en la base solo queda su hash")
    void theEmailCarriesTheCodeWithoutLink() {
        User ana = annaSignup();
        String codeText = codeFromEmail();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(accountMailer).send(anyString(), anyString(), anyString(), vars.capture());
        assertThat(vars.getValue()).doesNotContainKeys("ctaUrl", "ctaLabel");
        // La plantilla marca <html lang> con esta variable; sin ella el correo se declaraba español aunque el
        // texto fuera inglés o alemán (PRE, 18-dic-2026), y el traductor de Gmail o un lector de pantalla
        // lo leían mal.
        assertThat(vars.getValue()).containsKey("lang");
        assertThat(ana.getActivationCode()).isNotEqualTo(codeText).hasSize(64);
        assertThat(ana.getActivationAttempts()).isZero();
    }

    @Test
    @DisplayName("con el correo y el código del correo la cuenta queda activa y el código se borra")
    void theRightCodeActivates() {
        User ana = annaSignup();

        User activated = useCase.activate(EMAIL, codeFromEmail());

        assertThat(activated.isActive()).isTrue();
        assertThat(ana.getActivationCode()).isNull();
        assertThat(ana.getActivationCodeExpiresAt()).isNull();
    }

    @Test
    @DisplayName("el correo se normaliza y los espacios del código se ignoran: «123 456» pegado del correo vale")
    void normalizesEmailAndCode() {
        annaSignup();
        String codeText = codeFromEmail();

        User activated = useCase.activate("  Ana@Example.com ", codeText.substring(0, 3) + " " + codeText.substring(3));

        assertThat(activated.isActive()).isTrue();
    }

    @Test
    @DisplayName("un código erróneo no activa, cuenta un intento y da el mismo error que todo lo demás")
    void aWrongCodeCountsAsAnAttempt() {
        User ana = annaSignup();
        String bad = anotherCode(codeFromEmail());

        assertThatThrownBy(() -> useCase.activate(EMAIL, bad)).isInstanceOf(BusinessException.class).extracting("code")
                .isEqualTo("ACTIVATION_CODE_INVALID");
        assertThat(ana.isActive()).isFalse();
        assertThat(ana.getActivationAttempts()).isEqualTo(1);
    }

    @Test
    @DisplayName("tras 5 fallos el código deja de valer aunque luego llegue el bueno")
    void onFifthFailureTheCodeDies() {
        User ana = annaSignup();
        String goodCode = codeFromEmail();
        String bad = anotherCode(goodCode);
        for (int i = 0; i < UserUseCaseImpl.ACTIVATION_CODE_MAX_ATTEMPTS; i++) {
            assertThatThrownBy(() -> useCase.activate(EMAIL, bad)).isInstanceOf(BusinessException.class);
        }

        assertThatThrownBy(() -> useCase.activate(EMAIL, goodCode)).isInstanceOf(BusinessException.class);
        assertThat(ana.isActive()).isFalse();
    }

    @Test
    @DisplayName("sin intento reservado ni se compara: el código bueno tampoco entra")
    void withoutAReservedAttemptNothingIsCompared() {
        annaSignup();
        String goodCode = codeFromEmail();
        when(userRepository.reserveActivationAttempt(any(UUID.class), anyInt(), anyInt())).thenReturn(false);

        assertThatThrownBy(() -> useCase.activate(EMAIL, goodCode)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("ACTIVATION_CODE_INVALID");
    }

    @Test
    @DisplayName("pedir otro código NO devuelve los intentos del día: con 10 en 24 h ni el bueno entra")
    void resendingDoesNotRestoreTheDailyCap() {
        // Sin este tope, reenviando sin fin desde IP distintas se probaban 5 códigos de cada correo nuevo.
        annaSignup();
        for (int round = 0; round < 2; round++) {
            String bad = anotherCode(codeFromEmail());
            for (int i = 0; i < UserUseCaseImpl.ACTIVATION_CODE_MAX_ATTEMPTS; i++) {
                assertThatThrownBy(() -> useCase.activate(EMAIL, bad)).isInstanceOf(BusinessException.class);
            }
            useCase.resendActivation(EMAIL);
        }

        String newOne = codeFromEmail();
        assertThatThrownBy(() -> useCase.activate(EMAIL, newOne)).isInstanceOf(BusinessException.class);
        assertThat(account.isActive()).isFalse();
    }

    @Test
    @DisplayName("pedir otro código pone los intentos a cero y el anterior deja de valer")
    void resendingGivesANewCode() {
        User ana = annaSignup();
        String first = codeFromEmail();
        assertThatThrownBy(() -> useCase.activate(EMAIL, anotherCode(first))).isInstanceOf(BusinessException.class);

        useCase.resendActivation(EMAIL);
        String second = codeFromEmail();

        assertThat(ana.getActivationAttempts()).isZero();
        if (!second.equals(first)) {
            assertThatThrownBy(() -> useCase.activate(EMAIL, first)).isInstanceOf(BusinessException.class);
        }
        assertThat(useCase.activate(EMAIL, second).isActive()).isTrue();
    }

    @Test
    @DisplayName("un código caducado no activa")
    void expiredCode() {
        User ana = annaSignup();
        String codeText = codeFromEmail();
        ana.setActivationCodeExpiresAt(Instant.now().minus(1, ChronoUnit.MINUTES));

        assertThatThrownBy(() -> useCase.activate(EMAIL, codeText)).isInstanceOf(BusinessException.class);
        assertThat(ana.isActive()).isFalse();
    }

    @Test
    @DisplayName("un correo sin cuenta, una cuenta ya activa o dada de baja dan el MISMO error (no se enumera)")
    void sameErrorForEverything() {
        when(userRepository.findByEmail("nadie@example.com")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> useCase.activate("nadie@example.com", "123456")).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("ACTIVATION_CODE_INVALID");

        User ana = annaSignup();
        String codeText = codeFromEmail();
        ana.setActive(true);
        assertThatThrownBy(() -> useCase.activate(EMAIL, codeText)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("ACTIVATION_CODE_INVALID");

        ana.setActive(false);
        ana.setDeletedAt(Instant.now());
        assertThatThrownBy(() -> useCase.activate(EMAIL, codeText)).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("el contador de fallos sobrevive al error: la transacción no se deshace con BusinessException")
    void theCounterIsNotRolledBackByTheError() throws NoSuchMethodException {
        // Con el @Transactional por defecto, la excepción hace rollback y DESHACE el intento anotado: el límite de 5
        // no limitaría nada. Es la trampa que ya se vio con el código de recuperación de contraseña (v204).
        Method activate = UserUseCaseImpl.class.getMethod("activate", String.class, String.class);
        Transactional tx = activate.getAnnotation(Transactional.class);

        assertThat(tx).isNotNull();
        assertThat(tx.noRollbackFor()).contains(BusinessException.class);
    }

    @Test
    @DisplayName("esperaActivacion: solo con la contraseña buena de una cuenta pendiente (ni activa ni de baja)")
    void pendingActivationOnlyWithTheRightPassword() {
        User ana = annaSignup();

        assertThat(useCase.awaitsActivation(" ANA@example.com", "Str0ngP@ssword!")).isTrue();
        assertThat(useCase.awaitsActivation(EMAIL, "otra")).isFalse();
        assertThat(useCase.awaitsActivation(EMAIL, null)).isFalse();
        when(userRepository.findByEmail("nadie@example.com")).thenReturn(Optional.empty());
        assertThat(useCase.awaitsActivation("nadie@example.com", "Str0ngP@ssword!")).isFalse();

        ana.setDeletedAt(Instant.now());
        assertThat(useCase.awaitsActivation(EMAIL, "Str0ngP@ssword!")).isFalse();
        ana.setDeletedAt(null);
        ana.setActive(true);
        assertThat(useCase.awaitsActivation(EMAIL, "Str0ngP@ssword!")).isFalse();
    }

    /* ---------- sin transición: los enlaces viejos ya no activan (17-dic-2026) ---------- */

    @Test
    @DisplayName("sin correo no se activa nada, ni con el testigo de un enlace viejo, y ni se consulta la base")
    void withoutEmailNothingIsActivated() {
        // Los enlaces del correo antiguo caducaron todos el 16-dic-2026. Aceptar un testigo largo sin correo
        // volvería a abrir una forma de activar que no cuenta intentos: 5 por código y 10 al día no la cubren.
        String token = "a".repeat(43);

        assertThatThrownBy(() -> useCase.activate(null, token)).isInstanceOf(BusinessException.class).extracting("code")
                .isEqualTo("ACTIVATION_CODE_INVALID");
        assertThatThrownBy(() -> useCase.activate("  ", "123456")).isInstanceOf(BusinessException.class);
        verifyNoInteractions(userRepository);
    }

    private static String anotherCode(String codeText) {
        return codeText.equals("000000") ? "000001" : "000000";
    }
}
