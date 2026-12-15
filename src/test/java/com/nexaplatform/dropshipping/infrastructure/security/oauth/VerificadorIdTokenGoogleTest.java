package com.nexaplatform.dropshipping.infrastructure.security.oauth;

import com.nexaplatform.dropshipping.api.exception.AccesoConGoogleRechazadoException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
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
class VerificadorIdTokenGoogleTest {

    private static final String CLIENTE_WEB = "1234-web.apps.googleusercontent.com";
    private static final String TESTIGO = "testigo-del-intento";

    /** Generar un par RSA cuesta ~0,7 s: se hace una vez por clase, no por prueba. */
    private static final KeyPair DE_GOOGLE = par();
    private static final KeyPair AJENA = par();

    private final VerificadorIdTokenGoogle verificador = new VerificadorIdTokenGoogle(
            NimbusJwtDecoder.withPublicKey((RSAPublicKey) DE_GOOGLE.getPublic()).build(), CLIENTE_WEB,
            new IdTokensDeGoogleConsumidos(null));

    private static KeyPair par() {
        try {
            KeyPairGenerator generador = KeyPairGenerator.getInstance("RSA");
            generador.initialize(2048);
            return generador.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JWTClaimsSet.Builder base() {
        Instant ahora = Instant.now();
        return new JWTClaimsSet.Builder().issuer("https://accounts.google.com").audience(CLIENTE_WEB).subject("1098765")
                .issueTime(Date.from(ahora)).expirationTime(Date.from(ahora.plusSeconds(3600))).claim("nonce", TESTIGO)
                .claim("email", "ana@example.com").claim("email_verified", true).claim("given_name", "Ana")
                .claim("family_name", "López");
    }

    private static String firmar(KeyPair clave, JWSHeader cabecera, Consumer<JWTClaimsSet.Builder> cambios) {
        JWTClaimsSet.Builder claims = base();
        cambios.accept(claims);
        try {
            SignedJWT jwt = new SignedJWT(cabecera, claims.build());
            jwt.sign(new RSASSASigner(clave.getPrivate()));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String firmar(JWSHeader cabecera, Consumer<JWTClaimsSet.Builder> cambios) {
        return firmar(DE_GOOGLE, cabecera, cambios);
    }

    private static String token(KeyPair clave, Consumer<JWTClaimsSet.Builder> cambios) {
        return firmar(clave, new JWSHeader(JWSAlgorithm.RS256), cambios);
    }

    private static String token(Consumer<JWTClaimsSet.Builder> cambios) {
        return token(DE_GOOGLE, cambios);
    }

    private void rechaza(String idToken, String testigo, ErrorCode motivo) {
        assertThatThrownBy(() -> verificador.verifica(idToken, testigo))
                .isInstanceOf(AccesoConGoogleRechazadoException.class)
                .satisfies(e -> assertThat(((AccesoConGoogleRechazadoException) e).getCodigo()).isEqualTo(motivo));
    }

    @Test
    void un_token_de_google_para_nosotros_y_este_intento_devuelve_la_identidad() {
        VerificadorIdTokenGoogle.IdentidadGoogle identidad = verificador.verifica(token(c -> {
        }), TESTIGO);

        assertThat(identidad.email()).isEqualTo("ana@example.com");
        assertThat(identidad.nombre()).isEqualTo("Ana");
        assertThat(identidad.apellido()).isEqualTo("López");
    }

    @Test
    void el_emisor_sin_esquema_tambien_es_de_google() {
        assertThat(verificador.verifica(token(c -> c.issuer("accounts.google.com")), TESTIGO).email())
                .isEqualTo("ana@example.com");
    }

    @Test
    void email_verified_como_cadena_tambien_vale() {
        assertThat(verificador.verifica(token(c -> c.claim("email_verified", "true")), TESTIGO).email())
                .isEqualTo("ana@example.com");
    }

    @Test
    void un_token_firmado_con_otra_clave_no_entra() {
        // Cualquiera puede fabricar un JWT con el correo de otra persona; lo que no puede es firmarlo como Google.
        rechaza(token(AJENA, c -> {
        }), TESTIGO, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void un_token_emitido_para_otra_aplicacion_no_entra() {
        // Sin esta regla, cualquier app con «Acceder con Google» podría reenviarnos el token de sus usuarios y
        // entrar en sus cuentas de NX036.
        rechaza(token(c -> c.audience("otra-app.apps.googleusercontent.com")), TESTIGO, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void un_token_de_otro_emisor_no_entra() {
        rechaza(token(c -> c.issuer("https://evil.example.com")), TESTIGO, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void un_token_caducado_no_entra() {
        Instant hace = Instant.now().minusSeconds(7200);
        rechaza(token(c -> c.issueTime(Date.from(hace)).expirationTime(Date.from(hace.plusSeconds(3600)))), TESTIGO,
                ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void el_mismo_token_no_abre_una_segunda_sesion() {
        // El testigo viaja dentro del token: quien se hiciera con uno lo tendría también. Lo que impide
        // repetirlo es no aceptarlo dos veces.
        String idToken = token(c -> {
        });
        verificador.verifica(idToken, TESTIGO);

        rechaza(idToken, TESTIGO, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void el_mismo_token_escrito_de_otra_forma_tampoco_abre_otra_sesion() {
        // Mismo contenido con otra cabecera: el texto cambia, la credencial es la misma. Si el registro mirara el
        // texto, bastaría con reescribirlo para repetir el acceso.
        Instant ahora = Instant.now();
        String primero = token(c -> c.issueTime(Date.from(ahora)).jwtID("jti-1"));
        verificador.verifica(primero, TESTIGO);

        String reescrito = firmar(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build(),
                c -> c.issueTime(Date.from(ahora)).jwtID("jti-1"));
        assertThat(reescrito).isNotEqualTo(primero);
        rechaza(reescrito, TESTIGO, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void sin_jti_lo_identifican_la_cuenta_la_emision_y_el_testigo() {
        Instant ahora = Instant.now();
        verificador.verifica(token(c -> c.issueTime(Date.from(ahora))), TESTIGO);

        rechaza(firmar(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build(),
                c -> c.issueTime(Date.from(ahora))), TESTIGO, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void un_token_rechazado_no_gasta_su_uso() {
        // Si el primer intento falla (otro testigo), el token bueno con su testigo sigue entrando.
        String idToken = token(c -> {
        });
        rechaza(idToken, "otro-testigo", ErrorCode.GOOGLE_TOKEN_INVALID);

        assertThat(verificador.verifica(idToken, TESTIGO).email()).isEqualTo("ana@example.com");
    }

    @Test
    void un_token_de_otro_intento_no_entra() {
        // Un token interceptado lleva el testigo de SU intento; reenviarlo en otro no sirve.
        rechaza(token(c -> {
        }), "otro-testigo", ErrorCode.GOOGLE_TOKEN_INVALID);
        rechaza(token(c -> c.claim("nonce", null)), TESTIGO, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void sin_token_o_sin_testigo_no_hay_nada_que_comprobar() {
        rechaza("", TESTIGO, ErrorCode.GOOGLE_TOKEN_INVALID);
        rechaza(token(c -> {
        }), " ", ErrorCode.GOOGLE_TOKEN_INVALID);
        rechaza("esto.no.es-un-jwt", TESTIGO, ErrorCode.GOOGLE_TOKEN_INVALID);
    }

    @Test
    void un_correo_sin_verificar_no_entra() {
        // Las cuentas se casan por correo: uno sin verificar podría ser el de otra persona.
        rechaza(token(c -> c.claim("email_verified", false)), TESTIGO, ErrorCode.GOOGLE_EMAIL_UNVERIFIED);
        rechaza(token(c -> c.claim("email_verified", null)), TESTIGO, ErrorCode.GOOGLE_EMAIL_UNVERIFIED);
    }

    @Test
    void sin_correo_no_entra() {
        rechaza(token(c -> c.claim("email", null)), TESTIGO, ErrorCode.GOOGLE_EMAIL_UNVERIFIED);
    }

    @Test
    void sin_cliente_web_configurado_no_arranca() {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) DE_GOOGLE.getPublic()).build();
        assertThatThrownBy(() -> new VerificadorIdTokenGoogle(decoder, " ", new IdTokensDeGoogleConsumidos(null)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
