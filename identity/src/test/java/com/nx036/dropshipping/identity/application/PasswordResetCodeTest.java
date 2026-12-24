package com.nx036.dropshipping.identity.application;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.application.service.AuditLogger;
import com.nx036.dropshipping.identity.application.mapper.UserUpdateMapper;
import com.nx036.dropshipping.identity.application.port.AccountMailer;
import com.nx036.dropshipping.identity.application.service.PasswordPolicy;
import com.nx036.dropshipping.identity.application.usecase.impl.UserUseCaseImpl;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.PasswordResetTokenEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.PasswordResetTokenRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserAddressRepository;
import com.nx036.dropshipping.identity.infrastructure.security.oauth.JwtRevocationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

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
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Recuperar la contraseña con un código de 6 cifras (la app móvil no abre el enlace del correo). Cubre lo que
 * se rompería en producción: un código que se pueda adivinar, un token viejo que siga valiendo, o una
 * respuesta distinta según exista o no el correo (enumeración de usuarios).
 */
@DisplayName("Recuperar contraseña con código de 6 cifras")
class PasswordResetCodeTest {

    private static final String EMAIL = "ana@x.com";
    private static final String NEW_PASSWORD = "Str0ngP@ssword!";
    private static final Pattern SIX_DIGITS = Pattern.compile("(?<!\\d)\\d{6}(?!\\d)");

