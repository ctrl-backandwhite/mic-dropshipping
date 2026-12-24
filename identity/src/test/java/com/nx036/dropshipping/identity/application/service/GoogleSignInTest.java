package com.nx036.dropshipping.identity.application.service;

import com.nx036.dropshipping.identity.application.usecase.GoogleLoginOutcome;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.domain.enums.UserRole;
import com.nx036.dropshipping.identity.domain.model.User;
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
class GoogleSignInTest {

    @Mock
    private UserUseCase userUseCase;
    @Mock
    private TotpService totpService;

    private static User cuenta() {
        return User.builder().id(UUID.randomUUID()).email("ana@example.com").role(UserRole.USER).active(true).build();
    }

    private GoogleSignIn.Decision decide(GoogleLoginOutcome outcome) {
        when(userUseCase.resolveGoogleLogin("ana@example.com", "Ana", "López", "ES")).thenReturn(outcome);
        return new GoogleSignIn(userUseCase, totpService).decide("ana@example.com", "Ana", "López", "ES");
    }

    @Test
    void an_operational_account_without_second_factor_signs_in() {
        User user = cuenta();
        GoogleSignIn.Decision d = decide(new GoogleLoginOutcome(user, false, user.getEmail()));

        assertThat(d.verdict()).isEqualTo(GoogleSignIn.Verdict.CONCEDIDO);
        assertThat(d.user()).isSameAs(user);
    }

    @Test
    void an_unlinked_password_account_email_asks_to_link() {
        GoogleSignIn.Decision d = decide(new GoogleLoginOutcome(null, true, "ana@example.com"));

        assertThat(d.verdict()).isEqualTo(GoogleSignIn.Verdict.VINCULAR);
        assertThat(d.email()).isEqualTo("ana@example.com");
        verifyNoInteractions(totpService);
    }

    @Test
    void a_deactivated_deleted_or_locked_account_cannot_sign_in() {
        User deactivated = cuenta();
        deactivated.setActive(false);
        assertThat(decide(new GoogleLoginOutcome(deactivated, false, deactivated.getEmail())).verdict())
                .isEqualTo(GoogleSignIn.Verdict.CUENTA_NO_OPERATIVA);

        User unsubscribed = cuenta();
        unsubscribed.setDeletedAt(Instant.now());
        assertThat(decide(new GoogleLoginOutcome(unsubscribed, false, unsubscribed.getEmail())).verdict())
                .isEqualTo(GoogleSignIn.Verdict.CUENTA_NO_OPERATIVA);

        User bloqueada = cuenta();
        bloqueada.setLockedUntil(Instant.now().plusSeconds(600));
        assertThat(decide(new GoogleLoginOutcome(bloqueada, false, bloqueada.getEmail())).verdict())
                .isEqualTo(GoogleSignIn.Verdict.CUENTA_NO_OPERATIVA);
    }

    @Test
    void an_expired_lockout_keeps_nobody_out() {
        User user = cuenta();
        user.setLockedUntil(Instant.now().minusSeconds(60));
        assertThat(decide(new GoogleLoginOutcome(user, false, user.getEmail())).verdict())
                .isEqualTo(GoogleSignIn.Verdict.CONCEDIDO);
    }

    @Test
    void with_active_second_factor_google_login_is_denied() {
        User user = cuenta();
        when(totpService.isEnabled(user.getId())).thenReturn(true);
        assertThat(decide(new GoogleLoginOutcome(user, false, user.getEmail())).verdict())
                .isEqualTo(GoogleSignIn.Verdict.SEGUNDO_FACTOR);
    }
}
