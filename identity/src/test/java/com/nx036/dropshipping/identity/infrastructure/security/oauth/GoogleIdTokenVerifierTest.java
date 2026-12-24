package com.nx036.dropshipping.identity.infrastructure.security.oauth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.identity.api.exception.GoogleSignInRejectedException;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * El ID token del selector nativo de Android es lo ÚNICO que separa a un desconocido de la cuenta de otra
 * persona: cada regla que aquí se salte es una forma de entrar en una cuenta ajena.
 */
class GoogleIdTokenVerifierTest {

    private static final String WEB_CLIENT = "1234-web.apps.googleusercontent.com";
    private static final String TOKEN = "testigo-del-intento";

    /** Generar un par RSA cuesta ~0,7 s: se hace una vez por clase, no por prueba. */
    private static final KeyPair DE_GOOGLE = par();
    private static final KeyPair FOREIGN = par();

    private final GoogleIdTokenVerifier verifier = new GoogleIdTokenVerifier(
            NimbusJwtDecoder.withPublicKey((RSAPublicKey) DE_GOOGLE.getPublic()).build(), WEB_CLIENT,
            new ConsumedGoogleIdTokens(null));

    private static KeyPair par() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JWTClaimsSet.Builder base() {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder().issuer("https://accounts.google.com").audience(WEB_CLIENT).subject("1098765")
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(3600))).claim("nonce", TOKEN)
                .claim("email", "ana@example.com").claim("email_verified", true).claim("given_name", "Ana")
                .claim("family_name", "López");
    }

    private static String sign(KeyPair clave, JWSHeader header, Consumer<JWTClaimsSet.Builder> changes) {
        JWTClaimsSet.Builder claims = base();
        changes.accept(claims);
        try {
            SignedJWT jwt = new SignedJWT(header, claims.build());
            jwt.sign(new RSASSASigner(clave.getPrivate()));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sign(JWSHeader header, Consumer<JWTClaimsSet.Builder> changes) {
        return sign(DE_GOOGLE, header, changes);
    }

    private static String token(KeyPair clave, Consumer<JWTClaimsSet.Builder> changes) {
        return sign(clave, new JWSHeader(JWSAlgorithm.RS256), changes);
    }

    private static String token(Consumer<JWTClaimsSet.Builder> changes) {
        return token(DE_GOOGLE, changes);
    }

    private void rechaza(String idToken, String token, ErrorCode reason) {
        assertThatThrownBy(() -> verifier.verifica(idToken, token)).isInstanceOf(GoogleSignInRejectedException.class)
                .satisfies(e -> assertThat(((GoogleSignInRejectedException) e).getCodigo()).isEqualTo(reason));
    }

    @Test
    void a_google_token_for_us_and_this_attempt_returns_the_identity() {
        GoogleIdTokenVerifier.GoogleIdentity identity = verifier.verifica(token(c -> {
        }), TOKEN);

        assertThat(identity.email()).isEqualTo("ana@example.com");
        assertThat(identity.name()).isEqualTo("Ana");
        assertThat(identity.lastName()).isEqualTo("López");
    }

    @Test
    void the_issuer_without_scheme_is_also_google() {
        assertThat(verifier.verifica(token(c -> c.issuer("accounts.google.com")), TOKEN).email())
                .isEqualTo("ana@example.com");
    }

    @Test
    void email_verified_as_a_string_is_also_valid() {
        assertThat(verifier.verifica(token(c -> c.claim("email_verified", "true")), TOKEN).email())
                .isEqualTo("ana@example.com");
    }

    @Test
    void a_token_signed_with_another_key_does_not_get_in() {
        // Cualquiera puede fabricar un JWT con el correo de otra persona; lo que no puede es firmarlo como Google.
        rechaza(token(FOREIGN, c -> {
        }), TOKEN, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void a_token_issued_for_another_application_does_not_get_in() {
        // Sin esta regla, cualquier app con «Acceder con Google» podría reenviarnos el token de sus usuarios y
        // entrar en sus cuentas de NX036.
        rechaza(token(c -> c.audience("otra-app.apps.googleusercontent.com")), TOKEN, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void a_token_from_another_issuer_does_not_get_in() {
        rechaza(token(c -> c.issuer("https://evil.example.com")), TOKEN, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void an_expired_token_does_not_get_in() {
        Instant issuedLongAgo = Instant.now().minusSeconds(7200);
        rechaza(token(
                c -> c.issueTime(Date.from(issuedLongAgo)).expirationTime(Date.from(issuedLongAgo.plusSeconds(3600)))),
                TOKEN, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void the_same_token_does_not_open_a_second_session() {
        // El testigo viaja dentro del token: quien se hiciera con uno lo tendría también. Lo que impide
        // repetirlo es no aceptarlo dos veces.
        String idToken = token(c -> {
        });
        verifier.verifica(idToken, TOKEN);

        rechaza(idToken, TOKEN, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void the_same_token_written_differently_opens_no_other_session_either() {
        // Mismo contenido con otra cabecera: el texto cambia, la credencial es la misma. Si el registro mirara el
        // texto, bastaría con reescribirlo para repetir el acceso.
        Instant now = Instant.now();
        String primero = token(c -> c.issueTime(Date.from(now)).jwtID("jti-1"));
        verifier.verifica(primero, TOKEN);

        String rewritten = sign(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build(),
                c -> c.issueTime(Date.from(now)).jwtID("jti-1"));
        assertThat(rewritten).isNotEqualTo(primero);
        rechaza(rewritten, TOKEN, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void without_jti_it_is_identified_by_account_issue_time_and_nonce() {
        Instant now = Instant.now();
        verifier.verifica(token(c -> c.issueTime(Date.from(now))), TOKEN);

        rechaza(sign(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build(),
                c -> c.issueTime(Date.from(now))), TOKEN, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void a_rejected_token_does_not_consume_its_use() {
        // Si el primer intento falla (otro testigo), el token bueno con su testigo sigue entrando.
        String idToken = token(c -> {
        });
        rechaza(idToken, "otro-testigo", ErrorCode.GOOGLE_TOKEN_INVALID);

        assertThat(verifier.verifica(idToken, TOKEN).email()).isEqualTo("ana@example.com");
    }

    @Test
    void a_token_from_another_attempt_does_not_get_in() {
        // Un token interceptado lleva el testigo de SU intento; reenviarlo en otro no sirve.
        rechaza(token(c -> {
        }), "otro-testigo", ErrorCode.GOOGLE_TOKEN_INVALID);
        rechaza(token(c -> c.claim("nonce", null)), TOKEN, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void without_token_or_nonce_there_is_nothing_to_check() {
        rechaza("", TOKEN, ErrorCode.GOOGLE_TOKEN_INVALID);
        rechaza(token(c -> {
        }), " ", ErrorCode.GOOGLE_TOKEN_INVALID);
        rechaza("esto.no.es-un-jwt", TOKEN, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void an_unverified_email_does_not_get_in() {
        // Las cuentas se casan por correo: uno sin verificar podría ser el de otra persona.
        rechaza(token(c -> c.claim("email_verified", false)), TOKEN, ErrorCode.GOOGLE_EMAIL_UNVERIFIED);
        rechaza(token(c -> c.claim("email_verified", null)), TOKEN, ErrorCode.GOOGLE_EMAIL_UNVERIFIED);
    }

    @Test
    void without_email_it_does_not_get_in() {
        rechaza(token(c -> c.claim("email", null)), TOKEN, ErrorCode.GOOGLE_EMAIL_UNVERIFIED);
    }

    @Test
    void without_a_configured_web_client_it_does_not_start() {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) DE_GOOGLE.getPublic()).build();
        assertThatThrownBy(() -> new GoogleIdTokenVerifier(decoder, " ", new ConsumedGoogleIdTokens(null)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
