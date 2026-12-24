package com.nx036.dropshipping.identity.application;

import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.infrastructure.security.CdnGeolocation;
import com.nx036.dropshipping.currency.application.service.CountryCurrencyService;
import com.nx036.dropshipping.identity.api.dto.in.GoogleIdTokenDtoIn;
import com.nx036.dropshipping.identity.api.dto.out.LoginDtoOut;
import com.nx036.dropshipping.identity.api.exception.GoogleSignInRejectedException;
import com.nx036.dropshipping.identity.api.mapper.UserDtoMapper;
import com.nx036.dropshipping.identity.application.service.DeviceSessionService;
import com.nx036.dropshipping.identity.application.service.TotpService;
import com.nx036.dropshipping.identity.application.usecase.GoogleLoginOutcome;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.application.usecase.impl.AuthUseCaseImpl;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.infrastructure.security.jwt.UserTokenService;
import com.nx036.dropshipping.identity.infrastructure.security.oauth.GoogleIdTokenVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@code POST /api/auth/google/id-token}: el acceso con Google de la app, sin página web de por medio. */
@ExtendWith(MockitoExtension.class)
class GoogleSignInFromAppTest {

    @Mock
    UserUseCase userUseCase;
    @Mock
    AuthenticationManager authenticationManager;
    @Mock
    PasswordEncoder passwordEncoder;
    @Mock
    UserDtoMapper mapper;
    @Mock
    DeviceSessionService deviceSessionService;
    @Mock
    UserTokenService userTokenService;
    @Mock
    TotpService totpService;
    @Mock
    CountryCurrencyService countryCurrencyService;
    @Mock
    GoogleIdTokenVerifier googleIdTokenVerifier;
    @Mock
    CdnGeolocation cdn;

    @InjectMocks
    AuthUseCaseImpl useCase;

    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final GoogleIdTokenDtoIn httpRequest = new GoogleIdTokenDtoIn("id-token", "testigo");
    private final User user = User.builder().id(UUID.randomUUID()).email("ana@example.com").role(UserRole.USER)
            .active(true).build();

    @BeforeEach
    void googleIdentity() {
        when(googleIdTokenVerifier.verifica("id-token", "testigo"))
                .thenReturn(new GoogleIdTokenVerifier.GoogleIdentity("ana@example.com", "Ana", "López"));
        when(cdn.trustedCountry(request)).thenReturn("ES");
    }

    private void resolvesTo(GoogleLoginOutcome outcome) {
        when(userUseCase.resolveGoogleLogin("ana@example.com", "Ana", "López", "ES")).thenReturn(outcome);
    }

    private void rechaza(ErrorCode reason) {
        assertThatThrownBy(() -> useCase.loginWithGoogle(httpRequest, request, response))
                .isInstanceOf(GoogleSignInRejectedException.class)
                .satisfies(e -> assertThat(((GoogleSignInRejectedException) e).getCodigo()).isEqualTo(reason));
        verify(userTokenService, never()).issue(any(), anyString(), anyString(), any(), any());
        verify(deviceSessionService, never()).recordLogin(any(), any(), any());
    }

    @Test
    void a_verified_identity_gets_token_pair_and_registered_session() {
        resolvesTo(new GoogleLoginOutcome(user, false, user.getEmail()));
        when(userTokenService.issue(any(), anyString(), anyString(), any(), any()))
                .thenReturn(new UserTokenService.Tokens("access", "refresh", 900L));

        LoginDtoOut login = useCase.loginWithGoogle(httpRequest, request, response);

        assertThat(login.getToken()).isEqualTo("access");
        assertThat(login.getRefreshToken()).isEqualTo("refresh");
        assertThat(login.getTokenType()).isEqualTo("Bearer");
        // Sin esto, quien entra por Google no aparecía en «Sesiones activas» ni recibía el aviso de acceso.
        verify(deviceSessionService).recordLogin(user.getId(), request, response);
        verify(userUseCase).recordSuccessfulLogin("ana@example.com");
        verify(userUseCase).notifyLoginDetected("ana@example.com");
    }

    @Test
    void if_login_notice_fails_login_still_succeeds() {
        resolvesTo(new GoogleLoginOutcome(user, false, user.getEmail()));
        when(userTokenService.issue(any(), anyString(), anyString(), any(), any()))
                .thenReturn(new UserTokenService.Tokens("access", "refresh", 900L));
        doThrow(new IllegalStateException("smtp caído")).when(userUseCase).notifyLoginDetected("ana@example.com");

        assertThat(useCase.loginWithGoogle(httpRequest, request, response).getToken()).isEqualTo("access");
    }

    @Test
    void an_email_with_unlinked_password_account_says_so() {
        resolvesTo(new GoogleLoginOutcome(null, true, "ana@example.com"));
        rechaza(ErrorCode.SOCIAL_LINK_REQUIRED);
    }

    @Test
    void a_deactivated_account_cannot_sign_in() {
        user.setActive(false);
        resolvesTo(new GoogleLoginOutcome(user, false, user.getEmail()));
        rechaza(ErrorCode.SOCIAL_ACCOUNT_DISABLED);
    }

    @Test
    void with_second_factor_google_login_is_denied() {
        resolvesTo(new GoogleLoginOutcome(user, false, user.getEmail()));
        when(totpService.isEnabled(user.getId())).thenReturn(true);
        rechaza(ErrorCode.SOCIAL_MFA_REQUIRED);
    }
}
