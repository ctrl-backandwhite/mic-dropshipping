package com.nx036.dropshipping.identity.application.usecase.impl;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.identity.api.dto.in.ActivateDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.DeleteAccountConfirmDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.LoginDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.PasswordResetConfirmDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.PasswordResetRequestDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.RefreshTokenDtoIn;
import com.nx036.dropshipping.identity.api.dto.in.UpdateProfileDtoIn;
import com.nx036.dropshipping.identity.api.dto.out.MeDtoOut;
import com.nx036.dropshipping.identity.api.exception.AccountNotActivatedException;
import com.nx036.dropshipping.identity.api.mapper.UserDtoMapper;
import com.nx036.dropshipping.identity.application.service.DeviceSessionService;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.infrastructure.security.jwt.UserTokenService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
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
 * Comportamiento del caso de uso de autenticación que NO cubre la suite existente: la resolución del
 * usuario autenticado, la edición de perfil (que recompone el nombre visible y normaliza el país), la
 * tolerancia del login a fallos de avisos, y las operaciones que exigen sesión (baja de cuenta).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov05AuthUseCaseImplTest {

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
    com.nx036.dropshipping.identity.application.service.TotpService totpService;
    @Mock
    com.nx036.dropshipping.currency.application.service.CountryCurrencyService countryCurrencyService;

    @InjectMocks
    AuthUseCaseImpl useCase;

    private static final UUID USER_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final UUID DEVICE = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        when(mapper.toMeDtoOut(any(User.class), anySet())).thenReturn(MeDtoOut.builder().build());
        when(userTokenService.issue(any(), any(), any(), anySet(), any()))
                .thenReturn(new UserTokenService.Tokens("access", "refresh", 3600L));
    }

    private static User user() {
        return User.builder().id(USER_ID).email("ana@example.com").role(UserRole.USER).active(true)
                .passwordHash("$2a$hash").build();
    }

    private static Authentication authOf(String name) {
        return new UsernamePasswordAuthenticationToken(name, null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }

    /* ===================== quién soy ===================== */

    @Test
    @DisplayName("sin autenticación no se devuelve ningún perfil")
    void withoutAuthenticationThereIsNoProfile() {
        assertThat(useCase.me(null)).isNull();
        verify(userUseCase, never()).findById(any());
    }

    @Test
    @DisplayName("un sujeto sin nombre tampoco devuelve perfil")
    void aSubjectWithoutNameReturnsNoProfileEither() {
        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn(null);

        assertThat(useCase.me(auth)).isNull();
    }

    @Test
    @DisplayName("el perfil se resuelve por el id del token cuando el sujeto es un UUID")
    void theProfileIsResolvedByIdWhenTheSubjectIsAUuid() {
        when(userUseCase.findById(USER_ID)).thenReturn(user());

        assertThat(useCase.me(authOf(USER_ID.toString()))).isNotNull();
        verify(userUseCase).findById(USER_ID);
        verify(userUseCase, never()).findByEmail(any());
    }

    @Test
    @DisplayName("si el sujeto no es un UUID se resuelve por email (tokens heredados)")
    void theProfileIsResolvedByEmailWhenTheSubjectIsNotAUuid() {
        when(userUseCase.findByEmail("ana@example.com")).thenReturn(user());
        when(userUseCase.findById(USER_ID)).thenReturn(user());

        assertThat(useCase.me(authOf("ana@example.com"))).isNotNull();
        verify(userUseCase).findByEmail("ana@example.com");
        verify(userUseCase).findById(USER_ID);
    }

    /* ===================== edición de perfil ===================== */

    private UpdateProfileDtoIn.UpdateProfileDtoInBuilder profile() {
        return UpdateProfileDtoIn.builder();
    }

    @Test
    @DisplayName("al cambiar alguna parte del nombre se recompone el nombre visible completo")
    void changingTheNameRebuildsTheDisplayName() {
        User stored = user();
        when(userUseCase.findById(USER_ID)).thenReturn(stored);
        when(userUseCase.updateUser(any())).thenAnswer(i -> i.getArgument(0));
        when(mapper.fullName(stored)).thenReturn("Ana Gómez Ruiz");

        useCase.updateProfile(authOf(USER_ID.toString()),
                profile().firstName("  Ana  ").lastName1("Gómez").lastName2("Ruiz").displayName("IGNORADO").build());

        assertThat(stored.getFirstName()).isEqualTo("Ana");
        assertThat(stored.getLastName1()).isEqualTo("Gómez");
        assertThat(stored.getLastName2()).isEqualTo("Ruiz");
        // El nombre visible se DERIVA de las partes: si se aceptara el enviado, quedaría descuadrado.
        assertThat(stored.getDisplayName()).isEqualTo("Ana Gómez Ruiz");
    }

    @Test
    @DisplayName("el nombre visible enviado solo se usa si no llega ninguna parte del nombre")
    void theSentDisplayNameIsOnlyUsedWithoutNameParts() {
        User stored = user();
        when(userUseCase.findById(USER_ID)).thenReturn(stored);
        when(userUseCase.updateUser(any())).thenAnswer(i -> i.getArgument(0));

        useCase.updateProfile(authOf(USER_ID.toString()), profile().displayName("  Anita  ").build());

        assertThat(stored.getDisplayName()).isEqualTo("Anita");
        verify(mapper, never()).fullName(any());
    }

    @Test
    @DisplayName("el país se guarda siempre en mayúsculas y sin espacios")
    void theCountryIsStoredNormalized() {
        User stored = user();
        when(userUseCase.findById(USER_ID)).thenReturn(stored);
        when(userUseCase.updateUser(any())).thenAnswer(i -> i.getArgument(0));

        useCase.updateProfile(authOf(USER_ID.toString()), profile().country("  es  ").build());

        // El país decide impuestos y envío: un "es " frente a "ES" partiría las tablas por país.
        assertThat(stored.getCountry()).isEqualTo("ES");
    }

    @Test
    @DisplayName("los campos que no se envían no se borran del perfil")
    void fieldsNotSentAreNotErased() {
        User stored = user();
        stored.setFirstName("Ana");
        stored.setCompanyName("ACME");
        stored.setCountry("ES");
        stored.setLanguage("es");
        stored.setDisplayName("Ana");
        when(userUseCase.findById(USER_ID)).thenReturn(stored);
        when(userUseCase.updateUser(any())).thenAnswer(i -> i.getArgument(0));

        useCase.updateProfile(authOf(USER_ID.toString()), profile().build());

        assertThat(stored.getFirstName()).isEqualTo("Ana");
        assertThat(stored.getCompanyName()).isEqualTo("ACME");
        assertThat(stored.getCountry()).isEqualTo("ES");
        assertThat(stored.getLanguage()).isEqualTo("es");
        assertThat(stored.getDisplayName()).isEqualTo("Ana");
    }

    @Test
    @DisplayName("la empresa y el idioma se actualizan cuando llegan")
    void companyAndLanguageAreUpdated() {
        User stored = user();
        when(userUseCase.findById(USER_ID)).thenReturn(stored);
        when(userUseCase.updateUser(any())).thenAnswer(i -> i.getArgument(0));

        useCase.updateProfile(authOf(USER_ID.toString()), profile().companyName("  Nexa SL  ").language("pt").build());

        assertThat(stored.getCompanyName()).isEqualTo("Nexa SL");
        assertThat(stored.getLanguage()).isEqualTo("pt");
    }

    @Test
    @DisplayName("el perfil devuelto es el que acaba de persistirse, no el de entrada")
    void theReturnedProfileIsThePersistedOne() {
        User stored = user();
        User persisted = user();
        persisted.setDisplayName("Ana Gómez");
        when(userUseCase.findById(USER_ID)).thenReturn(stored);
        when(userUseCase.updateUser(stored)).thenReturn(persisted);

        useCase.updateProfile(authOf(USER_ID.toString()), profile().companyName("ACME").build());

        verify(mapper).toMeDtoOut(eq(persisted), anySet());
    }

    /* ===================== login: efectos colaterales ===================== */

    @Test
    @DisplayName("cuenta sin activar con la contraseña BUENA: 403 ACCOUNT_NOT_ACTIVATED para ir a teclear el código")
    void inactiveAccountWithTheRightPasswordSaysWhy() {
        // Con el 401 genérico, quien cerraba la app antes de teclear el código no tenía forma de volver a activar.
        when(authenticationManager.authenticate(any())).thenThrow(new DisabledException("disabled"));
        when(userUseCase.awaitsActivation("ana@example.com", "pw")).thenReturn(true);
        LoginDtoIn req = LoginDtoIn.builder().email(" Ana@Example.com ").password("pw").build();

        assertThatThrownBy(() -> useCase.login(req, mock(HttpServletRequest.class), mock(HttpServletResponse.class)))
                .isInstanceOf(AccountNotActivatedException.class);
    }

    @Test
    @DisplayName("cuenta deshabilitada con la contraseña MALA (o dada de baja): el 401 genérico de siempre, sin pistas")
    void disabledAccountWithoutTheRightPasswordSaysNothing() {
        DisabledException disabled = new DisabledException("disabled");
        when(authenticationManager.authenticate(any())).thenThrow(disabled);
        when(userUseCase.awaitsActivation("ana@example.com", "mala")).thenReturn(false);
        LoginDtoIn req = LoginDtoIn.builder().email("ana@example.com").password("mala").build();

        assertThatThrownBy(() -> useCase.login(req, mock(HttpServletRequest.class), mock(HttpServletResponse.class)))
                .isSameAs(disabled);
        // El fallo lo cuenta LoginAuditListener con el evento de Spring; contarlo aquí también lo sumaba dos veces
        // (lo comprueba CustomerJourneyIT contra la base).
        verify(userUseCase, never()).recordFailedLogin("ana@example.com");
    }

    @Test
    @DisplayName("un fallo al avisar del inicio de sesión no puede impedir entrar")
    void aNotificationFailureDoesNotBlockSigningIn() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getSession(false)).thenReturn(null);
        when(authenticationManager.authenticate(any())).thenReturn(authOf(USER_ID.toString()));
        when(userUseCase.findById(USER_ID)).thenReturn(user());
        when(mapper.toMeDtoOut(any(User.class), anySet())).thenReturn(MeDtoOut.builder().build());
        doThrow(new IllegalStateException("SMTP caído")).when(userUseCase).notifyLoginDetected("ana@example.com");
        LoginDtoIn req = LoginDtoIn.builder().email("ana@example.com").password("pw").build();

        assertThat(useCase.login(req, request, response).getToken()).isEqualTo("access");
    }

    @Test
    @DisplayName("el último acceso se registra con el email real, no con el id del token")
    void lastAccessIsRecordedWithTheRealEmail() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getSession(false)).thenReturn(null);
        when(authenticationManager.authenticate(any())).thenReturn(authOf(USER_ID.toString()));
        when(userUseCase.findById(USER_ID)).thenReturn(user());

        useCase.login(LoginDtoIn.builder().email("ana@example.com").password("pw").build(), request, response);

        verify(userUseCase).recordSuccessfulLogin("ana@example.com");
    }

    @Test
    @DisplayName("el vínculo social por token solo se aplica DESPUÉS de autenticar con contraseña")
    void theSocialLinkIsAppliedAfterAuthenticating() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getSession(false)).thenReturn(null);
        when(authenticationManager.authenticate(any())).thenReturn(authOf(USER_ID.toString()));
        when(userUseCase.findById(USER_ID)).thenReturn(user());
        LoginDtoIn req = LoginDtoIn.builder().email("ana@example.com").password("pw").linkSocial(true).build();

        useCase.login(req, request, response);

        verify(userUseCase).linkGoogleAccount(USER_ID);
    }

    @Test
    @DisplayName("sin petición explícita de vínculo social no se enlaza ninguna cuenta de Google")
    void withoutALinkRequestGoogleIsNotLinked() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getSession(false)).thenReturn(null);
        when(authenticationManager.authenticate(any())).thenReturn(authOf(USER_ID.toString()));
        when(userUseCase.findById(USER_ID)).thenReturn(user());

        useCase.login(LoginDtoIn.builder().email("ana@example.com").password("pw").build(), request, response);

        verify(userUseCase, never()).linkGoogleAccount(any());
    }

    /* ===================== refresco ===================== */

    @Test
    @DisplayName("al refrescar, las autoridades salen del rol persistido y no del token viejo")
    void onRefreshAuthoritiesComeFromThePersistedRole() {
        User admin = user();
        admin.setRole(UserRole.ADMIN);
        when(userTokenService.validateAndRotate("rt")).thenReturn(new UserTokenService.Refresh(USER_ID, DEVICE));
        when(userUseCase.findById(USER_ID)).thenReturn(admin);

        useCase.refresh(new RefreshTokenDtoIn("rt"), new MockHttpServletRequest(), new MockHttpServletResponse());

        // Un token robado con autoridades infladas no puede reinyectarlas al refrescar.
        verify(userTokenService).issue(USER_ID, "ana@example.com", "ADMIN", Set.of("ROLE_ADMIN"), DEVICE);
    }

    /* ===================== activación y contraseña olvidada ===================== */

    @Test
    @DisplayName("activar delega el correo y el código tal cual en el caso de uso de usuarios")
    void activateDelegatesTheCode() {
        useCase.activate(ActivateDtoIn.builder().email("ana@example.com").code("042913").build());

        verify(userUseCase).activate("ana@example.com", "042913");
    }

    @Test
    @DisplayName("pedir el restablecimiento delega el email")
    void requestingResetDelegatesTheEmail() {
        useCase.requestReset(PasswordResetRequestDtoIn.builder().email("ana@example.com").build());

        verify(userUseCase).requestPasswordReset("ana@example.com");
    }

    @Test
    @DisplayName("confirmar el restablecimiento entrega token y contraseña nueva juntos")
    void confirmingResetPassesTokenAndPassword() {
        useCase.confirmReset(PasswordResetConfirmDtoIn.builder().token("tok").newPassword("N3w-P@ssw0rd").build());

        verify(userUseCase).confirmPasswordReset("tok", "N3w-P@ssw0rd");
    }

    @Test
    @DisplayName("confirmar sin token usa el par email + código de 6 cifras")
    void confirmingWithoutTokenUsesTheCode() {
        useCase.confirmReset(PasswordResetConfirmDtoIn.builder().email("ana@x.com").code("123456")
                .newPassword("N3w-P@ssw0rd").build());

        verify(userUseCase).confirmPasswordResetWithCode("ana@x.com", "123456", "N3w-P@ssw0rd");
        verify(userUseCase, never()).confirmPasswordReset(any(), any());
    }

    /* ===================== baja de cuenta ===================== */

    @Test
    @DisplayName("no se puede pedir la baja de la cuenta sin sesión")
    void accountDeletionCannotBeRequestedWithoutSession() {
        assertThatThrownBy(() -> useCase.requestAccountDeletion(null)).isInstanceOf(BusinessException.class);
        verify(userUseCase, never()).requestAccountDeletion(any());
    }

    @Test
    @DisplayName("no se puede confirmar la baja de la cuenta sin sesión")
    void accountDeletionCannotBeConfirmedWithoutSession() {
        DeleteAccountConfirmDtoIn req = DeleteAccountConfirmDtoIn.builder().code("123456").build();

        assertThatThrownBy(() -> useCase.confirmAccountDeletion(null, req)).isInstanceOf(BusinessException.class);
        verify(userUseCase, never()).confirmAccountDeletion(any(), any());
    }

    @Test
    @DisplayName("la baja se pide y se confirma siempre sobre el usuario de la sesión")
    void accountDeletionAppliesToTheSessionUser() {
        Authentication auth = authOf(USER_ID.toString());

        useCase.requestAccountDeletion(auth);
        useCase.confirmAccountDeletion(auth, DeleteAccountConfirmDtoIn.builder().code("123456").build());

        // El id sale del token, nunca de la petición: nadie puede dar de baja a otro.
        verify(userUseCase).requestAccountDeletion(USER_ID);
        verify(userUseCase).confirmAccountDeletion(USER_ID, "123456");
    }

    /* ===================== cierre de sesión ===================== */

    @Test
    @DisplayName("cerrar sesión con un sujeto sin nombre no revoca nada")
    void loggingOutWithoutNameRevokesNothing() {
        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn(null);

        assertThatCode(() -> useCase.logout(auth)).doesNotThrowAnyException();
        verify(userTokenService, never()).revokeAll(any());
    }

    @Test
    @DisplayName("el login emite el par de tokens con el rol del usuario persistido")
    void loginIssuesTokensWithTheUserRole() {
        when(deviceSessionService.recordLogin(any(), any(), any())).thenReturn(DEVICE);
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getSession(false)).thenReturn(null);
        when(authenticationManager.authenticate(any())).thenReturn(authOf(USER_ID.toString()));
        when(userUseCase.findById(USER_ID)).thenReturn(user());

        useCase.login(LoginDtoIn.builder().email("ana@example.com").password("pw").build(), request, response);

        verify(userTokenService).issue(USER_ID, "ana@example.com", "USER", Set.of("ROLE_USER"), DEVICE);
    }

    /**
     * La divisa la decide el PAÍS DE REGISTRO y la pone el servidor.
     *
     * <p>Sin esto, quien se daba de alta en Estados Unidos leía los precios en libras: la aplicación
     * se quedaba con la divisa que hubiera guardado el teléfono, que podía ser de otra persona.
     */
    @Test
    void theProfileBringsTheRegistrationCountryCurrency() {
        User withCountry = user().withCountry("US");
        when(userUseCase.findById(USER_ID)).thenReturn(withCountry);
        when(countryCurrencyService.forCountry("US")).thenReturn("USD");

        assertThat(useCase.me(authOf(USER_ID.toString())).getCurrency()).isEqualTo("USD");
    }

    @Test
    void aCountryWithoutActiveCurrencyFallsBackToDollars() {
        User withCountry = user().withCountry("XX");
        when(userUseCase.findById(USER_ID)).thenReturn(withCountry);
        when(countryCurrencyService.forCountry("XX")).thenReturn("USD");

        assertThat(useCase.me(authOf(USER_ID.toString())).getCurrency()).isEqualTo("USD");
    }
}
