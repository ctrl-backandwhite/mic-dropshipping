package com.nexaplatform.dropshipping.application.usecase.impl;

import com.nexaplatform.dropshipping.api.dto.in.ActivateDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.ChangePasswordDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.DeleteAccountConfirmDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.GoogleIdTokenDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.LoginDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.PasswordResetConfirmDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.PasswordResetRequestDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.RefreshTokenDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.RegisterDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.ResendActivationDtoIn;
import com.nexaplatform.dropshipping.api.dto.in.UpdateProfileDtoIn;
import com.nexaplatform.dropshipping.api.dto.out.LoginDtoOut;
import com.nexaplatform.dropshipping.api.dto.out.MeDtoOut;
import com.nexaplatform.dropshipping.api.dto.out.RegisterDtoOut;
import com.nexaplatform.dropshipping.api.exception.AccesoConGoogleRechazadoException;
import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.api.exception.CuentaSinActivarException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.api.exception.TwoFactorInvalidException;
import com.nexaplatform.dropshipping.api.exception.TwoFactorRequiredException;
import com.nexaplatform.dropshipping.api.mapper.UserDtoMapper;
import com.nexaplatform.dropshipping.application.service.AccesoConGoogle;
import com.nexaplatform.dropshipping.application.service.CountryCurrencyService;
import com.nexaplatform.dropshipping.application.service.DeviceSessionService;
import com.nexaplatform.dropshipping.application.service.SesionWebService;
import com.nexaplatform.dropshipping.application.service.TotpService;
import com.nexaplatform.dropshipping.application.usecase.AuthUseCase;
import com.nexaplatform.dropshipping.application.usecase.UserUseCase;
import com.nexaplatform.dropshipping.domain.enums.UnionEuropea;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.infrastructure.integration.payment.PaymentClientFilter;
import com.nexaplatform.dropshipping.infrastructure.security.GeolocalizacionDelCdn;
import com.nexaplatform.dropshipping.infrastructure.security.jwt.UserTokenService;
import com.nexaplatform.dropshipping.infrastructure.security.oauth.GoogleOAuth2SuccessHandler;
import com.nexaplatform.dropshipping.infrastructure.security.oauth.VerificadorIdTokenGoogle;
import com.nexaplatform.dropshipping.infrastructure.security.sesion.CookiesDeSesionWeb;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Default implementation of {@link AuthUseCase}: authentication, session/
 * SecurityContext handling and authenticated-user profile management. Operates
 * on the {@link User} domain model and delegates all persistence/auth logic to
 * the {@link UserUseCase} (which replaced the former {@code AuthService}). The
 * {@link UserDtoMapper} translates the model into the transport DtoOuts.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthUseCaseImpl implements AuthUseCase {

    private final UserUseCase userUseCase;
    private final AuthenticationManager authenticationManager;
    private final PasswordEncoder passwordEncoder;
    private final UserDtoMapper mapper;
    private final DeviceSessionService deviceSessionService;
    private final UserTokenService userTokenService;
    private final TotpService totpService;
    private final SesionWebService sesionWebService;
    private final CountryCurrencyService countryCurrencyService;
    private final VerificadorIdTokenGoogle verificadorIdTokenGoogle;
    /** Decide si puede creerse la geolocalización del CDN para el país de un alta nueva. */
    private final GeolocalizacionDelCdn cdn;

    /**
     * El perfil, con la divisa que le toca por su PAÍS DE REGISTRO.
     *
     * <p>La pone el servidor y no el cliente: una cuenta dada de alta en Estados Unidos leía los
     * precios en libras porque el teléfono arrastraba la preferencia de la sesión anterior. Quien
     * quiera otra divisa la elige a mano; lo que no puede es heredarla de otra persona.
     */
    private MeDtoOut conDivisa(MeDtoOut perfil, User user) {
        return perfil == null ? null : perfil.withCurrency(countryCurrencyService.forCountry(user.getCountry()));
    }

    @Override
    public RegisterDtoOut register(RegisterDtoIn req) {
        User model = mapper.toDomain(req);
        // La constancia se sella en el SERVIDOR, con su reloj. Si la fecha viniera del cliente, la
        // prueba de la aceptación valdría exactamente lo que valga el reloj de quien la envía.
        Instant now = Instant.now();
        if (Boolean.TRUE.equals(req.getAcceptedTerms())) {
            model.setTermsAcceptedAt(now);
            model.setTermsAcceptedVersion(req.getAcceptedTermsVersion());
        }
        if (Boolean.TRUE.equals(req.getMarketingOptIn())) {
            model.setMarketingOptInAt(now);
        }
        User user = userUseCase.register(model, req.getPassword());
        return RegisterDtoOut.builder().userId(user.getId()).message("Account created. Check your email to activate.")
                .build();
    }

    @Override
    public LoginDtoOut login(LoginDtoIn req, HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        // Toda excepción de autenticación (credenciales inválidas, usuario inexistente, cuenta bloqueada o
        // dada de baja) se deja propagar como AuthenticationException → 401 genérico idéntico. Así NO se puede
        // enumerar qué emails existen ni su estado de cuenta. La ÚNICA excepción es la cuenta sin activar con la
        // contraseña BUENA (403 ACCOUNT_NOT_ACTIVATED, ver abajo): quien la sabe ya es el dueño.
        String normalizedEmail = req.getEmail().toLowerCase().trim();
        Authentication auth;
        try {
            auth = authenticationManager
                    .authenticate(new UsernamePasswordAuthenticationToken(normalizedEmail, req.getPassword()));
        } catch (DisabledException ex) {
            // Cuenta sin activar: con la contraseña BUENA se dice el motivo (no enumera nada: ya es su dueño) y la
            // web y la app llevan a teclear el código. Con la mala, o si está dada de baja, el 401 de siempre.
            if (userUseCase.esperaActivacion(normalizedEmail, req.getPassword())) {
                throw new CuentaSinActivarException();
            }
            // La contraseña MALA ya cuenta para el bloqueo: Spring publica el fallo (DisabledException) y
            // LoginAuditListener lo anota. Contarlo aquí también lo sumaba dos veces. Bloqueada la cuenta, Spring
            // responde LockedException antes de mirar nada → el 401 genérico, y el 403 deja de servir de oráculo.
            throw ex;
        }
        // Una contraseña MALA no se cuenta aquí: el AuthenticationManager publica el evento de fallo y
        // LoginAuditListener lo anota para el bloqueo (5 → 15 min). Hasta el 17-dic-2026 se contaba también aquí y
        // cada fallo sumaba dos: la cuenta se bloqueaba al tercero (BloqueoALosCincoFallosIT).

        UUID id = UUID.fromString(auth.getName());
        User user = userUseCase.findById(id);
        // SEGUNDO FACTOR: si la cuenta tiene 2FA activo, la contraseña sola NO basta. Debe ir ANTES de
        // registrar el login como correcto, emitir tokens o enviar el aviso "inicio de sesión detectado":
        // un OTP ausente/erróneo no puede dejar rastro de sesión válida ni acreditar el acceso. Sin este
        // control, activar 2FA no protegía nada (el token completo se emitía solo con la contraseña).
        try {
            enforceTwoFactor(id, req.getOtp());
        } catch (TwoFactorInvalidException ex) {
            // Un OTP incorrecto cuenta para el bloqueo por fuerza bruta (5→15 min), igual que una contraseña
            // errónea: si no, con la contraseña ya conocida se podían probar los 10^6 códigos sin freno de cuenta.
            userUseCase.recordFailedLogin(normalizedEmail);
            throw ex;
        }
        completePendingGoogleLink(httpRequest, user);
        // Vínculo social por TOKEN (cross-origin): la sesión PENDING_* no viaja, así que si el usuario
        // llegó desde el flujo OAuth (?link=required) y ahora prueba su contraseña, vinculamos aquí. El
        // control se mantiene: solo se vincula tras autenticar con éxito la cuenta local.
        if (req.isLinkSocial()) {
            userUseCase.linkGoogleAccount(id);
        }
        UUID dispositivo = deviceSessionService.recordLogin(id, httpRequest, httpResponse);
        // Registro del login con el EMAIL real (el evento AuthenticationSuccessEvent solo trae el UUID
        // del JWT y se dispara por request, por eso allí no se actualiza last_login).
        userUseCase.recordSuccessfulLogin(user.getEmail());
        // Aviso de seguridad "inicio de sesión detectado" (login por email/contraseña). El login por
        // OAuth lo cubre LoginAuditListener vía InteractiveAuthenticationSuccessEvent. Nunca debe
        // bloquear el login, por eso va protegido.
        try {
            userUseCase.notifyLoginDetected(user.getEmail());
        } catch (RuntimeException ignored) {
            // notificación best-effort
        }
        LoginDtoOut acceso = buildLogin(user, authorities(auth), dispositivo);
        return esLaWeb(httpRequest) ? guardaEnElServidor(acceso, user, dispositivo, httpResponse) : acceso;
    }

    @Override
    public LoginDtoOut loginWithGoogle(GoogleIdTokenDtoIn req, HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        VerificadorIdTokenGoogle.IdentidadGoogle google = verificadorIdTokenGoogle.verifica(req.getIdToken(),
                req.getNonce());
        AccesoConGoogle.Decision decision = new AccesoConGoogle(userUseCase, totpService).decide(google.email(),
                google.nombre(), google.apellido(), cdn.paisDeConfianza(httpRequest));
        switch (decision.veredicto()) {
            // La app no tiene la sesión del servidor en la que la web aparca el correo pendiente: quien vea este
            // aviso entra con su contraseña y el vínculo se confirma desde ahí.
            case VINCULAR -> throw new AccesoConGoogleRechazadoException(ErrorCode.SOCIAL_LINK_REQUIRED);
            case CUENTA_NO_OPERATIVA -> throw new AccesoConGoogleRechazadoException(ErrorCode.SOCIAL_ACCOUNT_DISABLED);
            case SEGUNDO_FACTOR -> throw new AccesoConGoogleRechazadoException(ErrorCode.SOCIAL_MFA_REQUIRED);
            case CONCEDIDO -> {
                // Sigue abajo.
            }
        }
        User user = decision.user();
        UUID dispositivo = deviceSessionService.recordLogin(user.getId(), httpRequest, httpResponse);
        userUseCase.recordSuccessfulLogin(user.getEmail());
        try {
            userUseCase.notifyLoginDetected(user.getEmail());
        } catch (RuntimeException ignored) {
            // notificación best-effort: nunca bloquea el acceso
        }
        return buildLogin(user, Set.of(user.getRole().authority()), dispositivo);
    }

    @Override
    public LoginDtoOut refresh(RefreshTokenDtoIn req, HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        UserTokenService.Refresco refresco = userTokenService.validateAndRotate(req.getRefreshToken());
        User user = userUseCase.findById(refresco.userId());
        // El token puede ser impecable y la cuenta ya no estarlo. Sin preguntarlo aquí, expulsar a alguien no lo
        // expulsaba: canjeaba el refresco por otro par con catorce días más, indefinidamente.
        if (!user.estaOperativa(Instant.now())) {
            throw new BadCredentialsException("La cuenta no está operativa");
        }
        if (refresco.dispositivo() != null && deviceSessionService.estaCerrado(refresco.dispositivo())) {
            throw new BadCredentialsException("El dispositivo se cerró");
        }
        UUID dispositivo = refresco.dispositivo() != null
                ? refresco.dispositivo()
                : deviceSessionService.recordLogin(user.getId(), httpRequest, httpResponse);
        return buildLogin(user, Set.of(user.getRole().authority()), dispositivo);
    }

    @Override
    public void logout(Authentication authentication) {
        if (authentication == null || authentication.getName() == null) {
            return;
        }
        // Salir cierra ESTE dispositivo. Hasta el 22-dic-2026 revocaba todos los testigos de la persona: salir en el
        // ordenador la echaba también del teléfono. Cerrar otro se hace desde «Sesiones activas».
        String dispositivo = authentication instanceof JwtAuthenticationToken jwt
                ? jwt.getToken().getClaimAsString(UserTokenService.DISPOSITIVO)
                : null;
        if (dispositivo == null) {
            userTokenService.revokeAll(authentication.getName());
        } else {
            deviceSessionService.revoke(UUID.fromString(authentication.getName()), UUID.fromString(dispositivo));
        }
    }

    /**
     * Exige el segundo factor cuando la cuenta lo tiene activo. Acepta tanto el código TOTP como un
     * código de recuperación de un solo uso. Lanza {@link TwoFactorRequiredException} (401
     * {@code MFA_REQUIRED}) si falta el código y {@link TwoFactorInvalidException} (401
     * {@code MFA_INVALID}) si es incorrecto. No hace nada si la cuenta no tiene 2FA.
     */
    private void enforceTwoFactor(UUID userId, String otp) {
        if (!totpService.isEnabled(userId)) {
            return;
        }
        if (otp == null || otp.isBlank()) {
            throw new TwoFactorRequiredException();
        }
        String code = otp.trim();
        boolean ok = totpService.verifyOtp(userId, code) || totpService.consumeBackupCode(userId, code);
        if (!ok) {
            throw new TwoFactorInvalidException();
        }
    }

    /** Emite el par de tokens para {@code user} y arma la respuesta de login. */
    private LoginDtoOut buildLogin(User user, Set<String> authorities, UUID dispositivo) {
        UserTokenService.Tokens tokens = userTokenService.issue(user.getId(), user.getEmail(), user.getRole().name(),
                authorities, dispositivo);
        return LoginDtoOut.builder().token(tokens.accessToken()).refreshToken(tokens.refreshToken()).tokenType("Bearer")
                .expiresIn(tokens.expiresInSeconds()).user(conDivisa(mapper.toMeDtoOut(user, authorities), user))
                .build();
    }

    /** La web se identifica con {@code X-Client: web}; la app, con {@code mobile}, y los scripts no mandan nada. */
    private static boolean esLaWeb(HttpServletRequest req) {
        return "web".equalsIgnoreCase(req.getHeader(PaymentClientFilter.HEADER));
    }

    /** Los testigos se quedan en el servidor: al navegador le llegan las cookies y el perfil, nada más. */
    private LoginDtoOut guardaEnElServidor(LoginDtoOut acceso, User user, UUID dispositivo, HttpServletResponse res) {
        CookiesDeSesionWeb.pon(res, sesionWebService.abre(user.getId(), dispositivo,
                new UserTokenService.Tokens(acceso.getToken(), acceso.getRefreshToken(), acceso.getExpiresIn())));
        return LoginDtoOut.builder().user(acceso.getUser()).build();
    }

    /**
     * If a Google login for this account was parked awaiting password confirmation
     * (see {@link GoogleOAuth2SuccessHandler}), the just-completed password login is
     * that proof of ownership: confirm the link and clear the pending marker. The
     * email match guards against linking the wrong account if the session was reused.
     */
    private void completePendingGoogleLink(HttpServletRequest httpRequest, User user) {
        HttpSession session = httpRequest.getSession(false);
        if (session == null) {
            return;
        }
        // Que la sesión EXISTA no quiere decir que siga viva: el navegador puede traer la cookie de una
        // que ya se invalidó —caducó, o se cerró desde otra pestaña— y entonces getAttribute lanza
        // IllegalStateException.
        //
        // Sin este resguardo la excepción tumbaba el LOGIN entero, no solo esta comprobación: quien
        // llegara con una cookie de sesión muerta no podía entrar, y como al fallar el login la cookie
        // seguía ahí, volvía a fallar en el siguiente intento. Un bucle contra la pantalla de acceso
        // del que solo se salía borrando las cookies del navegador.
        //
        // Y lo que se pierde al fallar es lo de menos: enlazar una cuenta de Google que quedó pendiente.
        // Si la sesión ya no está, tampoco está el marcador que se venía a leer.
        try {
            Object pendingEmail = session.getAttribute(GoogleOAuth2SuccessHandler.PENDING_GOOGLE_LINK_EMAIL);
            if (pendingEmail != null && pendingEmail.toString().equalsIgnoreCase(user.getEmail())) {
                userUseCase.linkGoogleAccount(user.getId());
                session.removeAttribute(GoogleOAuth2SuccessHandler.PENDING_GOOGLE_LINK_EMAIL);
            }
        } catch (IllegalStateException ex) {
            log.debug("Sesión invalidada al comprobar el enlace de Google pendiente; el acceso continúa");
        }
    }

    @Override
    public void activate(ActivateDtoIn req) {
        userUseCase.activate(req.getEmail(), req.getCode());
    }

    @Override
    public void resendActivation(ResendActivationDtoIn req) {
        userUseCase.resendActivation(req.getEmail());
    }

    @Override
    public void requestReset(PasswordResetRequestDtoIn req) {
        userUseCase.requestPasswordReset(req.getEmail());
    }

    @Override
    public void confirmReset(PasswordResetConfirmDtoIn req) {
        if (req.getToken() != null && !req.getToken().isBlank()) {
            userUseCase.confirmPasswordReset(req.getToken(), req.getNewPassword());
        } else {
            // Sin token: el par email + código de 6 cifras (app móvil). Si falta alguno el caso de uso responde
            // con el mismo error genérico que ante un código malo.
            userUseCase.confirmPasswordResetWithCode(req.getEmail(), req.getCode(), req.getNewPassword());
        }
    }

    @Override
    public MeDtoOut me(Authentication authentication) {
        if (authentication == null || authentication.getName() == null) {
            return null;
        }
        UUID id;
        try {
            id = UUID.fromString(authentication.getName());
        } catch (IllegalArgumentException e) {
            id = userUseCase.findByEmail(authentication.getName()).getId();
        }
        User user = userUseCase.findById(id);
        return conDivisa(mapper.toMeDtoOut(user, authorities(authentication)), user);
    }

    @Override
    @Transactional
    public void changePassword(Authentication authentication, ChangePasswordDtoIn req) {
        if (authentication == null) {
            throw new BusinessException("Not authenticated");
        }
        UUID id = UUID.fromString(authentication.getName());
        User user = userUseCase.findById(id);
        if (!passwordEncoder.matches(req.getCurrentPassword(), user.getPasswordHash())) {
            throw new BusinessException("Current password does not match");
        }
        userUseCase.changePassword(user, req.getNewPassword());
    }

    @Override
    @Transactional
    public MeDtoOut updateProfile(Authentication authentication, UpdateProfileDtoIn req) {
        UUID id = UUID.fromString(authentication.getName());
        User user = userUseCase.findById(id);
        if (req.getFirstName() != null)
            user.setFirstName(req.getFirstName().trim());
        if (req.getLastName1() != null)
            user.setLastName1(req.getLastName1().trim());
        if (req.getLastName2() != null)
            user.setLastName2(req.getLastName2().trim());
        boolean nameParts = req.getFirstName() != null || req.getLastName1() != null || req.getLastName2() != null;
        if (nameParts)
            // El displayName (nombre completo) se recompone a partir de las partes actualizadas.
            user.setDisplayName(mapper.fullName(user));
        else if (req.getDisplayName() != null)
            user.setDisplayName(req.getDisplayName().trim());
        if (req.getCompanyName() != null)
            user.setCompanyName(req.getCompanyName().trim());
        if (req.getPhone() != null) {
            // Teléfono ÚNICO en toda la app (índice parcial en BD); vacío lo limpia. La violación del índice
            // se traduce a un mensaje humano en el handler global (constraint uk_users_phone).
            String phone = req.getPhone().trim();
            user.setPhone(phone.isBlank() ? null : phone);
        }
        if (req.getCountry() != null) {
            String newCountry = req.getCountry().trim().toUpperCase();
            String current = user.getCountry() != null ? user.getCountry().trim().toUpperCase() : null;
            // Candado anti-trampa: un usuario con país UE NO puede cambiar su país (evitar saltar a un país
            // con margen más favorable). Puede fijarlo si aún no tiene, o cambiarlo si su país actual no es UE.
            if (current != null && UnionEuropea.contiene(current) && !newCountry.equals(current)) {
                throw new BusinessException("EU_COUNTRY_LOCKED",
                        "Los usuarios registrados en la UE no pueden cambiar su país");
            }
            user.setCountry(newCountry);
        }
        if (req.getLanguage() != null)
            user.setLanguage(req.getLanguage());
        User saved = userUseCase.updateUser(user);
        return conDivisa(mapper.toMeDtoOut(saved, authorities(authentication)), saved);
    }

    @Override
    @Transactional
    public void requestAccountDeletion(Authentication authentication) {
        if (authentication == null) {
            throw new BusinessException("Not authenticated");
        }
        userUseCase.requestAccountDeletion(UUID.fromString(authentication.getName()));
    }

    @Override
    @Transactional
    public void confirmAccountDeletion(Authentication authentication, DeleteAccountConfirmDtoIn req) {
        if (authentication == null) {
            throw new BusinessException("Not authenticated");
        }
        userUseCase.confirmAccountDeletion(UUID.fromString(authentication.getName()), req.getCode());
    }

    private static Set<String> authorities(Authentication authentication) {
        return authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
    }
}
