package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.api.dto.in.RefreshTokenDtoIn;
import com.nexaplatform.dropshipping.api.dto.out.MeDtoOut;
import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.api.mapper.UserDtoMapper;
import com.nexaplatform.dropshipping.application.service.CountryCurrencyService;
import com.nexaplatform.dropshipping.application.service.DeviceSessionService;
import com.nexaplatform.dropshipping.application.service.Reautenticacion;
import com.nexaplatform.dropshipping.application.usecase.UserUseCase;
import com.nexaplatform.dropshipping.application.usecase.impl.AuthUseCaseImpl;
import com.nexaplatform.dropshipping.domain.enums.UserRole;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.UserSessionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.UserSessionRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.WebSessionRepository;
import com.nexaplatform.dropshipping.infrastructure.security.GeolocalizacionDelCdn;
import com.nexaplatform.dropshipping.infrastructure.security.jwt.UserTokenService;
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
class RenovarNoEsIdentificarseTest {

    @Mock
    UserSessionRepository sesiones;
    @Mock
    WebSessionRepository sesionesWeb;
    @Mock
    UserRepository usuarios;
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
    private DeviceSessionService dispositivos;

    @BeforeEach
    void preparar() {
        dispositivos = new DeviceSessionService(sesiones, sesionesWeb, new GeolocalizacionDelCdn());
        ReflectionTestUtils.setField(auth, "deviceSessionService", dispositivos);
    }

    @Test
    @DisplayName("tras renovar con un testigo sin dispositivo, el cambio delicado sigue pidiendo confirmar")
    void renovacion() {
        User user = User.builder().id(userId).email("ana@nx036.test").role(UserRole.USER).active(true).build();
        when(userTokenService.validateAndRotate("viejo")).thenReturn(new UserTokenService.Refresco(userId, null));
        when(userUseCase.findById(userId)).thenReturn(user);
        when(userTokenService.issue(any(), any(), any(), any(), any()))
                .thenReturn(new UserTokenService.Tokens("a", "r", 1));
        when(mapper.toMeDtoOut(any(), any())).thenReturn(mock(MeDtoOut.class));
        UUID nuevo = UUID.randomUUID();
        when(sesiones.save(any())).thenAnswer(i -> {
            UserSessionEntity fila = i.getArgument(0);
            fila.setId(nuevo);
            return fila;
        });

        auth.refresh(new RefreshTokenDtoIn("viejo"), new MockHttpServletRequest(), new MockHttpServletResponse());

        ArgumentCaptor<UserSessionEntity> fila = ArgumentCaptor.forClass(UserSessionEntity.class);
        verify(sesiones).save(fila.capture());
        when(sesiones.findById(nuevo)).thenReturn(Optional.of(fila.getValue()));
        Reautenticacion reautenticacion = new Reautenticacion(usuarios, mock(PasswordEncoder.class), userUseCase,
                dispositivos);
        assertThatThrownBy(() -> reautenticacion.exigeContrasenaOSesionReciente(userId, null, nuevo))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo(ErrorCode.REAUTH_REQUIRED.name());
    }
}
