package com.nx036.dropshipping.identity.infrastructure.security;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.text.ParseException;
import java.time.Instant;

/** Un decodificador que da por buena la firma: en las pruebas del filtro interesa qué hace DESPUÉS de verificar. */
final class TestTokens {

    static final JwtDecoder SIGNED = token -> {
        try {
            JWTClaimsSet claims = PlainJWT.parse(token).getJWTClaimsSet();
            return Jwt.withTokenValue(token).header("alg", "none").issuedAt(Instant.now())
                    .claims(c -> c.putAll(claims.getClaims())).build();
        } catch (ParseException e) {
            throw new JwtException("ilegible", e);
        }
    };

    private TestTokens() {
    }
}
