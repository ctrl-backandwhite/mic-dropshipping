package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.application.mapper.UserUpdateMapper;
import com.nexaplatform.dropshipping.application.service.AuditLogger;
import com.nexaplatform.dropshipping.application.service.PasswordPolicy;
import com.nexaplatform.dropshipping.application.usecase.impl.UserUseCaseImpl;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.domain.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.email.EmailQueueService;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PasswordResetTokenRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserAddressRepository;
import com.nexaplatform.dropshipping.infrastructure.security.oauth.JwtRevocationService;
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
class ActivacionConCodigoTest {

    private static final String EMAIL = "ana@example.com";
    private static final Pattern CODIGO = Pattern.compile(">(\\d{6})</p>");

    private UserRepository userRepository;
    private EmailQueueService emailQueueService;
    private UserUseCaseImpl useCase;
    /** La cuenta de la prueba y los intentos de su ventana de 24 h: el doble de la reserva atómica de la base. */
    private User cuenta;
    private int intentosDelDia;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        emailQueueService = mock(EmailQueueService.class);
        useCase = new UserUseCaseImpl(userRepository, mock(PasswordResetTokenRepository.class),
                mock(com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository.class),
                new BCryptPasswordEncoder(4), new PasswordPolicy(), emailQueueService, mock(AuditLogger.class),
                mock(UserUpdateMapper.class), mock(UserAddressRepository.class), mock(JwtRevocationService.class),
                mock(com.nexaplatform.dropshipping.infrastructure.persistence.repository.WebSessionRepository.class));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(UUID.randomUUID());
            return u;
        });
        when(userRepository.update(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        // Reproduce el UPDATE condicionado: 5 por código (lo devuelve el reenvío) y 10 por cuenta en 24 h (no).
        when(userRepository.reservaIntentoDeActivacion(any(UUID.class), anyInt(), anyInt())).thenAnswer(inv -> {
            if (cuenta.getActivationAttempts() >= (int) inv.getArgument(1)
                    || intentosDelDia >= (int) inv.getArgument(2)) {
                return false;
            }
            cuenta.setActivationAttempts(cuenta.getActivationAttempts() + 1);
            intentosDelDia++;
            return true;
        });
    }

    /** Da de alta a Ana y devuelve el código que le ha llegado por correo. */
    private User altaDeAna() {
        User ana = useCase.register(User.builder().email(EMAIL).displayName("Ana").language("es").build(),
                "Str0ngP@ssword!");
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(ana));
        cuenta = ana;
        return ana;
    }

    private String codigoDelCorreo() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(emailQueueService, atLeastOnce()).enqueue(anyString(), anyString(), anyString(), vars.capture());
        Matcher m = CODIGO.matcher((String) vars.getValue().get("bodyHtml"));
        assertThat(m.find()).as("el correo tiene que traer un código de 6 cifras").isTrue();
        return m.group(1);
    }

    @Test
    @DisplayName("el correo trae un código de 6 cifras y NINGÚN enlace; en la base solo queda su hash")
    void elCorreoTraeElCodigoSinEnlace() {
        User ana = altaDeAna();
        String codigo = codigoDelCorreo();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(emailQueueService).enqueue(anyString(), anyString(), anyString(), vars.capture());
        assertThat(vars.getValue()).doesNotContainKeys("ctaUrl", "ctaLabel");
        // La plantilla marca <html lang> con esta variable; sin ella el correo se declaraba español aunque el
        // texto fuera inglés o alemán (PRE, 18-dic-2026), y el traductor de Gmail o un lector de pantalla
        // lo leían mal.
        assertThat(vars.getValue()).containsKey("lang");
        assertThat(ana.getActivationCode()).isNotEqualTo(codigo).hasSize(64);
        assertThat(ana.getActivationAttempts()).isZero();
    }

    @Test
    @DisplayName("con el correo y el código del correo la cuenta queda activa y el código se borra")
    void elCodigoBuenoActiva() {
        User ana = altaDeAna();

        User activada = useCase.activate(EMAIL, codigoDelCorreo());

        assertThat(activada.isActive()).isTrue();
        assertThat(ana.getActivationCode()).isNull();
        assertThat(ana.getActivationCodeExpiresAt()).isNull();
    }

    @Test
    @DisplayName("el correo se normaliza y los espacios del código se ignoran: «123 456» pegado del correo vale")
    void normalizaCorreoYCodigo() {
        altaDeAna();
        String codigo = codigoDelCorreo();

        User activada = useCase.activate("  Ana@Example.com ", codigo.substring(0, 3) + " " + codigo.substring(3));

        assertThat(activada.isActive()).isTrue();
    }

    @Test
    @DisplayName("un código erróneo no activa, cuenta un intento y da el mismo error que todo lo demás")
    void codigoErroneoCuentaUnIntento() {
        User ana = altaDeAna();
        String malo = otroCodigo(codigoDelCorreo());

        assertThatThrownBy(() -> useCase.activate(EMAIL, malo)).isInstanceOf(BusinessException.class).extracting("code")
                .isEqualTo("ACTIVATION_CODE_INVALID");
        assertThat(ana.isActive()).isFalse();
        assertThat(ana.getActivationAttempts()).isEqualTo(1);
    }

    @Test
    @DisplayName("tras 5 fallos el código deja de valer aunque luego llegue el bueno")
    void alQuintoFalloElCodigoMuere() {
        User ana = altaDeAna();
        String bueno = codigoDelCorreo();
        String malo = otroCodigo(bueno);
        for (int i = 0; i < UserUseCaseImpl.ACTIVATION_CODE_MAX_ATTEMPTS; i++) {
            assertThatThrownBy(() -> useCase.activate(EMAIL, malo)).isInstanceOf(BusinessException.class);
        }

        assertThatThrownBy(() -> useCase.activate(EMAIL, bueno)).isInstanceOf(BusinessException.class);
        assertThat(ana.isActive()).isFalse();
    }

    @Test
    @DisplayName("sin intento reservado ni se compara: el código bueno tampoco entra")
    void sinIntentoReservadoNoSeCompara() {
        altaDeAna();
        String bueno = codigoDelCorreo();
        when(userRepository.reservaIntentoDeActivacion(any(UUID.class), anyInt(), anyInt())).thenReturn(false);

        assertThatThrownBy(() -> useCase.activate(EMAIL, bueno)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("ACTIVATION_CODE_INVALID");
    }

    @Test
    @DisplayName("pedir otro código NO devuelve los intentos del día: con 10 en 24 h ni el bueno entra")
    void reenviarNoDevuelveElTopeDiario() {
        // Sin este tope, reenviando sin fin desde IP distintas se probaban 5 códigos de cada correo nuevo.
        altaDeAna();
        for (int vuelta = 0; vuelta < 2; vuelta++) {
            String malo = otroCodigo(codigoDelCorreo());
            for (int i = 0; i < UserUseCaseImpl.ACTIVATION_CODE_MAX_ATTEMPTS; i++) {
                assertThatThrownBy(() -> useCase.activate(EMAIL, malo)).isInstanceOf(BusinessException.class);
            }
            useCase.resendActivation(EMAIL);
        }

        String nuevo = codigoDelCorreo();
        assertThatThrownBy(() -> useCase.activate(EMAIL, nuevo)).isInstanceOf(BusinessException.class);
        assertThat(cuenta.isActive()).isFalse();
    }

    @Test
    @DisplayName("pedir otro código pone los intentos a cero y el anterior deja de valer")
    void reenviarDaUnCodigoNuevo() {
        User ana = altaDeAna();
        String primero = codigoDelCorreo();
        assertThatThrownBy(() -> useCase.activate(EMAIL, otroCodigo(primero))).isInstanceOf(BusinessException.class);

        useCase.resendActivation(EMAIL);
        String segundo = codigoDelCorreo();

        assertThat(ana.getActivationAttempts()).isZero();
        if (!segundo.equals(primero)) {
            assertThatThrownBy(() -> useCase.activate(EMAIL, primero)).isInstanceOf(BusinessException.class);
        }
        assertThat(useCase.activate(EMAIL, segundo).isActive()).isTrue();
    }

    @Test
    @DisplayName("un código caducado no activa")
    void codigoCaducado() {
        User ana = altaDeAna();
        String codigo = codigoDelCorreo();
        ana.setActivationCodeExpiresAt(Instant.now().minus(1, ChronoUnit.MINUTES));

        assertThatThrownBy(() -> useCase.activate(EMAIL, codigo)).isInstanceOf(BusinessException.class);
        assertThat(ana.isActive()).isFalse();
    }

    @Test
    @DisplayName("un correo sin cuenta, una cuenta ya activa o dada de baja dan el MISMO error (no se enumera)")
    void mismoErrorParaTodo() {
        when(userRepository.findByEmail("nadie@example.com")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> useCase.activate("nadie@example.com", "123456")).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("ACTIVATION_CODE_INVALID");

        User ana = altaDeAna();
        String codigo = codigoDelCorreo();
        ana.setActive(true);
        assertThatThrownBy(() -> useCase.activate(EMAIL, codigo)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("ACTIVATION_CODE_INVALID");

        ana.setActive(false);
        ana.setDeletedAt(Instant.now());
        assertThatThrownBy(() -> useCase.activate(EMAIL, codigo)).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("el contador de fallos sobrevive al error: la transacción no se deshace con BusinessException")
    void elContadorNoSeDeshaceConElError() throws NoSuchMethodException {
        // Con el @Transactional por defecto, la excepción hace rollback y DESHACE el intento anotado: el límite de 5
        // no limitaría nada. Es la trampa que ya se vio con el código de recuperación de contraseña (v204).
        Method activar = UserUseCaseImpl.class.getMethod("activate", String.class, String.class);
        Transactional tx = activar.getAnnotation(Transactional.class);

        assertThat(tx).isNotNull();
        assertThat(tx.noRollbackFor()).contains(BusinessException.class);
    }

    @Test
    @DisplayName("esperaActivacion: solo con la contraseña buena de una cuenta pendiente (ni activa ni de baja)")
    void esperaActivacionSoloConLaContrasenaBuena() {
        User ana = altaDeAna();

        assertThat(useCase.esperaActivacion(" ANA@example.com", "Str0ngP@ssword!")).isTrue();
        assertThat(useCase.esperaActivacion(EMAIL, "otra")).isFalse();
        assertThat(useCase.esperaActivacion(EMAIL, null)).isFalse();
        when(userRepository.findByEmail("nadie@example.com")).thenReturn(Optional.empty());
        assertThat(useCase.esperaActivacion("nadie@example.com", "Str0ngP@ssword!")).isFalse();

        ana.setDeletedAt(Instant.now());
        assertThat(useCase.esperaActivacion(EMAIL, "Str0ngP@ssword!")).isFalse();
        ana.setDeletedAt(null);
        ana.setActive(true);
        assertThat(useCase.esperaActivacion(EMAIL, "Str0ngP@ssword!")).isFalse();
    }

    /* ---------- sin transición: los enlaces viejos ya no activan (17-dic-2026) ---------- */

    @Test
    @DisplayName("sin correo no se activa nada, ni con el testigo de un enlace viejo, y ni se consulta la base")
    void sinCorreoNoSeActivaNada() {
        // Los enlaces del correo antiguo caducaron todos el 16-dic-2026. Aceptar un testigo largo sin correo
        // volvería a abrir una forma de activar que no cuenta intentos: 5 por código y 10 al día no la cubren.
        String testigo = "a".repeat(43);

        assertThatThrownBy(() -> useCase.activate(null, testigo)).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo("ACTIVATION_CODE_INVALID");
        assertThatThrownBy(() -> useCase.activate("  ", "123456")).isInstanceOf(BusinessException.class);
        verifyNoInteractions(userRepository);
    }

    private static String otroCodigo(String codigo) {
        return codigo.equals("000000") ? "000001" : "000000";
    }
}
