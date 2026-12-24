package com.nx036.dropshipping.identity.infrastructure.security.oauth;

import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.identity.api.exception.GoogleSignInRejectedException;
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
 * solo no impide repetirlo ({@link ConsumedGoogleIdTokens});</li>
 * <li>que Google afirme el correo verificado, porque las cuentas se casan por correo.</li>
 * </ul>
 */
public class GoogleIdTokenVerifier {

    /** Claves públicas con las que Google firma sus ID tokens. */
    public static final String GOOGLE_KEYS = "https://www.googleapis.com/oauth2/v3/certs";

    /** Google firma con los dos valores según el flujo; los dos son suyos. */
    private static final Set<String> EMISORES = Set.of("https://accounts.google.com", "accounts.google.com");

    /** Lo que Google certifica de la persona. El correo es el que casa con la cuenta. */
    public record GoogleIdentity(String email, String name, String lastName) {
    }

    private final NimbusJwtDecoder decoder;
    private final ConsumedGoogleIdTokens consumed;

    /** Para las pruebas: el decodificador trae su clave; aquí se le ponen las reglas. */
    GoogleIdTokenVerifier(NimbusJwtDecoder decoder, String clientId, ConsumedGoogleIdTokens consumed) {
        if (!StringUtils.hasText(clientId)) {
            throw new IllegalArgumentException("Falta el identificador del cliente web de Google");
        }
        decoder.setJwtValidator(rules(clientId));
        this.decoder = decoder;
        this.consumed = consumed;
    }

    /**
     * El de producción. Las claves se piden a Google y Nimbus las guarda en caché; los plazos son los mismos
     * que los de la web (ver {@link ResilientOidcIdTokenDecoderFactory}), que con medio segundo fallaba de
     * forma intermitente.
     */
    public static GoogleIdTokenVerifier contraGoogle(String clientId, Duration connection, Duration reading,
            ConsumedGoogleIdTokens consumed) {
        SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(connection);
        requests.setReadTimeout(reading);
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(GOOGLE_KEYS).jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(new RestTemplate(requests)).build();
        return new GoogleIdTokenVerifier(decoder, clientId, consumed);
    }

    private static OAuth2TokenValidator<Jwt> rules(String clientId) {
        JwtClaimValidator<Object> issuer = new JwtClaimValidator<>(JwtClaimNames.ISS,
                iss -> iss != null && EMISORES.contains(iss.toString()));
        JwtClaimValidator<Object> audience = new JwtClaimValidator<>(JwtClaimNames.AUD,
                aud -> aud instanceof Collection<?> list ? list.contains(clientId) : clientId.equals(aud));
        return new DelegatingOAuth2TokenValidator<>(new JwtTimestampValidator(), issuer, audience);
    }

    /**
     * @throws GoogleSignInRejectedException
     *             con {@code GOOGLE_TOKEN_INVALID} si el token no es de Google para nosotros o no es de este
     *             intento, y con {@code GOOGLE_EMAIL_UNVERIFIED} si no trae un correo verificado
     */
    public GoogleIdentity verify(String idToken, String nonce) {
        if (!StringUtils.hasText(idToken) || !StringUtils.hasText(nonce)) {
            throw new GoogleSignInRejectedException(ErrorCode.GOOGLE_TOKEN_INVALID);
        }
        Jwt jwt;
        try {
            jwt = decoder.decode(idToken);
        } catch (JwtException e) {
            throw new GoogleSignInRejectedException(ErrorCode.GOOGLE_TOKEN_INVALID);
        }
        if (!nonce.equals(jwt.getClaimAsString("nonce"))) {
            throw new GoogleSignInRejectedException(ErrorCode.GOOGLE_TOKEN_INVALID);
        }
        String email = jwt.getClaimAsString("email");
        Object verifiedOnly = jwt.getClaims().get("email_verified");
        // Google lo manda como booleano; se acepta también la cadena por si algún flujo lo serializa así.
        boolean emailVerified = Boolean.TRUE.equals(verifiedOnly) || "true".equals(verifiedOnly);
        if (!StringUtils.hasText(email) || !emailVerified) {
            throw new GoogleSignInRejectedException(ErrorCode.GOOGLE_EMAIL_UNVERIFIED);
        }
        // Lo último, cuando ya se sabe que el token es bueno: si no, cualquiera llenaría el registro de basura.
        if (!consumed.primerUso(identifier(jwt), jwt.getExpiresAt())) {
            throw new GoogleSignInRejectedException(ErrorCode.GOOGLE_TOKEN_INVALID);
        }
        return new GoogleIdentity(email, jwt.getClaimAsString("given_name"), jwt.getClaimAsString("family_name"));
    }

    /**
     * Qué token es, sacado de su CONTENIDO verificado y no de su texto: la firma en base64url admite varias
     * escrituras que decodifican igual, y la misma credencial reescrita pasaría por otra distinta. Google pone
     * {@code jti}; si faltara, el emisor, la cuenta, el momento de emisión y el testigo la identifican igual.
     */
    private static String identifier(Jwt jwt) {
        String jti = jwt.getId();
        if (StringUtils.hasText(jti)) {
            return "jti:" + jti;
        }
        return "iss:" + jwt.getClaimAsString(JwtClaimNames.ISS) + "|sub:" + jwt.getSubject() + "|iat:"
                + jwt.getIssuedAt() + "|nonce:" + jwt.getClaimAsString("nonce");
    }
}
