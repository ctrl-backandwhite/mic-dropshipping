package com.nexaplatform.dropshipping.infrastructure.security.oauth;

import com.nexaplatform.dropshipping.api.exception.AccesoConGoogleRechazadoException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.Collection;
import java.util.Set;

/**
 * Comprueba el ID token que la app móvil recibe del selector de cuentas NATIVO de Android (Credential Manager)
 * y devuelve la identidad que Google certifica.
 *
 * <p>La app no pasa por la redirección OAuth de la web: le pide a Android la cuenta, Android le da un JWT
 * firmado por Google y la app nos lo manda. Por eso aquí se comprueba TODO lo que en la web comprueba el
 * flujo OAuth de Spring:
 * <ul>
 * <li>la firma, con las claves públicas de Google;</li>
 * <li>el emisor, Google;</li>
 * <li>la audiencia: NUESTRO cliente web, que es el {@code serverClientId} que la app pasa a Android. Sin
 * esta comprobación valdría un token que Google emitió para cualquier otra aplicación del mundo, y quien lo
 * tuviera entraría en la cuenta de su dueño;</li>
 * <li>la caducidad;</li>
 * <li>el testigo ({@code nonce}) que la app generó para ESTE intento;</li>
 * <li>que el token no se haya usado ya: el testigo lo genera la app y viaja dentro del token, así que por sí
 * solo no impide repetirlo ({@link IdTokensDeGoogleConsumidos});</li>
 * <li>que Google afirme el correo verificado, porque las cuentas se casan por correo.</li>
 * </ul>
 */
public class VerificadorIdTokenGoogle {

    /** Claves públicas con las que Google firma sus ID tokens. */
    public static final String CLAVES_DE_GOOGLE = "https://www.googleapis.com/oauth2/v3/certs";

    /** Google firma con los dos valores según el flujo; los dos son suyos. */
    private static final Set<String> EMISORES = Set.of("https://accounts.google.com", "accounts.google.com");

    /** Lo que Google certifica de la persona. El correo es el que casa con la cuenta. */
    public record IdentidadGoogle(String email, String nombre, String apellido) {
    }

    private final NimbusJwtDecoder decoder;
    private final IdTokensDeGoogleConsumidos consumidos;

    /** Para las pruebas: el decodificador trae su clave; aquí se le ponen las reglas. */
    VerificadorIdTokenGoogle(NimbusJwtDecoder decoder, String clientId, IdTokensDeGoogleConsumidos consumidos) {
        if (!StringUtils.hasText(clientId)) {
            throw new IllegalArgumentException("Falta el identificador del cliente web de Google");
        }
        decoder.setJwtValidator(reglas(clientId));
        this.decoder = decoder;
        this.consumidos = consumidos;
    }

    /**
     * El de producción. Las claves se piden a Google y Nimbus las guarda en caché; los plazos son los mismos
     * que los de la web (ver {@link ResilientOidcIdTokenDecoderFactory}), que con medio segundo fallaba de
     * forma intermitente.
     */
    public static VerificadorIdTokenGoogle contraGoogle(String clientId, Duration conexion, Duration lectura,
            IdTokensDeGoogleConsumidos consumidos) {
        SimpleClientHttpRequestFactory peticiones = new SimpleClientHttpRequestFactory();
        peticiones.setConnectTimeout(conexion);
        peticiones.setReadTimeout(lectura);
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(CLAVES_DE_GOOGLE)
                .jwsAlgorithm(SignatureAlgorithm.RS256).restOperations(new RestTemplate(peticiones)).build();
        return new VerificadorIdTokenGoogle(decoder, clientId, consumidos);
    }

    private static OAuth2TokenValidator<Jwt> reglas(String clientId) {
        JwtClaimValidator<Object> emisor = new JwtClaimValidator<>(JwtClaimNames.ISS,
                iss -> iss != null && EMISORES.contains(iss.toString()));
        JwtClaimValidator<Object> audiencia = new JwtClaimValidator<>(JwtClaimNames.AUD,
                aud -> aud instanceof Collection<?> lista ? lista.contains(clientId) : clientId.equals(aud));
        return new DelegatingOAuth2TokenValidator<>(new JwtTimestampValidator(), emisor, audiencia);
    }

    /**
     * @throws AccesoConGoogleRechazadoException
     *             con {@code GOOGLE_TOKEN_INVALID} si el token no es de Google para nosotros o no es de este
     *             intento, y con {@code GOOGLE_EMAIL_UNVERIFIED} si no trae un correo verificado
     */
    public IdentidadGoogle verifica(String idToken, String nonce) {
        if (!StringUtils.hasText(idToken) || !StringUtils.hasText(nonce)) {
            throw new AccesoConGoogleRechazadoException(ErrorCode.GOOGLE_TOKEN_INVALID);
        }
        Jwt jwt;
        try {
            jwt = decoder.decode(idToken);
        } catch (JwtException e) {
            throw new AccesoConGoogleRechazadoException(ErrorCode.GOOGLE_TOKEN_INVALID);
        }
        if (!nonce.equals(jwt.getClaimAsString("nonce"))) {
            throw new AccesoConGoogleRechazadoException(ErrorCode.GOOGLE_TOKEN_INVALID);
        }
        String email = jwt.getClaimAsString("email");
        Object verificado = jwt.getClaims().get("email_verified");
        // Google lo manda como booleano; se acepta también la cadena por si algún flujo lo serializa así.
        boolean correoVerificado = Boolean.TRUE.equals(verificado) || "true".equals(verificado);
        if (!StringUtils.hasText(email) || !correoVerificado) {
            throw new AccesoConGoogleRechazadoException(ErrorCode.GOOGLE_EMAIL_UNVERIFIED);
        }
        // Lo último, cuando ya se sabe que el token es bueno: si no, cualquiera llenaría el registro de basura.
        if (!consumidos.primerUso(identificador(jwt), jwt.getExpiresAt())) {
            throw new AccesoConGoogleRechazadoException(ErrorCode.GOOGLE_TOKEN_INVALID);
        }
        return new IdentidadGoogle(email, jwt.getClaimAsString("given_name"), jwt.getClaimAsString("family_name"));
    }

    /**
     * Qué token es, sacado de su CONTENIDO verificado y no de su texto: la firma en base64url admite varias
     * escrituras que decodifican igual, y la misma credencial reescrita pasaría por otra distinta. Google pone
     * {@code jti}; si faltara, el emisor, la cuenta, el momento de emisión y el testigo la identifican igual.
     */
    private static String identificador(Jwt jwt) {
        String jti = jwt.getId();
        if (StringUtils.hasText(jti)) {
            return "jti:" + jti;
        }
        return "iss:" + jwt.getClaimAsString(JwtClaimNames.ISS) + "|sub:" + jwt.getSubject() + "|iat:"
                + jwt.getIssuedAt() + "|nonce:" + jwt.getClaimAsString("nonce");
    }
}
