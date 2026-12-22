package com.nexaplatform.dropshipping.infrastructure.security.oauth;

import com.nexaplatform.dropshipping.application.service.AccesoConGoogle;
import com.nexaplatform.dropshipping.application.service.DeviceSessionService;
import com.nexaplatform.dropshipping.application.service.SesionWebService;
import com.nexaplatform.dropshipping.application.service.TotpService;
import com.nexaplatform.dropshipping.application.usecase.UserUseCase;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.infrastructure.security.GeolocalizacionDelCdn;
import com.nexaplatform.dropshipping.infrastructure.security.jwt.UserTokenService;
import com.nexaplatform.dropshipping.infrastructure.security.sesion.CookiesDeSesionWeb;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;

import java.io.IOException;
import java.util.Set;
import java.util.UUID;

/**
 * Maneja un login social exitoso (Google y GitHub) bajo el modelo de auth por <b>token</b>: en vez de
 * abrir sesión, emite el par de tokens Bearer y redirige al SPA del frontend a
 * {@code <front>/auth/callback#token=…&refresh=…} (en el fragmento de la URL, que no viaja
 * al servidor). El SPA lee el fragmento, guarda los tokens y llama a {@code /api/me}.
 *
 * <p>Si el email ya pertenece a una cuenta local no vinculada a Google, NO se completa el
 * login: el email verificado se guarda en la sesión del flujo OAuth (la cadena por defecto
 * sigue siendo con sesión) bajo {@link #PENDING_GOOGLE_LINK_EMAIL} y se redirige al login del
 * front para confirmar con contraseña. Así un email verificado-pero-no-propio no toma una
 * cuenta existente.
 */
@Slf4j
public class GoogleOAuth2SuccessHandler implements AuthenticationSuccessHandler {

    /** Session attribute holding the email of a Google identity awaiting password confirmation. */
    public static final String PENDING_GOOGLE_LINK_EMAIL = "PENDING_GOOGLE_LINK_EMAIL";

    private final UserUseCase userUseCase;
    private final UserTokenService userTokenService;
    private final DeviceSessionService deviceSessionService;
    private final TotpService totpService;
    private final SesionWebService sesionWebService;
    private final OAuthRedirectResolver redirects;
    /** Decide si puede creerse la geolocalización del CDN. Ver {@link GeolocalizacionDelCdn}. */
    private final GeolocalizacionDelCdn cdn;

    public GoogleOAuth2SuccessHandler(UserUseCase userUseCase, UserTokenService userTokenService,
            DeviceSessionService deviceSessionService, TotpService totpService, SesionWebService sesionWebService,
            String frontBaseUrl, GeolocalizacionDelCdn cdn) {
        this(userUseCase, userTokenService, deviceSessionService, totpService, sesionWebService,
                new OAuthRedirectResolver(frontBaseUrl, ""), cdn);
    }

