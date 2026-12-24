package com.nx036.dropshipping.identity.application;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.identity.api.dto.in.ChangePasswordDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.LoginDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.RefreshTokenDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.RegisterDtoIn;
import com.nx036.dropshipping.identity.api.dto.out.LoginDtoOut;
import com.nx036.dropshipping.identity.api.dto.out.MeDtoOut;
import com.nx036.dropshipping.identity.api.dto.out.RegisterDtoOut;
import com.nx036.dropshipping.identity.api.exception.TwoFactorInvalidException;
import com.nx036.dropshipping.identity.api.exception.TwoFactorRequiredException;
import com.nx036.dropshipping.identity.api.mapper.UserDtoMapper;
import com.nx036.dropshipping.identity.application.service.DeviceSessionService;
import com.nx036.dropshipping.identity.application.service.TotpService;
import com.nx036.dropshipping.identity.application.service.WebSessionService;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.application.usecase.impl.AuthUseCaseImpl;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.domain.enums.IdentityMessage;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.infrastructure.security.jwt.UserTokenService;
import com.nx036.dropshipping.identity.infrastructure.security.oauth.GoogleOAuth2SuccessHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link AuthUseCaseImpl}: the security-relevant behaviour of the
 * auth orchestration layer. Mocks every injected collaborator (the
 * {@link AuthenticationManager} that actually verifies credentials, the
 * {@link UserUseCase} domain port, the {@link UserTokenService} that rotates
 * refresh tokens, etc.) and focuses on email normalization, the generic 401
 * (anti-enumeration), refresh-token rotation, the pending Google account link
 * and the current-password check on change-password.
 */
@ExtendWith(MockitoExtension.class)
class AuthUseCaseImplTest {

    @Mock
    UserUseCase userUseCase;
    @Mock
    AuthenticationManager authenticationManager;
    @Mock
    UserDtoMapper mapper;
    @Mock
    DeviceSessionService deviceSessionService;
    @Mock
    com.nx036.dropshipping.identity.application.service.Reauthentication reauthentication;
    @Mock
    UserTokenService userTokenService;
    @Mock
    TotpService totpService;
    @Mock
    WebSessionService webSessionService;
    @Mock
    com.nx036.dropshipping.currency.application.service.CountryCurrencyService countryCurrencyService;

    @InjectMocks
    AuthUseCaseImpl useCase;

    private static User user(UUID id, String email) {
        return User.builder().id(id).email(email).role(UserRole.USER).active(true).passwordHash("$2a$hash").build();
    }

    private static UserTokenService.Tokens tokens() {
        return new UserTokenService.Tokens("access-jwt", "refresh-jwt", 3600L);
    }

    /* ============ register ============ */

    @Test
    @DisplayName("register: delega en UserUseCase con el raw password y devuelve userId + mensaje de activación")
    void register_delegatesAndBuildsResponse() {
        UUID id = UUID.randomUUID();
        RegisterDtoIn req = RegisterDtoIn.builder().email("User@Example.com").password("Str0ngP@ssword!")
                .displayName("Alice").language("es").build();
        User mapped = User.builder().email("User@Example.com").displayName("Alice").build();
        when(mapper.toDomain(req)).thenReturn(mapped);
        when(userUseCase.register(mapped, "Str0ngP@ssword!")).thenReturn(user(id, "user@example.com"));

        RegisterDtoOut out = useCase.register(req);

        assertThat(out.getUserId()).isEqualTo(id);
        assertThat(out.getMessage()).isEqualTo(IdentityMessage.ACCOUNT_CREATED.of("es"));
        verify(userUseCase).register(mapped, "Str0ngP@ssword!");
    }

    /* ============ login: normalización + 401 genérico ============ */

