package com.nx036.dropshipping.identity.infrastructure.security;

import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class LoginAuditListener {

    private final UserUseCase userUseCase;

    @EventListener
    public void onSuccess(AuthenticationSuccessEvent event) {
        // Este evento se dispara también por cada request autenticado por JWT, donde el "name" es el
        // UUID del subject (no un email). Solo procesamos cuando el principal es un email real, para no
        // generar ruido de auditoría por petición ni buscar por un identificador que no es email.
        String name = event.getAuthentication().getName();
        if (name != null && name.contains("@")) {
            userUseCase.recordSuccessfulLogin(name);
        }
    }

    /**
     * Acceso social: {@link InteractiveAuthenticationSuccessEvent} se publica una vez por acceso y el correo va en los
     * atributos del proveedor (el "name" es el identificador de la cuenta remota).
     *
     * <p>Desde aquí NO se avisa del inicio de sesión: el evento sale en cuanto el proveedor valida la identidad, antes
     * de que el manejador de éxito cree la cuenta, y en un primer acceso el aviso se perdía sin rastro. Lo emite
     * GoogleOAuth2SuccessHandler; el del acceso con contraseña, AuthUseCaseImpl.
     */
    @EventListener
    public void onInteractiveSuccess(InteractiveAuthenticationSuccessEvent event) {
        if (event.getAuthentication() instanceof OAuth2AuthenticationToken oauth
                && oauth.getPrincipal().getAttributes().get("email") instanceof String email && email.contains("@")) {
            userUseCase.recordSuccessfulLogin(email);
        }
    }

    @EventListener
    public void onFailure(AbstractAuthenticationFailureEvent event) {
        Object principal = event.getAuthentication().getPrincipal();
        if (principal instanceof String s) {
            userUseCase.recordFailedLogin(s);
        }
    }
}