    public GoogleOAuth2SuccessHandler(UserUseCase userUseCase, UserTokenService userTokenService,
            DeviceSessionService deviceSessionService, TotpService totpService, SesionWebService sesionWebService,
            OAuthRedirectResolver redirects, GeolocalizacionDelCdn cdn) {
        this.cdn = cdn;
        this.userUseCase = userUseCase;
        this.userTokenService = userTokenService;
        this.deviceSessionService = deviceSessionService;
        this.totpService = totpService;
        this.sesionWebService = sesionWebService;
        this.redirects = redirects;
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException {
        OAuth2User principal = (OAuth2User) authentication.getPrincipal();
        String provider = authentication instanceof OAuth2AuthenticationToken token
                ? token.getAuthorizedClientRegistrationId()
                : "oauth2";
        // Quién arrancó el flujo (web o aplicación móvil). Se anotó en la sesión al iniciarlo, porque el
        // parámetro original se pierde en el viaje de ida y vuelta al proveedor.
        OAuthClientTarget target = OAuthClientTargetFilter.resolve(request);
        String email = principal.getAttribute("email");
        if (email == null || email.isBlank()) {
            log.warn("::> [OAUTH2 {}] Login failed: no email in provider response", provider);
            response.sendRedirect(redirects.error(target, "google_no_email"));
            return;
        }

        // Only trust the email if the provider asserts it is verified. Otherwise a user could register
        // a social account claiming someone else's address and silently take over the local account
        // that shares that email (find-or-create matches by email). GitHub's verified primary email is
        // resolved in GithubOAuth2UserService; Google asserts email_verified in its OIDC token.
        if (!Boolean.TRUE.equals(principal.getAttribute("email_verified"))) {
            log.warn("::> [OAUTH2 {}] Login refused: email not verified by provider", provider);
            response.sendRedirect(redirects.error(target, "google_email_unverified"));
            return;
        }

        // Nombre para el alta: GitHub trae el nombre completo en "name"; Google, given/family.
        String firstName = "github".equals(provider)
                ? principal.getAttribute("name")
                : principal.getAttribute("given_name");
        String lastName = "github".equals(provider) ? null : principal.getAttribute("family_name");
        // País por IP del CDN para prerrellenar el país del alta social. Solo se usa al CREAR la cuenta;
        // a un usuario ya existente no se le toca el país.
        //
        // Pasa por `GeolocalizacionDelCdn` y no se lee la cabecera a pelo porque AQUÍ el país queda
        // GRABADO en la ficha, y la ficha es la fuente en la que más se confía luego para el precio.
        // Sin CDN de por medio, quien alcance el origen elegiría el país con el que se registra.
        AccesoConGoogle.Decision decision = new AccesoConGoogle(userUseCase, totpService).decide(email, firstName,
                lastName, cdn.paisDeConfianza(request));

        switch (decision.veredicto()) {
            case VINCULAR -> {
                // Existing local account: stash the verified email and ask for password confirmation
                // instead of signing in. The link is completed on the next successful password login.
                request.getSession(true).setAttribute(PENDING_GOOGLE_LINK_EMAIL, decision.email());
                log.info("::> [OAUTH2 {}] Link confirmation required, redirecting to login", provider);
                response.sendRedirect(redirects.linkRequired(target));
                return;
            }
            case CUENTA_NO_OPERATIVA -> {
                // Un único código para desactivada, dada de baja o bloqueada: cuál de ellos es no es asunto de
                // quien llama a la puerta.
                log.info("::> [OAUTH2 {}] Login social rechazado: la cuenta no está operativa", provider);
                response.sendRedirect(redirects.error(target, "account_disabled"));
                return;
            }
            case SEGUNDO_FACTOR -> {
                log.info("::> [OAUTH2 {}] Login social rechazado: la cuenta tiene 2FA activo, se exige OTP", provider);
                response.sendRedirect(redirects.error(target, "2fa_required"));
                return;
            }
            case CONCEDIDO -> {
                // Sigue abajo.
            }
        }
        User user = decision.user();
        log.info("::> [OAUTH2 {}] Login success userId={}", provider, user.getId());
        // Registrar la sesión/dispositivo también en el login social: sin esto, las cuentas que entran por
        // Google/GitHub no aparecían en "Sesiones activas" del perfil (solo lo hacía el login por contraseña).
        UUID dispositivo = deviceSessionService.recordLogin(user.getId(), request, response);
        UserTokenService.Tokens tokens = userTokenService.issue(user.getId(), user.getEmail(), user.getRole().name(),
                Set.of(user.getRole().authority()), dispositivo);
        // El aviso de acceso se emite AQUÍ y no en LoginAuditListener: allí el
        // evento llega antes de que este manejador cree al usuario, así que en un
        // primer acceso con Google no había a quién avisar y el correo se perdía.
        userUseCase.notifyLoginDetected(user.getEmail());
        // Al navegador nunca le llegan los testigos: la web recibe siempre la sesión en su cookie.
        if (target == OAuthClientTarget.WEB) {
            CookiesDeSesionWeb.pon(response, sesionWebService.abre(user.getId(), dispositivo, tokens));
            response.sendRedirect(redirects.successConCookie(OAuthClientTargetFilter.consumeNonce(request)));
            return;
        }
        // La app: tokens en el fragmento (#), que no llega al servidor ni a los registros del proxy.
        // El testigo con el que ESTE navegador arrancó el flujo, de vuelta y consumido.
        response.sendRedirect(redirects.success(tokens.accessToken(), tokens.refreshToken(),
                OAuthClientTargetFilter.consumeNonce(request)));
    }

}