    private final UserRepository userRepository = mock(UserRepository.class);
    private final PasswordResetTokenRepository tokens = mock(PasswordResetTokenRepository.class);
    private final com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository userJpa = mock(
            com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository.class);
    private final AccountMailer email = mock(AccountMailer.class);
    private final AuditLogger audit = mock(AuditLogger.class);
    private final JwtRevocationService revocation = mock(JwtRevocationService.class);
    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);

    private UserUseCaseImpl useCase;
    private final UUID userId = UUID.randomUUID();
    private User user;
    private PasswordResetTokenEntity fila;
    private String codeText;
    private String enlace;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void requestTheCode() {
        useCase = new UserUseCaseImpl(userRepository, tokens, userJpa, encoder, new PasswordPolicy(), email, audit,
                mock(UserUpdateMapper.class), mock(UserAddressRepository.class), revocation,
                mock(com.nx036.dropshipping.identity.infrastructure.persistence.repository.WebSessionRepository.class));
        user = User.builder().id(userId).email(EMAIL).displayName("Ana").language("es").role(UserRole.USER).active(true)
                .build();
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));
        when(userRepository.getById(userId)).thenReturn(user);
        when(userRepository.update(any(User.class))).thenAnswer(i -> i.getArgument(0));
        UserEntity managed = UserEntity.builder().email(EMAIL).role(UserRole.USER).active(true).build();
        managed.setId(userId);
        when(userJpa.findById(userId)).thenReturn(Optional.of(managed));
        when(tokens.save(any(PasswordResetTokenEntity.class))).thenAnswer(i -> i.getArgument(0));

        useCase.requestPasswordReset(EMAIL);

        ArgumentCaptor<PasswordResetTokenEntity> saved = ArgumentCaptor.forClass(PasswordResetTokenEntity.class);
        verify(tokens).save(saved.capture());
        fila = saved.getValue();
        fila.setCreatedAt(Instant.now());
        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(email).send(eq(EMAIL), anyString(), anyString(), vars.capture());
        String body = (String) vars.getValue().get("bodyHtml");
        Matcher m = SIX_DIGITS.matcher(body);
        assertThat(m.find()).as("el correo lleva el código de 6 cifras bien visible").isTrue();
        codeText = m.group();
        enlace = ((String) vars.getValue().get("ctaUrl")).replaceAll(".*token=", "");
        when(tokens.findFirstByUser_IdAndConsumedAtIsNullAndCodeHashIsNotNullOrderByCreatedAtDesc(userId))
                .thenReturn(Optional.of(fila));
    }

    private static String anotherCode(String codeText) {
        return "000000".equals(codeText) ? "111111" : "000000";
    }

    @Test
    @DisplayName("pedir el reset guarda el código CON HASH (nunca en claro) y deja el enlace funcionando")
    void storesTheHash() {
        assertThat(codeText).hasSize(6);
        assertThat(fila.getCodeHash()).isNotBlank().doesNotContain(codeText).hasSize(64);
        assertThat(fila.getCodeAttempts()).isZero();
        assertThat(fila.getTokenHash()).hasSize(64);
        assertThat(enlace).hasSize(64).as("el token del enlace sigue siendo el de 48 bytes en hex").isNotBlank();
    }

    @Test
    @DisplayName("código correcto: cambia la contraseña, consume la fila, revoca sesiones y audita")
    void correctCode() {
        useCase.confirmPasswordResetWithCode(EMAIL, codeText, NEW_PASSWORD);

        assertThat(encoder.matches(NEW_PASSWORD, user.getPasswordHash())).isTrue();
        assertThat(fila.getConsumedAt()).isNotNull();
        assertThat(user.getFailedLoginCount()).isZero();
        assertThat(user.getLockedUntil()).isNull();
        verify(revocation).revokeAllForClient(userId.toString());
        verify(audit).log(eq("auth.password_reset.confirm"), eq(EMAIL), anyMap());
    }

    @Test
    @DisplayName("código con espacios alrededor (pegado del correo) también vale")
    void codeWithSpaces() {
        useCase.confirmPasswordResetWithCode(EMAIL.toUpperCase(), "  " + codeText + " ", NEW_PASSWORD);
        assertThat(fila.getConsumedAt()).isNotNull();
    }

    @Test
    @DisplayName("código incorrecto: error genérico, cuenta el intento y NO cambia la contraseña")
    void incorrectCode() {
        assertThatThrownBy(() -> useCase.confirmPasswordResetWithCode(EMAIL, anotherCode(codeText), NEW_PASSWORD))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("text", IdentityErrorCode.RESET_CODE_INVALID);

        assertThat(fila.getCodeAttempts()).isEqualTo(1);
        assertThat(fila.getConsumedAt()).isNull();
        assertThat(user.getPasswordHash()).isNull();
        verify(revocation, never()).revokeAllForClient(anyString());
    }

    @Test
    @DisplayName("al 5.º fallo la fila queda consumida: ni el código bueno la reabre (fuerza bruta de 1e6)")
    void fiveAttempts() {
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> useCase.confirmPasswordResetWithCode(EMAIL, anotherCode(codeText), NEW_PASSWORD))
                    .isInstanceOf(BusinessException.class);
        }
        assertThat(fila.getCodeAttempts()).isEqualTo(5);
        assertThat(fila.getConsumedAt()).isNotNull();

        // Con la fila consumida el repositorio ya no la devuelve (consumed_at IS NULL): el código bueno falla.
        when(tokens.findFirstByUser_IdAndConsumedAtIsNullAndCodeHashIsNotNullOrderByCreatedAtDesc(userId))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> useCase.confirmPasswordResetWithCode(EMAIL, codeText, NEW_PASSWORD))
                .isInstanceOf(BusinessException.class);
        assertThat(user.getPasswordHash()).isNull();
    }

    /**
     * Pedir otro reset da un código nuevo con sus 5 intentos. Sin un tope POR CUENTA, quien ataca pedía códigos
     * sin fin desde IP distintas y probaba 5 cada vez hasta acertar uno de 1e6 (revisión de seguridad,
     * 14-dic-2026). Con 10 fallos al día entre todas las solicitudes, acertar cuesta de media decenas de miles de días.
     */
    @Test
    @DisplayName("con 10 fallos en 24 h entre todas las solicitudes, ni el código bueno vale hasta el día siguiente")
    void failureCapPerAccount() {
        when(tokens.sumCodeAttemptsSince(eq(userId), any(Instant.class))).thenReturn(10L);

        assertThatThrownBy(() -> useCase.confirmPasswordResetWithCode(EMAIL, codeText, NEW_PASSWORD))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("text", IdentityErrorCode.RESET_CODE_INVALID);
        assertThat(user.getPasswordHash()).isNull();
        // No gasta intento: el tope no se alimenta de sí mismo.
        assertThat(fila.getCodeAttempts()).isZero();
    }

    @Test
    @DisplayName("por debajo del tope diario el código bueno sigue valiendo")
    void underTheFailureCap() {
        when(tokens.sumCodeAttemptsSince(eq(userId), any(Instant.class))).thenReturn(9L);

        useCase.confirmPasswordResetWithCode(EMAIL, codeText, NEW_PASSWORD);

        assertThat(fila.getConsumedAt()).isNotNull();
    }

    @Test
    @DisplayName("el código caduca a los 15 minutos aunque el enlace dure 30")
    void expiredCode() {
        fila.setCreatedAt(Instant.now().minus(16, ChronoUnit.MINUTES));

        assertThatThrownBy(() -> useCase.confirmPasswordResetWithCode(EMAIL, codeText, NEW_PASSWORD))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("text", IdentityErrorCode.RESET_CODE_INVALID);
        assertThat(user.getPasswordHash()).isNull();
    }

    @Test
    @DisplayName("email inexistente: el MISMO error que un código malo, sin revelar si la cuenta existe")
    void unknownEmail() {
        when(userRepository.findByEmail("nadie@x.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.confirmPasswordResetWithCode("nadie@x.com", "123456", NEW_PASSWORD))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("text", IdentityErrorCode.RESET_CODE_INVALID);
    }

    @Test
    @DisplayName("cuenta sin ninguna solicitud vigente: mismo error genérico")
    void noPendingRequest() {
        when(tokens.findFirstByUser_IdAndConsumedAtIsNullAndCodeHashIsNotNullOrderByCreatedAtDesc(userId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.confirmPasswordResetWithCode(EMAIL, codeText, NEW_PASSWORD))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("text", IdentityErrorCode.RESET_CODE_INVALID);
    }

    @Test
    @DisplayName("un código que no son 6 cifras no llega a mirar la base: error genérico")
    void badFormat() {
        assertThatThrownBy(() -> useCase.confirmPasswordResetWithCode(EMAIL, "12ab56", NEW_PASSWORD))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("text", IdentityErrorCode.RESET_CODE_INVALID);
        assertThat(fila.getCodeAttempts()).isZero();
    }

    @Test
    @DisplayName("contraseña débil: se rechaza SIN gastar un intento del código")
    void weakPassword() {
        assertThatThrownBy(() -> useCase.confirmPasswordResetWithCode(EMAIL, codeText, "weak"))
                .isInstanceOf(BusinessException.class);
        assertThat(fila.getCodeAttempts()).isZero();
        assertThat(fila.getConsumedAt()).isNull();
    }

    @Test
    @DisplayName("el enlace de siempre sigue funcionando con el token del correo")
    void theLinkStillWorks() {
        when(tokens.findByTokenHash(fila.getTokenHash())).thenReturn(Optional.of(fila));
        fila.setUser(UserEntity.builder().build());
        fila.getUser().setId(userId);

        useCase.confirmPasswordReset(enlace, NEW_PASSWORD);

        assertThat(encoder.matches(NEW_PASSWORD, user.getPasswordHash())).isTrue();
        assertThat(fila.getConsumedAt()).isNotNull();
    }

    @Test
    @DisplayName("pedir otro reset invalida el token anterior (también su código)")
    void oldTokenInvalidated() {
        useCase.requestPasswordReset(EMAIL);

        // consumeAllActiveForUser corre en cada solicitud: la inicial y esta. Es lo que deja sin efecto el
        // enlace y el código viejos al emitir los nuevos.
        verify(tokens, org.mockito.Mockito.times(2)).consumeAllActiveForUser(eq(userId), any(Instant.class));
    }
}
