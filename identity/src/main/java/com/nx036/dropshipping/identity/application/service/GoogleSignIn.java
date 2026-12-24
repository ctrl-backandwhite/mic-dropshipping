package com.nx036.dropshipping.identity.application.service;

import com.nx036.dropshipping.identity.application.usecase.GoogleLoginOutcome;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.domain.model.User;

import java.time.Instant;

/**
 * Decide si una identidad de Google ya verificada puede entrar, y con qué cuenta.
 *
 * <p>Hay DOS puertas por las que llega esa identidad: la redirección OAuth de la web
 * ({@code GoogleOAuth2SuccessHandler}) y el token que la app móvil obtiene del selector nativo de Android
 * ({@code /api/auth/google/id-token}). Las reglas tienen que ser las mismas en las dos; si cada puerta las
 * escribiera por su cuenta, la primera que se olvidara de una —el bloqueo, el segundo factor— se
 * convertiría en la entrada trasera de la otra.
 *
 * <p>No es un bean: lo construye cada puerta con sus propias dependencias, así sus pruebas no cambian de
 * forma.
 */
public final class GoogleSignIn {

    /** Lo que se decide. Solo {@link #CONCEDIDO} emite tokens. */
    public enum Verdict {
        GRANTED,
        /** El correo ya es de una cuenta con contraseña que aún no está vinculada a Google. */
        LINK_REQUIRED,
        /** Desactivada, dada de baja o bloqueada. */
        ACCOUNT_DISABLED,
        /** La cuenta tiene 2FA: el acceso social no puede saltarse el código que sí pide la contraseña. */
        SEGUNDO_FACTOR
    }

    /** {@code user} es nulo cuando el veredicto es {@link Veredicto#LINK_REQUIRED}. */
    public record Decision(Verdict verdict, User user, String email) {
    }

    private final UserUseCase userUseCase;
    private final TotpService totpService;

    public GoogleSignIn(UserUseCase userUseCase, TotpService totpService) {
        this.userUseCase = userUseCase;
        this.totpService = totpService;
    }

    /**
     * @param email
     *            correo que Google afirma VERIFICADO; quien llama ya lo ha comprobado
     * @param pais
     *            país de confianza para un alta nueva; a una cuenta existente no se le toca
     */
    public Decision decide(String email, String name, String lastName, String country) {
        GoogleLoginOutcome outcome = userUseCase.resolveGoogleLogin(email, name, lastName, country);
        if (outcome.isLinkRequired()) {
            return new Decision(Verdict.LINK_REQUIRED, null, outcome.getEmail());
        }
        User user = outcome.getUser();
        // Este camino no pasa por AuthenticationManager ni por DropshippingUserDetailsService, que es donde
        // se evalúan «desactivada» y «bloqueada». Sin esta comprobación, quien se daba de baja conservaba el
        // vínculo con Google y volvía a entrar con un toque, y a un usuario bloqueado le bastaba con entrar
        // por aquí para seguir operando.
        boolean locked = user.getLockedUntil() != null && user.getLockedUntil().isAfter(Instant.now());
        if (!user.isActive() || user.getDeletedAt() != null || locked) {
            return new Decision(Verdict.ACCOUNT_DISABLED, user, user.getEmail());
        }
        if (totpService.isEnabled(user.getId())) {
            return new Decision(Verdict.SEGUNDO_FACTOR, user, user.getEmail());
        }
        return new Decision(Verdict.GRANTED, user, user.getEmail());
    }
}