    @Test
    @DisplayName("login: normaliza el email (lowercase + trim) antes de autenticar")
    void login_normalizesEmailBeforeAuthenticating() {
        UUID id = UUID.randomUUID();
        LoginDtoIn req = LoginDtoIn.builder().email("  User@Example.COM  ").password("pw").build();
        HttpServletRequest httpRequest = mock(HttpServletRequest.class);
        HttpServletResponse httpResponse = mock(HttpServletResponse.class);

        Authentication auth = new UsernamePasswordAuthenticationToken(id.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        when(authenticationManager.authenticate(any())).thenReturn(auth);
        when(userUseCase.findById(id)).thenReturn(user(id, "user@example.com"));
        when(httpRequest.getSession(false)).thenReturn(null);
        when(userTokenService.issue(eq(id), any(), eq("USER"), anySet(), any())).thenReturn(tokens());
        when(mapper.toMeDtoOut(any(User.class), anySet())).thenReturn(MeDtoOut.builder().build());

        useCase.login(req, httpRequest, httpResponse);

        ArgumentCaptor<UsernamePasswordAuthenticationToken> captor = ArgumentCaptor
                .forClass(UsernamePasswordAuthenticationToken.class);
        verify(authenticationManager).authenticate(captor.capture());
        // El principal pasado al AuthenticationManager va normalizado.
        assertThat(captor.getValue().getName()).isEqualTo("user@example.com");
        assertThat(captor.getValue().getCredentials()).isEqualTo("pw");
    }

    @Test
    @DisplayName("login: emite el par de tokens y arma el LoginDtoOut con las authorities del Authentication")
    void login_issuesTokensAndBuildsResponse() {
        UUID id = UUID.randomUUID();
        LoginDtoIn req = LoginDtoIn.builder().email("user@example.com").password("pw").build();
        HttpServletRequest httpRequest = mock(HttpServletRequest.class);
        HttpServletResponse httpResponse = mock(HttpServletResponse.class);

        Authentication auth = new UsernamePasswordAuthenticationToken(id.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        when(authenticationManager.authenticate(any())).thenReturn(auth);
        when(userUseCase.findById(id)).thenReturn(user(id, "user@example.com"));
        when(httpRequest.getSession(false)).thenReturn(null);
        when(userTokenService.issue(eq(id), eq("user@example.com"), eq("USER"), anySet(), any())).thenReturn(tokens());
        when(mapper.toMeDtoOut(any(User.class), anySet())).thenReturn(MeDtoOut.builder().build());

        LoginDtoOut out = useCase.login(req, httpRequest, httpResponse);

        assertThat(out.getToken()).isEqualTo("access-jwt");
        assertThat(out.getRefreshToken()).isEqualTo("refresh-jwt");
        assertThat(out.getTokenType()).isEqualTo("Bearer");
        assertThat(out.getExpiresIn()).isEqualTo(3600L);
        verify(deviceSessionService).recordLogin(id, httpRequest, httpResponse);
    }

    @Test
    @DisplayName("login: usuario inexistente -> propaga BadCredentials genérico (anti-enumeración)")
    void login_unknownUser_propagatesGenericBadCredentials() {
        LoginDtoIn req = LoginDtoIn.builder().email("ghost@example.com").password("pw").build();
        HttpServletRequest httpRequest = mock(HttpServletRequest.class);
        HttpServletResponse httpResponse = mock(HttpServletResponse.class);
        // El AuthenticationManager no revela si el usuario existe: mismo BadCredentials.
        when(authenticationManager.authenticate(any())).thenThrow(new BadCredentialsException("Bad credentials"));

        assertThatThrownBy(() -> useCase.login(req, httpRequest, httpResponse))
                .isInstanceOf(BadCredentialsException.class).hasMessage("Bad credentials");

        // No se filtra estado: no se carga usuario, ni se emiten tokens, ni se registra dispositivo.
        verify(userUseCase, never()).findById(any());
        verify(userTokenService, never()).issue(any(), any(), any(), anySet(), any());
        verify(deviceSessionService, never()).recordLogin(any(), any(), any());
    }

    @Test
    @DisplayName("login: password incorrecta -> MISMA excepción y mensaje que usuario inexistente")
    void login_wrongPassword_sameGenericError() {
        LoginDtoIn req = LoginDtoIn.builder().email("real@example.com").password("wrong").build();
        HttpServletRequest httpRequest = mock(HttpServletRequest.class);
        HttpServletResponse httpResponse = mock(HttpServletResponse.class);
        when(authenticationManager.authenticate(any())).thenThrow(new BadCredentialsException("Bad credentials"));

        // Idéntico tipo y mensaje que el caso "usuario inexistente": indistinguible para el cliente.
        assertThatThrownBy(() -> useCase.login(req, httpRequest, httpResponse))
                .isInstanceOf(BadCredentialsException.class).hasMessage("Bad credentials");
        verify(userTokenService, never()).issue(any(), any(), any(), anySet(), any());
    }

    /* ============ login: segundo factor (2FA/TOTP) ============ */

    @Test
    @DisplayName("login 2FA: cuenta con 2FA y SIN otp -> TwoFactorRequired, no emite tokens ni registra sesión")
    void login_twoFactorEnabled_noOtp_challenged() {
        UUID id = UUID.randomUUID();
        LoginDtoIn req = LoginDtoIn.builder().email("user@example.com").password("pw").build();
        HttpServletRequest httpRequest = mock(HttpServletRequest.class);
        HttpServletResponse httpResponse = mock(HttpServletResponse.class);

        Authentication auth = new UsernamePasswordAuthenticationToken(id.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        when(authenticationManager.authenticate(any())).thenReturn(auth);
        when(userUseCase.findById(id)).thenReturn(user(id, "user@example.com"));
        when(totpService.isEnabled(id)).thenReturn(true);

        assertThatThrownBy(() -> useCase.login(req, httpRequest, httpResponse))
                .isInstanceOf(TwoFactorRequiredException.class);

        // La contraseña era válida pero el reto de 2FA corta el flujo ANTES de emitir tokens o registrar.
        verify(userTokenService, never()).issue(any(), any(), any(), anySet(), any());
        verify(deviceSessionService, never()).recordLogin(any(), any(), any());
    }

    @Test
    @DisplayName("login 2FA: otp TOTP válido -> emite tokens con normalidad")
    void login_twoFactorEnabled_validOtp_succeeds() {
        UUID id = UUID.randomUUID();
        LoginDtoIn req = LoginDtoIn.builder().email("user@example.com").password("pw").otp("123456").build();
        HttpServletRequest httpRequest = mock(HttpServletRequest.class);
        HttpServletResponse httpResponse = mock(HttpServletResponse.class);

        Authentication auth = new UsernamePasswordAuthenticationToken(id.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        when(authenticationManager.authenticate(any())).thenReturn(auth);
        when(userUseCase.findById(id)).thenReturn(user(id, "user@example.com"));
        when(totpService.isEnabled(id)).thenReturn(true);
        when(totpService.verifyOtp(id, "123456")).thenReturn(true);
        when(httpRequest.getSession(false)).thenReturn(null);
        when(userTokenService.issue(eq(id), any(), eq("USER"), anySet(), any())).thenReturn(tokens());
        when(mapper.toMeDtoOut(any(User.class), anySet())).thenReturn(MeDtoOut.builder().build());

        LoginDtoOut out = useCase.login(req, httpRequest, httpResponse);

        assertThat(out.getToken()).isEqualTo("access-jwt");
        verify(deviceSessionService).recordLogin(id, httpRequest, httpResponse);
    }

    @Test
    @DisplayName("login 2FA: código de recuperación válido (TOTP falla) -> emite tokens")
    void login_twoFactorEnabled_backupCode_succeeds() {
        UUID id = UUID.randomUUID();
        LoginDtoIn req = LoginDtoIn.builder().email("user@example.com").password("pw").otp("ABCDE-12345").build();
        HttpServletRequest httpRequest = mock(HttpServletRequest.class);
        HttpServletResponse httpResponse = mock(HttpServletResponse.class);

        Authentication auth = new UsernamePasswordAuthenticationToken(id.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        when(authenticationManager.authenticate(any())).thenReturn(auth);
        when(userUseCase.findById(id)).thenReturn(user(id, "user@example.com"));
        when(totpService.isEnabled(id)).thenReturn(true);
        when(totpService.verifyOtp(id, "ABCDE-12345")).thenReturn(false);
        when(totpService.consumeBackupCode(id, "ABCDE-12345")).thenReturn(true);
        when(httpRequest.getSession(false)).thenReturn(null);
        when(userTokenService.issue(eq(id), any(), eq("USER"), anySet(), any())).thenReturn(tokens());
        when(mapper.toMeDtoOut(any(User.class), anySet())).thenReturn(MeDtoOut.builder().build());

        LoginDtoOut out = useCase.login(req, httpRequest, httpResponse);

        assertThat(out.getToken()).isEqualTo("access-jwt");
    }

    @Test
    @DisplayName("login 2FA: otp inválido (TOTP y backup fallan) -> TwoFactorInvalid, no emite tokens")
    void login_twoFactorEnabled_invalidOtp_rejected() {
        UUID id = UUID.randomUUID();
        LoginDtoIn req = LoginDtoIn.builder().email("user@example.com").password("pw").otp("000000").build();
        HttpServletRequest httpRequest = mock(HttpServletRequest.class);
        HttpServletResponse httpResponse = mock(HttpServletResponse.class);

        Authentication auth = new UsernamePasswordAuthenticationToken(id.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        when(authenticationManager.authenticate(any())).thenReturn(auth);
        when(userUseCase.findById(id)).thenReturn(user(id, "user@example.com"));
        when(totpService.isEnabled(id)).thenReturn(true);
        when(totpService.verifyOtp(id, "000000")).thenReturn(false);
        when(totpService.consumeBackupCode(id, "000000")).thenReturn(false);

        assertThatThrownBy(() -> useCase.login(req, httpRequest, httpResponse))
                .isInstanceOf(TwoFactorInvalidException.class);
        verify(userTokenService, never()).issue(any(), any(), any(), anySet(), any());
    }

    /* ============ login: enlace de cuenta Google pendiente ============ */

    @Test
    @DisplayName("login: completa el enlace Google pendiente si el email de sesión coincide")
    void login_completesPendingGoogleLink_whenEmailMatches() {
        UUID id = UUID.randomUUID();
        LoginDtoIn req = LoginDtoIn.builder().email("me@example.com").password("pw").build();
        HttpServletRequest httpRequest = mock(HttpServletRequest.class);
        HttpServletResponse httpResponse = mock(HttpServletResponse.class);
        HttpSession session = mock(HttpSession.class);

        Authentication auth = new UsernamePasswordAuthenticationToken(id.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        when(authenticationManager.authenticate(any())).thenReturn(auth);
        when(userUseCase.findById(id)).thenReturn(user(id, "me@example.com"));
        when(httpRequest.getSession(false)).thenReturn(session);
        when(session.getAttribute(GoogleOAuth2SuccessHandler.PENDING_GOOGLE_LINK_EMAIL)).thenReturn("ME@example.com"); // case-insensitive match
        when(userTokenService.issue(eq(id), any(), any(), anySet(), any())).thenReturn(tokens());
        when(mapper.toMeDtoOut(any(User.class), anySet())).thenReturn(MeDtoOut.builder().build());

        useCase.login(req, httpRequest, httpResponse);

        verify(userUseCase).linkGoogleAccount(id);
        verify(session).removeAttribute(GoogleOAuth2SuccessHandler.PENDING_GOOGLE_LINK_EMAIL);
    }

    @Test
    @DisplayName("login: NO enlaza Google si el email de sesión es de otra cuenta (sesión reutilizada)")
    void login_doesNotLinkGoogle_whenEmailMismatch() {
        UUID id = UUID.randomUUID();
        LoginDtoIn req = LoginDtoIn.builder().email("me@example.com").password("pw").build();
        HttpServletRequest httpRequest = mock(HttpServletRequest.class);
        HttpServletResponse httpResponse = mock(HttpServletResponse.class);
        HttpSession session = mock(HttpSession.class);

        Authentication auth = new UsernamePasswordAuthenticationToken(id.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        when(authenticationManager.authenticate(any())).thenReturn(auth);
        when(userUseCase.findById(id)).thenReturn(user(id, "me@example.com"));
        when(httpRequest.getSession(false)).thenReturn(session);
        when(session.getAttribute(GoogleOAuth2SuccessHandler.PENDING_GOOGLE_LINK_EMAIL))
                .thenReturn("someone-else@example.com");
        when(userTokenService.issue(eq(id), any(), any(), anySet(), any())).thenReturn(tokens());
        when(mapper.toMeDtoOut(any(User.class), anySet())).thenReturn(MeDtoOut.builder().build());

        useCase.login(req, httpRequest, httpResponse);

        verify(userUseCase, never()).linkGoogleAccount(any());
        verify(session, never()).removeAttribute(any());
    }

    /* ============ refresh: rotación del refresh token ============ */

    @Test
    @DisplayName("refresh: valida+rota el refresh token vía UserTokenService y emite un nuevo par")
    void refresh_validatesAndRotatesThenIssues() {
        UUID id = UUID.randomUUID();
        RefreshTokenDtoIn req = new RefreshTokenDtoIn("the-refresh-jwt");
        when(userTokenService.validateAndRotate("the-refresh-jwt"))
                .thenReturn(new UserTokenService.Refresh(id, UUID.randomUUID()));
        when(userUseCase.findById(id)).thenReturn(user(id, "user@example.com"));
        when(userTokenService.issue(eq(id), eq("user@example.com"), eq("USER"), anySet(), any())).thenReturn(tokens());
        when(mapper.toMeDtoOut(any(User.class), anySet())).thenReturn(MeDtoOut.builder().build());

        LoginDtoOut out = useCase.refresh(req, mock(HttpServletRequest.class), mock(HttpServletResponse.class));

        assertThat(out.getRefreshToken()).isEqualTo("refresh-jwt");
        verify(userTokenService).validateAndRotate("the-refresh-jwt");
    }

    @Test
    @DisplayName("refresh: token inválido/reusado -> BadCredentials, sin emitir tokens nuevos")
    void refresh_invalidToken_rejectedNoIssue() {
        RefreshTokenDtoIn req = new RefreshTokenDtoIn("stolen");
        when(userTokenService.validateAndRotate("stolen"))
                .thenThrow(new BadCredentialsException("Refresh token reuse detected"));

        assertThatThrownBy(() -> useCase.refresh(req, mock(HttpServletRequest.class), mock(HttpServletResponse.class)))
                .isInstanceOf(BadCredentialsException.class);
        verify(userUseCase, never()).findById(any());
        verify(userTokenService, never()).issue(any(), any(), any(), anySet(), any());
    }

    /**
     * Renovar el token vuelve a preguntar por el estado de la cuenta.
     *
     * <p>Sin esto, expulsar a alguien no lo expulsa: su token de acceso sigue sirviendo hasta que caduca
     * y, cuando caduca, canjea el de refresco en {@code /api/auth/refresh} —que es público— y recibe un
     * par nuevo con otro refresco de catorce días. La cadena se renueva indefinidamente, así que ni
     * bloquear ni desactivar la cuenta cierran nunca la sesión. {@code validateAndRotate} comprueba la
     * firma, el tipo, la revocación y el reuso del identificador; lo que NO mira es si la cuenta sigue
     * viva, y {@code findById} solo falla si la fila no existe.
     */
    @Test
    @DisplayName("refresh: una cuenta desactivada no renueva la sesión")
    void refresh_deactivatedAccount_doesNotRenew() {
        UUID id = UUID.randomUUID();
        RefreshTokenDtoIn req = new RefreshTokenDtoIn("the-refresh-jwt");
        when(userTokenService.validateAndRotate("the-refresh-jwt"))
                .thenReturn(new UserTokenService.Refresh(id, UUID.randomUUID()));
        User deactivated = user(id, "user@example.com");
        deactivated.setActive(false);
        when(userUseCase.findById(id)).thenReturn(deactivated);

        assertThatThrownBy(() -> useCase.refresh(req, mock(HttpServletRequest.class), mock(HttpServletResponse.class)))
                .isInstanceOf(BadCredentialsException.class);

        verify(userTokenService, never()).issue(any(), any(), any(), anySet(), any());
    }

    @Test
    @DisplayName("refresh: una cuenta bloqueada no renueva la sesión mientras dure el bloqueo")
    void refresh_lockedAccount_doesNotRenew() {
        UUID id = UUID.randomUUID();
        RefreshTokenDtoIn req = new RefreshTokenDtoIn("the-refresh-jwt");
        when(userTokenService.validateAndRotate("the-refresh-jwt"))
                .thenReturn(new UserTokenService.Refresh(id, UUID.randomUUID()));
        User lockedUser = user(id, "user@example.com");
        lockedUser.setLockedUntil(java.time.Instant.now().plusSeconds(900));
        when(userUseCase.findById(id)).thenReturn(lockedUser);

        assertThatThrownBy(() -> useCase.refresh(req, mock(HttpServletRequest.class), mock(HttpServletResponse.class)))
                .isInstanceOf(BadCredentialsException.class);

        verify(userTokenService, never()).issue(any(), any(), any(), anySet(), any());
    }

    /**
     * La contrapartida: un bloqueo YA VENCIDO no puede dejar a nadie fuera. Es la misma regla que aplica
     * el login ({@code DropshippingUserDetailsService}): bloqueado es {@code lockedUntil} en el futuro.
     */
    @Test
    @DisplayName("refresh: un bloqueo vencido ya no impide renovar")
    void refresh_expiredLockout_renewsNormally() {
        UUID id = UUID.randomUUID();
        RefreshTokenDtoIn req = new RefreshTokenDtoIn("the-refresh-jwt");
        when(userTokenService.validateAndRotate("the-refresh-jwt"))
                .thenReturn(new UserTokenService.Refresh(id, UUID.randomUUID()));
        User alreadyFree = user(id, "user@example.com");
        alreadyFree.setLockedUntil(java.time.Instant.now().minusSeconds(60));
        when(userUseCase.findById(id)).thenReturn(alreadyFree);
        when(userTokenService.issue(eq(id), eq("user@example.com"), eq("USER"), anySet(), any())).thenReturn(tokens());
        when(mapper.toMeDtoOut(any(User.class), anySet())).thenReturn(MeDtoOut.builder().build());

        assertThat(
                useCase.refresh(req, mock(HttpServletRequest.class), mock(HttpServletResponse.class)).getRefreshToken())
                .isEqualTo("refresh-jwt");
    }

    /* ============ logout ============ */

    @Test
    @DisplayName("logout: revoca todos los tokens del sujeto")
    void logout_revokesAll() {
        Authentication auth = new UsernamePasswordAuthenticationToken("sub-123", null, List.of());

        useCase.logout(auth);

        verify(userTokenService).revokeAll("sub-123");
    }

    @Test
    @DisplayName("logout: con el dispositivo en el testigo se cierra solo ese, no los demás")
    void logout_closesOnlyThisDevice() {
        UUID user = UUID.randomUUID();
        UUID device = UUID.randomUUID();
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "RS256").subject(user.toString())
                .claim(UserTokenService.DEVICE, device.toString()).build();

        useCase.logout(new JwtAuthenticationToken(jwt));

        verify(deviceSessionService).revoke(user, device);
        // Revocarlo todo era lo que echaba del teléfono a quien salía en el ordenador.
        verify(userTokenService, never()).revokeAll(any());
    }

    @Test
    @DisplayName("refresh: el dispositivo que su dueño cerró no renueva, aunque su testigo sea impecable")
    void refresh_closedDevice_doesNotRenew() {
        UUID id = UUID.randomUUID();
        UUID device = UUID.randomUUID();
        when(userTokenService.validateAndRotate("the-refresh-jwt"))
                .thenReturn(new UserTokenService.Refresh(id, device));
        when(userUseCase.findById(id)).thenReturn(user(id, "user@example.com"));
        when(deviceSessionService.isClosed(device)).thenReturn(true);
        RefreshTokenDtoIn req = new RefreshTokenDtoIn("the-refresh-jwt");
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse reply = mock(HttpServletResponse.class);

        assertThatThrownBy(() -> useCase.refresh(req, request, reply)).isInstanceOf(BadCredentialsException.class);
        verify(userTokenService, never()).issue(any(), any(), any(), anySet(), any());
    }

    @Test
    @DisplayName("logout: Authentication nulo -> no-op (no revoca)")
    void logout_nullAuth_noOp() {
        useCase.logout(null);
        verify(userTokenService, never()).revokeAll(any());
    }

    /* ============ changePassword: verifica la password antigua ============ */

    @Test
    @DisplayName("changePassword: cambia la contraseña tras verificar la actual")
    void changePassword_verifiesCurrentThenChanges() {
        UUID id = UUID.randomUUID();
        Authentication auth = new UsernamePasswordAuthenticationToken(id.toString(), null, List.of());
        User user = user(id, "user@example.com");
        ChangePasswordDtoIn req = ChangePasswordDtoIn.builder().currentPassword("oldPw")
                .newPassword("Str0ngN3wP@ssw0rd!").build();
        when(userUseCase.findById(id)).thenReturn(user);
        useCase.changePassword(auth, req);

        verify(reauthentication).requirePassword(id, "oldPw");
        verify(userUseCase).changePassword(user, "Str0ngN3wP@ssw0rd!");
    }

    @Test
    @DisplayName("changePassword: password actual incorrecta -> BusinessException, sin cambiar")
    void changePassword_wrongCurrent_rejected() {
        UUID id = UUID.randomUUID();
        Authentication auth = new UsernamePasswordAuthenticationToken(id.toString(), null, List.of());
        ChangePasswordDtoIn req = ChangePasswordDtoIn.builder().currentPassword("wrong")
                .newPassword("Str0ngN3wP@ssw0rd!").build();
        BusinessException badOne = new BusinessException(ErrorCode.INVALID_PASSWORD);
        doThrow(badOne).when(reauthentication).requirePassword(id, "wrong");

        assertThatThrownBy(() -> useCase.changePassword(auth, req)).isSameAs(badOne);
        verify(userUseCase, never()).changePassword(any(), any());
    }

    @Test
    @DisplayName("changePassword: sin autenticación -> BusinessException antes de tocar el repositorio")
    void changePassword_notAuthenticated_rejected() {
        ChangePasswordDtoIn req = ChangePasswordDtoIn.builder().currentPassword("x").newPassword("y").build();

        assertThatThrownBy(() -> useCase.changePassword(null, req)).isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("text", IdentityErrorCode.NOT_AUTHENTICATED);
        verify(userUseCase, never()).findById(any());
    }
}
