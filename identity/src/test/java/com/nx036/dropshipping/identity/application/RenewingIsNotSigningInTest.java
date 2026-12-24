package com.nx036.dropshipping.identity.application;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.infrastructure.security.CdnGeolocation;
import com.nx036.dropshipping.currency.application.service.CountryCurrencyService;
import com.nx036.dropshipping.identity.api.dto.in.RefreshTokenDtoIn;
import com.nx036.dropshipping.identity.api.dto.out.MeDtoOut;
import com.nx036.dropshipping.identity.api.mapper.UserDtoMapper;
import com.nx036.dropshipping.identity.application.service.DeviceSessionService;
import com.nx036.dropshipping.identity.application.service.Reauthentication;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.application.usecase.impl.AuthUseCaseImpl;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserSessionEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserSessionRepository;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.WebSessionRepository;
import com.nx036.dropshipping.identity.infrastructure.security.jwt.UserTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Un refresco viejo robado no acredita a nadie: renovar crea el dispositivo, pero no es identificarse. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RenewingIsNotSigningInTest {

    @Mock
    UserSessionRepository sessions;
    @Mock
    WebSessionRepository webSessions;
    @Mock
    UserRepository users;
    @Mock
    UserUseCase userUseCase;
    @Mock
    UserTokenService userTokenService;
    @Mock
    UserDtoMapper mapper;
    @Mock
    CountryCurrencyService countryCurrencyService;
    @InjectMocks
    AuthUseCaseImpl auth;

    private final UUID userId = UUID.randomUUID();
    private DeviceSessionService devices;

    @BeforeEach
    void prepare() {
        devices = new DeviceSessionService(sessions, webSessions, new CdnGeolocation());
        ReflectionTestUtils.setField(auth, "deviceSessionService", devices);
    }

    @Test
    @DisplayName("tras renovar con un testigo sin dispositivo, el cambio delicado sigue pidiendo confirmar")
    void renewal() {
        User user = User.builder().id(userId).email("ana@nx036.test").role(UserRole.USER).active(true).build();
        when(userTokenService.validateAndRotate("viejo")).thenReturn(new UserTokenService.Refresh(userId, null));
        when(userUseCase.findById(userId)).thenReturn(user);
        when(userTokenService.issue(any(), any(), any(), any(), any()))
                .thenReturn(new UserTokenService.Tokens("a", "r", 1));
        when(mapper.toMeDtoOut(any(), any())).thenReturn(mock(MeDtoOut.class));
        UUID newOne = UUID.randomUUID();
        when(sessions.save(any())).thenAnswer(i -> {
            UserSessionEntity fila = i.getArgument(0);
            fila.setId(newOne);
            return fila;
        });

        auth.refresh(new RefreshTokenDtoIn("viejo"), new MockHttpServletRequest(), new MockHttpServletResponse());

        ArgumentCaptor<UserSessionEntity> fila = ArgumentCaptor.forClass(UserSessionEntity.class);
        verify(sessions).save(fila.capture());
        when(sessions.findById(newOne)).thenReturn(Optional.of(fila.getValue()));
        Reauthentication reauthentication = new Reauthentication(users, mock(PasswordEncoder.class), userUseCase,
                devices);
        assertThatThrownBy(() -> reauthentication.requirePasswordOrRecentSession(userId, null, newOne))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo(ErrorCode.REAUTH_REQUIRED.name());
    }
}
