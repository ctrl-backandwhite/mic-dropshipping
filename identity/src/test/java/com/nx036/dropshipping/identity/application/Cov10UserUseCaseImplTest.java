package com.nx036.dropshipping.identity.application;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ConflictException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.application.service.AuditLogger;
import com.nx036.dropshipping.identity.application.mapper.UserUpdateMapper;
import com.nx036.dropshipping.identity.application.port.AccountMailer;
import com.nx036.dropshipping.identity.application.service.PasswordPolicy;
import com.nx036.dropshipping.identity.application.usecase.GoogleLoginOutcome;
import com.nx036.dropshipping.identity.application.usecase.impl.UserUseCaseImpl;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.domain.repository.UserRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.PasswordResetTokenEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.PasswordResetTokenRepository;
import com.nx036.dropshipping.identity.infrastructure.security.oauth.JwtRevocationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Reglas de cuenta que la suite existente no fija: baja de cuenta (borrado lógico con código), gestión
 * administrativa (bloqueo, borrado, invitación) y los filtros del listado del panel.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov10UserUseCaseImplTest {

    @Mock
    UserRepository userRepository;
    @Mock
    PasswordResetTokenRepository resetTokenRepository;
    @Mock
    com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository userJpaRepository;
    @Mock
    AccountMailer accountMailer;
    @Mock
    AuditLogger auditLogger;
    @Mock
    UserUpdateMapper userUpdateMapper;

    PasswordEncoder encoder = new BCryptPasswordEncoder(4); // coste bajo: los tests no son un banco
    PasswordPolicy policy = new PasswordPolicy();

    JwtRevocationService jwtRevocationService;
    @Mock
    private com.nx036.dropshipping.identity.infrastructure.persistence.repository.WebSessionRepository webSessionRepository;
    UserUseCaseImpl useCase;

    @BeforeEach
    void setUp() throws Exception {
        when(userRepository.reserveDeletionAttempt(any(), anyInt(), anyInt())).thenReturn(true);
        jwtRevocationService = mock(JwtRevocationService.class);
        useCase = new UserUseCaseImpl(userRepository, resetTokenRepository, userJpaRepository, encoder, policy,
                accountMailer, auditLogger, userUpdateMapper,
                mock(com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserAddressRepository.class),
                jwtRevocationService, webSessionRepository);
        Field baseUrl = UserUseCaseImpl.class.getDeclaredField("storefrontBaseUrl");
        baseUrl.setAccessible(true);
        baseUrl.set(useCase, "https://tienda.example");
        when(userRepository.update(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            if (u.getId() == null) {
                u.setId(UUID.randomUUID());
            }
            return u;
        });
    }

    /* ---------- alta ---------- */

    @Test
    void theVisibleNameIsBuiltFromFirstAndLastNameWhenNotProvided() {
        User candidate = User.builder().email("ana@x.com").firstName(" Ana ").lastName1("Pérez ").lastName2(" Gil")
                .language("es").build();

        User created = useCase.register(candidate, "Str0ngP@ssword!");

        // Sin esto la barra de navegación y los emails saludarían a un usuario sin nombre.
        assertThat(created.getDisplayName()).isEqualTo("Ana Pérez Gil");
    }

    @Test
    void aSignUpWithNoNameLeavesTheVisibleNameEmptyWithoutCrashing() {
        User created = useCase.register(User.builder().email("ana@x.com").build(), "Str0ngP@ssword!");

        assertThat(created.getDisplayName()).isNull();
        // Sin idioma se asume español: el email tiene que salir en algún idioma.
        assertThat(created.getLanguage()).isEqualTo("es");
    }

    @Test
    void theActivationEmailCarriesASixDigitCodeAndNoLink() {
        useCase.register(User.builder().email("ana@x.com").displayName("Ana").build(), "Str0ngP@ssword!");

        // Un enlace llevaba a la web también a quien se daba de alta en la app (17-dic-2026).
        Map<String, Object> vars = lastEmailVars();
        assertThat(vars).doesNotContainKey("ctaUrl");
        assertThat((String) vars.get("bodyHtml")).containsPattern(">\\d{6}</p>");
    }

    /* ---------- aviso de acceso ---------- */

    @Test
    void theSignInNoticeCarriesTheResolvedDateNotThePlaceholder() {
        when(userRepository.findByEmail("ana@x.com")).thenReturn(Optional
                .of(User.builder().id(UUID.randomUUID()).email("ana@x.com").displayName("Ana").language("es").build()));

        useCase.notifyLoginDetected(" Ana@X.com ");

        Map<String, Object> vars = lastEmailVars();
        assertThat((String) vars.get("bodyHtml")).doesNotContain("{date}").contains("UTC");
        assertThat(vars).containsEntry("ctaUrl", "https://tienda.example/password-reset");
    }

    @Test
    void aLoginNoticeForAnUnknownEmailSendsNothingButIsAudited() {
        when(userRepository.findByEmail("nadie@x.com")).thenReturn(Optional.empty());

        useCase.notifyLoginDetected("nadie@x.com");

        verify(accountMailer, never()).send(anyString(), anyString(), anyString(), anyMap());
        verify(auditLogger).log(eq("auth.login_notify"), eq("nadie@x.com"), anyMap());
    }

    /* ---------- baja de cuenta ---------- */

    @Test
    void requestingDeletionGeneratesASixDigitCodeWithExpiry() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").displayName("Ana").language("es").build();
        when(userRepository.getById(id)).thenReturn(u);

        useCase.requestAccountDeletion(id);

        ArgumentCaptor<Map<String, Object>> data = ArgumentCaptor.forClass(Map.class);
        verify(accountMailer).send(eq("ana@x.com"), anyString(), eq("emails/account-deletion-code"), data.capture());
        String codeText = (String) data.getValue().get("code");
        assertThat(codeText).matches("\\d{6}");
        // En la base, solo su huella: leer la tabla no sirve para dar de baja a nadie.
        assertThat(u.getDeletionCode()).hasSize(64).doesNotContain(codeText);
        assertThat(u.getDeletionCodeExpiresAt()).isAfter(Instant.now());
        verify(userRepository).resetDeletionAttempts(id);
    }

    private static String fingerprint(UUID id, String codeText) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(("baja:" + id + ":" + codeText).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void eachDeletionAttemptIsReservedBeforeComparingAndWithoutItEvenTheRightOneFails() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").deletionCode(fingerprint(id, "123456"))
                .deletionCodeExpiresAt(Instant.now().plusSeconds(600)).active(true).build();
        when(userRepository.getById(id)).thenReturn(u);
        when(userRepository.reserveDeletionAttempt(id, 5, 10)).thenReturn(false);

        assertThatThrownBy(() -> useCase.confirmAccountDeletion(id, "123456")).isInstanceOf(BusinessException.class);
        assertThat(u.isActive()).isTrue();
    }

    @Test
    void aFailureDoesNotEraseTheCodeButIsCounted() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").deletionCode(fingerprint(id, "123456"))
                .deletionCodeExpiresAt(Instant.now().plusSeconds(600)).active(true).build();
        when(userRepository.getById(id)).thenReturn(u);
        when(userRepository.reserveDeletionAttempt(id, 5, 10)).thenReturn(true);

        assertThatThrownBy(() -> useCase.confirmAccountDeletion(id, "999999")).isInstanceOf(BusinessException.class);

        verify(userRepository).reserveDeletionAttempt(id, 5, 10);
        assertThat(u.getDeletionCode()).isEqualTo(fingerprint(id, "123456"));
    }

    /**
     * EN EL IDIOMA DE LA CUENTA. El aviso de borrado salía siempre en español, así que quien se
     * registró en inglés recibía en un idioma que no entiende justo el correo que le pide un código.
     */
    @Test
    void theDeletionEmailGoesInTheAccountLanguage() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ann@x.com").displayName("Ann").language("en").build();
        when(userRepository.getById(id)).thenReturn(u);

        useCase.requestAccountDeletion(id);

        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> data = ArgumentCaptor.forClass(Map.class);
        verify(accountMailer).send(eq("ann@x.com"), subject.capture(), eq("emails/account-deletion-code"),
                data.capture());
        assertThat(subject.getValue()).isEqualTo("Confirm your account deletion — NX036");
        assertThat(data.getValue()).containsEntry("title", "Confirm your account deletion");
        assertThat(data.getValue().get("intro").toString()).startsWith("You asked to delete");
    }

    @Test
    void confirmingDeletionWithANonMatchingCodeIsRejected() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").deletionCode(fingerprint(id, "123456"))
                .deletionCodeExpiresAt(Instant.now().plusSeconds(600)).active(true).build();
        when(userRepository.getById(id)).thenReturn(u);

        assertThatThrownBy(() -> useCase.confirmAccountDeletion(id, "999999")).isInstanceOf(BusinessException.class);
        assertThat(u.getDeletedAt()).isNull();
        assertThat(u.isActive()).isTrue();
    }

    @Test
    void confirmingDeletionWithAnExpiredCodeIsRejected() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").deletionCode(fingerprint(id, "123456"))
                .deletionCodeExpiresAt(Instant.now().minusSeconds(1)).active(true).build();
        when(userRepository.getById(id)).thenReturn(u);

        assertThatThrownBy(() -> useCase.confirmAccountDeletion(id, "123456")).isInstanceOf(BusinessException.class);
        assertThat(u.getDeletedAt()).isNull();
    }

    @Test
    void confirmingDeletionWithoutHavingRequestedItIsRejected() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").active(true).build();
        when(userRepository.getById(id)).thenReturn(u);

        assertThatThrownBy(() -> useCase.confirmAccountDeletion(id, "123456")).isInstanceOf(BusinessException.class);
    }

    @Test
    void deletionIsLogicalTheRowIsKeptOnlyFlaggedAndDisabled() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").deletionCode(fingerprint(id, "123456"))
                .deletionCodeExpiresAt(Instant.now().plusSeconds(600)).active(true).build();
        when(userRepository.getById(id)).thenReturn(u);

        useCase.confirmAccountDeletion(id, "  123456  ");

        assertThat(u.getDeletedAt()).isNotNull();
        assertThat(u.isActive()).isFalse();
        assertThat(u.getDeletionCode()).isNull();
        assertThat(u.getDeletionCodeExpiresAt()).isNull();
        // Borrar la fila arrastraría pedidos, facturas y comisiones: la baja nunca es física.
        verify(userRepository, never()).delete(any());
    }

    /**
     * Darse de baja tiene que cortar TAMBIÉN el acceso social.
     *
     * <p>La baja deja {@code active=false} y {@code deleted_at}, pero conservaba el vínculo con Google, y
     * ese camino no pasa por donde se evalúa el estado de la cuenta: quien se daba de baja volvía a entrar
     * con un clic. Y como {@code deleted_at} la oculta de los listados del panel, ningún administrador
     * podía verla para volver a cerrarla. El borrado del administrador sí lo hacía bien
     * ({@code anonymise()} desvincula); era la baja del propio usuario la que no.
     */
    @Test
    void deletingTheAccountUnlinksGoogleSoNobodyCanSignInAgain() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").deletionCode(fingerprint(id, "123456"))
                .deletionCodeExpiresAt(Instant.now().plusSeconds(600)).active(true).googleLinked(true).build();
        when(userRepository.getById(id)).thenReturn(u);

        useCase.confirmAccountDeletion(id, "123456");

        assertThat(u.isGoogleLinked()).isFalse();
    }

    /**
     * Bloquear o desactivar a alguien tiene que cerrarle la sesión abierta.
     *
     * <p>Cambiar el rol, la contraseña, restablecerla, borrar la cuenta y darse de baja SÍ revocaban; el
     * bloqueo y la desactivación desde el panel, no. El operador bloqueaba a un usuario abusivo y este ni
     * se enteraba: su token seguía sirviendo hasta caducar.
     */
    @Test
    void blockingAUserClosesTheirOpenSession() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").active(true).build();
        when(userRepository.getById(id)).thenReturn(u);
        when(userRepository.update(any())).thenAnswer(i -> i.getArgument(0));

        useCase.lock(id, 60);

        verify(jwtRevocationService).revokeAllForClient(id.toString());
    }

    @Test
    void deactivatingAUserFromThePanelClosesTheirOpenSession() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").active(true).build();
        when(userRepository.getById(id)).thenReturn(u);
        when(userRepository.update(any())).thenAnswer(i -> i.getArgument(0));

        useCase.editUser(id, User.builder().build(), false);

        verify(jwtRevocationService).revokeAllForClient(id.toString());
    }

    /** Reactivar no revoca nada: no hay sesión que cortar y cortarla sería gratuito. */
    @Test
    void reactivatingAUserDoesNotTouchTheirSessions() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").active(false).build();
        when(userRepository.getById(id)).thenReturn(u);
        when(userRepository.update(any())).thenAnswer(i -> i.getArgument(0));

        useCase.editUser(id, User.builder().build(), true);

        verify(jwtRevocationService, never()).revokeAllForClient(anyString());
    }

    /* ---------- contraseñas ---------- */

    @Test
    void anAlreadyConsumedResetTokenCannotBeUsedTwice() {
        PasswordResetTokenEntity prt = PasswordResetTokenEntity.builder()
                .user(UserEntity.builder().email("ana@x.com").build()).expiresAt(Instant.now().plusSeconds(600))
                .consumedAt(Instant.now()).build();
        when(resetTokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(prt));

        assertThatThrownBy(() -> useCase.confirmPasswordReset("token", "Str0ngP@ssword!"))
                .isInstanceOf(BusinessException.class);
        verify(userRepository, never()).update(any());
    }

    @Test
    void anExpiredTokenDoesNotResetThePassword() {
        PasswordResetTokenEntity prt = PasswordResetTokenEntity.builder()
                .user(UserEntity.builder().email("ana@x.com").build()).expiresAt(Instant.now().minusSeconds(1)).build();
        when(resetTokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(prt));

        assertThatThrownBy(() -> useCase.confirmPasswordReset("token", "Str0ngP@ssword!"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void resettingThePasswordAlsoUnlocksTheAccountAndBurnsTheToken() {
        UUID id = UUID.randomUUID();
        UserEntity managed = UserEntity.builder().email("ana@x.com").build();
        managed.setId(id);
        PasswordResetTokenEntity prt = PasswordResetTokenEntity.builder().user(managed)
                .expiresAt(Instant.now().plusSeconds(600)).build();
        User u = User.builder().id(id).email("ana@x.com").failedLoginCount(5)
                .lockedUntil(Instant.now().plusSeconds(600)).build();
        when(resetTokenRepository.findByTokenHash(anyString())).thenReturn(Optional.of(prt));
        when(userRepository.getById(id)).thenReturn(u);

        useCase.confirmPasswordReset("token", "Str0ngP@ssword!");

        assertThat(encoder.matches("Str0ngP@ssword!", u.getPasswordHash())).isTrue();
        // Quien acaba de demostrar que controla el correo no puede quedarse fuera por el bloqueo previo.
        assertThat(u.getFailedLoginCount()).isZero();
        assertThat(u.getLockedUntil()).isNull();
        assertThat(prt.getConsumedAt()).isNotNull();
        verify(resetTokenRepository).save(prt);
    }

    @Test
    void changingThePasswordRequiresThePolicyBeforeTouchingAnything() {
        User u = User.builder().id(UUID.randomUUID()).email("ana@x.com").passwordHash("previo").build();

        assertThatThrownBy(() -> useCase.changePassword(u, "1234")).isInstanceOf(BusinessException.class);
        assertThat(u.getPasswordHash()).isEqualTo("previo");
        verify(userRepository, never()).update(any());
    }

    @Test
    void theAdminCanTriggerAUsersPasswordReset() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").displayName("Ana").language("es").build();
        when(userRepository.getById(id)).thenReturn(u);
        when(userRepository.findByEmail("ana@x.com")).thenReturn(Optional.of(u));
        when(userJpaRepository.findById(id)).thenReturn(Optional.of(UserEntity.builder().email("ana@x.com").build()));

        useCase.adminResetPassword(id);

        verify(resetTokenRepository).save(any(PasswordResetTokenEntity.class));
        verify(auditLogger).log(eq("auth.admin.password_reset"), eq("ana@x.com"), anyMap());
    }

    /* ---------- gestión administrativa ---------- */

    @Test
    void changingTheRoleWithoutSpecifyingItIsRejected() {
        UUID id = UUID.randomUUID();

        assertThatThrownBy(() -> useCase.changeRole(id, null)).isInstanceOf(BusinessException.class);
        verify(userRepository, never()).update(any());
    }

    @Test
    void demotingAnAdminInvalidatesTheirTokensImmediately() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("admin@x.com").role(UserRole.ADMIN).build();
        when(userRepository.getById(id)).thenReturn(u);

        useCase.changeRole(id, "user");

        assertThat(u.getRole()).isEqualTo(UserRole.USER);
        // El rol viaja en el token (60 min): sin revocar conservaría los permisos de admin hasta caducar.
        verify(jwtRevocationService).revokeAllForClient(id.toString());
    }

    @Test
    void blockingAndUnblockingAdjustTheLockAndTheFailureCounter() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").failedLoginCount(5).build();
        when(userRepository.getById(id)).thenReturn(u);

        useCase.lock(id, 30);
        assertThat(u.getLockedUntil()).isAfter(Instant.now().plus(29, ChronoUnit.MINUTES));

        useCase.unlock(id);
        assertThat(u.getLockedUntil()).isNull();
        assertThat(u.getFailedLoginCount()).isZero();
    }

    @Test
    void manualActivationClearsThePendingActivationCode() {
        UUID id = UUID.randomUUID();
        User u = User.builder().id(id).email("ana@x.com").active(false).activationCode("CODE")
                .activationCodeExpiresAt(Instant.now().plusSeconds(60)).build();
        when(userRepository.getById(id)).thenReturn(u);

        useCase.forceActivate(id);

        assertThat(u.isActive()).isTrue();
        // Dejar el código vivo permitiría reactivar la cuenta con un enlace viejo.
        assertThat(u.getActivationCode()).isNull();
        assertThat(u.getActivationCodeExpiresAt()).isNull();
    }

    @Test
    void anAdminAccountCannotBeDeleted() {
        UUID id = UUID.randomUUID();
        when(userRepository.getById(id))
                .thenReturn(User.builder().id(id).email("admin@x.com").role(UserRole.ADMIN).build());

        assertThatThrownBy(() -> useCase.deleteUser(id)).isInstanceOf(BusinessException.class);
        verify(userRepository, never()).delete(any());
    }

    @Test
    void aNormalAccountIsSoftDeleted() {
        UUID id = UUID.randomUUID();
        when(userRepository.getById(id))
                .thenReturn(User.builder().id(id).email("ana@x.com").role(UserRole.USER).build());

        useCase.deleteUser(id);

        // Borrado SUAVE: NO se hace DELETE físico (rompería las FK de pedidos/facturas). Se anonimiza y
        // desactiva vía update, y se cierran sus sesiones.
        verify(userRepository, never()).delete(any());
        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).update(captor.capture());
        User saved = captor.getValue();
        assertThat(saved.getDeletedAt()).isNotNull();
        assertThat(saved.isActive()).isFalse();
        assertThat(saved.getEmail()).endsWith("@deleted.invalid");
        verify(jwtRevocationService).revokeAllForClient(id.toString());
    }

    @Test
    void searchingAnUnknownUserGivesNotFound() {
        UUID id = UUID.randomUUID();
        when(userRepository.getById(id)).thenReturn(null);
        when(userRepository.findByEmail("nadie@x.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.findById(id)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> useCase.findByEmail(" Nadie@X.com ")).isInstanceOf(NotFoundException.class);
    }

    /* ---------- invitaciones ---------- */

    @Test
    void anAlreadyRegisteredEmailCannotBeInvited() {
        when(userRepository.existsByEmail("ana@x.com")).thenReturn(true);

        assertThatThrownBy(() -> useCase.inviteUser(" Ana@X.com ", "USER")).isInstanceOf(ConflictException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    void aMadeUpRoleInTheInvitationIsRejected() {
        when(userRepository.existsByEmail("ana@x.com")).thenReturn(false);

        assertThatThrownBy(() -> useCase.inviteUser("ana@x.com", "SUPERJEFE")).isInstanceOf(BusinessException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    void theInvitationCreatesAnInactiveAccountAndSendsTheCode() {
        when(userRepository.existsByEmail("ana@x.com")).thenReturn(false);

        User guest = useCase.inviteUser(" Ana@X.com ", " operator ");

        assertThat(guest.getEmail()).isEqualTo("ana@x.com");
        assertThat(guest.getRole()).isEqualTo(UserRole.OPERATOR);
        assertThat(guest.isActive()).isFalse();
        assertThat(guest.getActivationCode()).isNotBlank();
        assertThat(guest.getActivationCodeExpiresAt()).isAfter(Instant.now());
        // La contraseña se siembra aleatoria: nadie (ni el admin) puede entrar con la cuenta invitada.
        assertThat(guest.getPasswordHash()).isNotBlank();
        Map<String, Object> vars = lastEmailVars();
        assertThat(vars).doesNotContainKey("ctaUrl");
        assertThat((String) vars.get("bodyHtml")).containsPattern(">\\d{6}</p>");
    }

    @Test
    void anInvitationWithoutRoleCreatesANormalUser() {
        when(userRepository.existsByEmail("ana@x.com")).thenReturn(false);

        assertThat(useCase.inviteUser("ana@x.com", "  ").getRole()).isEqualTo(UserRole.USER);
    }

    /* ---------- listado del panel ---------- */

    @Test
    void thePanelSearchLooksAtEmailNameAndCompany() {
        User byEmail = User.builder().email("ana@x.com").role(UserRole.USER).build();
        User byName = User.builder().email("b@x.com").displayName("Ana Pérez").role(UserRole.USER).build();
        User byCompany = User.builder().email("c@x.com").companyName("ANA S.L.").role(UserRole.USER).build();
        User someoneElses = User.builder().email("z@x.com").role(UserRole.USER).build();
        when(userRepository.findAll()).thenReturn(List.of(byEmail, byName, byCompany, someoneElses));

        assertThat(useCase.listUsers(null, " AnA ", null, 0, 25)).containsExactlyInAnyOrder(byEmail, byName, byCompany);
    }

    @Test
    void theCountryFilterIsCaseInsensitiveAndDiscardsThoseWithoutOne() {
        User spain = User.builder().email("a@x.com").country("es").role(UserRole.USER).build();
        User noCountry = User.builder().email("b@x.com").role(UserRole.USER).build();
        when(userRepository.findAll()).thenReturn(List.of(spain, noCountry));

        assertThat(useCase.listUsers(null, null, "ES", 0, 25)).containsExactly(spain);
    }

    @Test
    void theListGoesNewestToOldestWithUndatedOnesLast() {
        User oldOne = User.builder().email("v@x.com").role(UserRole.USER)
                .createdAt(Instant.now().minus(10, ChronoUnit.DAYS)).build();
        User newOne = User.builder().email("n@x.com").role(UserRole.USER).createdAt(Instant.now()).build();
        User noDate = User.builder().email("s@x.com").role(UserRole.USER).build();
        when(userRepository.findAll()).thenReturn(List.of(oldOne, noDate, newOne));

        assertThat(useCase.listUsers(null, null, null, 0, 25)).containsExactly(newOne, oldOne, noDate);
    }

    @Test
    void aPageBeyondTheEndReturnsEmptyInsteadOfCrashing() {
        when(userRepository.findAll()).thenReturn(List.of(User.builder().email("a@x.com").role(UserRole.USER).build()));

        assertThat(useCase.listUsers(null, null, null, 9, 25)).isEmpty();
        assertThat(useCase.countUsers(null, null, null)).isEqualTo(1);
    }

    /* ---------- acceso con Google ---------- */

    @Test
    void googleWithoutEmailCannotCreateOrIdentifyAnAccount() {
        // Sin correo, más abajo se hace normalized.split("@") para el nombre visible: era una cuenta
        // sin identidad o un NullPointerException.
        assertThatThrownBy(() -> useCase.resolveGoogleLogin(null, "Ada", "Lovelace", null))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> useCase.resolveGoogleLogin("   ", "Ada", "Lovelace", null))
                .isInstanceOf(BusinessException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    void googleWithoutNameUsesTheEmailLocalPartAsVisibleName() {
        when(userRepository.findByEmail("ada.lovelace@gmail.com")).thenReturn(Optional.empty());

        GoogleLoginOutcome outcome = useCase.resolveGoogleLogin("Ada.Lovelace@Gmail.com", null, null, null);

        assertThat(outcome.getUser().getDisplayName()).isEqualTo("ada.lovelace");
    }

    @Test
    void linkingAnAlreadyLinkedAccountDoesNotRepeatSaveOrAudit() {
        UUID id = UUID.randomUUID();
        when(userRepository.getById(id))
                .thenReturn(User.builder().id(id).email("ana@gmail.com").googleLinked(true).build());

        useCase.linkGoogleAccount(id);

        verify(userRepository, never()).save(any());
        verify(auditLogger, never()).log(eq("auth.google.link"), anyString(), anyMap());
    }

    @Test
    void updatingAUserDelegatesToTheRepository() {
        User u = User.builder().id(UUID.randomUUID()).email("ana@x.com").build();

        assertThat(useCase.updateUser(u)).isSameAs(u);
        verify(userRepository).update(u);
    }

    /* ---------- utilidades ---------- */

    private Map<String, Object> lastEmailVars() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(accountMailer).send(anyString(), anyString(), anyString(), captor.capture());
        return captor.getValue();
    }
}
