package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.usecase.GoogleLoginOutcome;
import com.nexaplatform.dropshipping.application.usecase.UserUseCase;
import com.nexaplatform.dropshipping.domain.enums.UserRole;
import com.nexaplatform.dropshipping.domain.model.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Las reglas que comparten la web y la app: si una puerta las saltara, sería la trasera de la otra. */
@ExtendWith(MockitoExtension.class)
class AccesoConGoogleTest {

    @Mock
    private UserUseCase userUseCase;
    @Mock
    private TotpService totpService;

    private static User cuenta() {
        return User.builder().id(UUID.randomUUID()).email("ana@example.com").role(UserRole.USER).active(true).build();
    }

    private AccesoConGoogle.Decision decide(GoogleLoginOutcome outcome) {
        when(userUseCase.resolveGoogleLogin("ana@example.com", "Ana", "López", "ES")).thenReturn(outcome);
        return new AccesoConGoogle(userUseCase, totpService).decide("ana@example.com", "Ana", "López", "ES");
    }

    @Test
    void una_cuenta_operativa_sin_segundo_factor_entra() {
        User user = cuenta();
        AccesoConGoogle.Decision d = decide(new GoogleLoginOutcome(user, false, user.getEmail()));

        assertThat(d.veredicto()).isEqualTo(AccesoConGoogle.Veredicto.CONCEDIDO);
        assertThat(d.user()).isSameAs(user);
    }

    @Test
    void un_correo_de_una_cuenta_con_contrasena_sin_vincular_pide_vincular() {
        AccesoConGoogle.Decision d = decide(new GoogleLoginOutcome(null, true, "ana@example.com"));

        assertThat(d.veredicto()).isEqualTo(AccesoConGoogle.Veredicto.VINCULAR);
        assertThat(d.email()).isEqualTo("ana@example.com");
        verifyNoInteractions(totpService);
    }

    @Test
    void una_cuenta_desactivada_dada_de_baja_o_bloqueada_no_entra() {
        User desactivada = cuenta();
        desactivada.setActive(false);
        assertThat(decide(new GoogleLoginOutcome(desactivada, false, desactivada.getEmail())).veredicto())
                .isEqualTo(AccesoConGoogle.Veredicto.CUENTA_NO_OPERATIVA);

        User baja = cuenta();
        baja.setDeletedAt(Instant.now());
        assertThat(decide(new GoogleLoginOutcome(baja, false, baja.getEmail())).veredicto())
                .isEqualTo(AccesoConGoogle.Veredicto.CUENTA_NO_OPERATIVA);

        User bloqueada = cuenta();
        bloqueada.setLockedUntil(Instant.now().plusSeconds(600));
        assertThat(decide(new GoogleLoginOutcome(bloqueada, false, bloqueada.getEmail())).veredicto())
                .isEqualTo(AccesoConGoogle.Veredicto.CUENTA_NO_OPERATIVA);
    }

    @Test
    void un_bloqueo_vencido_no_deja_a_nadie_fuera() {
        User user = cuenta();
        user.setLockedUntil(Instant.now().minusSeconds(60));
        assertThat(decide(new GoogleLoginOutcome(user, false, user.getEmail())).veredicto())
                .isEqualTo(AccesoConGoogle.Veredicto.CONCEDIDO);
    }

    @Test
    void con_segundo_factor_activo_no_entra_por_google() {
        User user = cuenta();
        when(totpService.isEnabled(user.getId())).thenReturn(true);
        assertThat(decide(new GoogleLoginOutcome(user, false, user.getEmail())).veredicto())
                .isEqualTo(AccesoConGoogle.Veredicto.SEGUNDO_FACTOR);
    }
}
