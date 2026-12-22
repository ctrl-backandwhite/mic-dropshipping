package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.dto.in.GoogleIdTokenDtoIn;
import com.nexaplatform.dropshipping.api.dto.out.LoginDtoOut;
import com.nexaplatform.dropshipping.api.exception.AccesoConGoogleRechazadoException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.api.mapper.UserDtoMapper;
import com.nexaplatform.dropshipping.application.service.CountryCurrencyService;
import com.nexaplatform.dropshipping.application.service.DeviceSessionService;
import com.nexaplatform.dropshipping.application.service.TotpService;
import com.nexaplatform.dropshipping.application.usecase.GoogleLoginOutcome;
import com.nexaplatform.dropshipping.application.usecase.UserUseCase;
import com.nexaplatform.dropshipping.application.usecase.impl.AuthUseCaseImpl;
import com.nexaplatform.dropshipping.domain.enums.UserRole;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.infrastructure.security.GeolocalizacionDelCdn;
import com.nexaplatform.dropshipping.infrastructure.security.jwt.UserTokenService;
import com.nexaplatform.dropshipping.infrastructure.security.oauth.VerificadorIdTokenGoogle;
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
class AccesoConGoogleDesdeLaAppTest {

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
    VerificadorIdTokenGoogle verificadorIdTokenGoogle;
    @Mock
    GeolocalizacionDelCdn cdn;

    @InjectMocks
    AuthUseCaseImpl useCase;

    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final GoogleIdTokenDtoIn peticion = new GoogleIdTokenDtoIn("id-token", "testigo");
    private final User user = User.builder().id(UUID.randomUUID()).email("ana@example.com").role(UserRole.USER)
            .active(true).build();

    @BeforeEach
    void identidadDeGoogle() {
        when(verificadorIdTokenGoogle.verifica("id-token", "testigo"))
                .thenReturn(new VerificadorIdTokenGoogle.IdentidadGoogle("ana@example.com", "Ana", "López"));
        when(cdn.paisDeConfianza(request)).thenReturn("ES");
    }

    private void resuelveA(GoogleLoginOutcome outcome) {
        when(userUseCase.resolveGoogleLogin("ana@example.com", "Ana", "López", "ES")).thenReturn(outcome);
    }

    private void rechaza(ErrorCode motivo) {
        assertThatThrownBy(() -> useCase.loginWithGoogle(peticion, request, response))
                .isInstanceOf(AccesoConGoogleRechazadoException.class)
                .satisfies(e -> assertThat(((AccesoConGoogleRechazadoException) e).getCodigo()).isEqualTo(motivo));
        verify(userTokenService, never()).issue(any(), anyString(), anyString(), any(), any());
        verify(deviceSessionService, never()).recordLogin(any(), any(), any());
    }

    @Test
    void una_identidad_verificada_entra_con_su_par_de_tokens_y_su_sesion_registrada() {
        resuelveA(new GoogleLoginOutcome(user, false, user.getEmail()));
        when(userTokenService.issue(any(), anyString(), anyString(), any(), any()))
                .thenReturn(new UserTokenService.Tokens("access", "refresh", 900L));

        LoginDtoOut login = useCase.loginWithGoogle(peticion, request, response);

        assertThat(login.getToken()).isEqualTo("access");
        assertThat(login.getRefreshToken()).isEqualTo("refresh");
        assertThat(login.getTokenType()).isEqualTo("Bearer");
        // Sin esto, quien entra por Google no aparecía en «Sesiones activas» ni recibía el aviso de acceso.
        verify(deviceSessionService).recordLogin(user.getId(), request, response);
        verify(userUseCase).recordSuccessfulLogin("ana@example.com");
        verify(userUseCase).notifyLoginDetected("ana@example.com");
    }

    @Test
    void si_el_aviso_de_acceso_falla_se_entra_igual() {
        resuelveA(new GoogleLoginOutcome(user, false, user.getEmail()));
        when(userTokenService.issue(any(), anyString(), anyString(), any(), any()))
                .thenReturn(new UserTokenService.Tokens("access", "refresh", 900L));
        doThrow(new IllegalStateException("smtp caído")).when(userUseCase).notifyLoginDetected("ana@example.com");

        assertThat(useCase.loginWithGoogle(peticion, request, response).getToken()).isEqualTo("access");
    }

    @Test
    void un_correo_con_cuenta_de_contrasena_sin_vincular_lo_dice() {
        resuelveA(new GoogleLoginOutcome(null, true, "ana@example.com"));
        rechaza(ErrorCode.SOCIAL_LINK_REQUIRED);
    }

    @Test
    void una_cuenta_desactivada_no_entra() {
        user.setActive(false);
        resuelveA(new GoogleLoginOutcome(user, false, user.getEmail()));
        rechaza(ErrorCode.SOCIAL_ACCOUNT_DISABLED);
    }

    @Test
    void con_segundo_factor_no_entra_por_google() {
        resuelveA(new GoogleLoginOutcome(user, false, user.getEmail()));
        when(totpService.isEnabled(user.getId())).thenReturn(true);
        rechaza(ErrorCode.SOCIAL_MFA_REQUIRED);
    }
}
