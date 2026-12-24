package com.nx036.dropshipping.identity.infrastructure.security.oauth;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PartnerDecoderTest {

    private static final String ISSUER = "http://emisor.example";
    private static JWKSource<SecurityContext> keys;
    private static String token;

    @BeforeAll
    static void firma() throws Exception {
        RSAKey clave = new RSAKeyGenerator(2048).keyID("k").generate();
        keys = new ImmutableJWKSet<>(new JWKSet(clave));
        token = new NimbusJwtEncoder(keys).encode(JwtEncoderParameters.from(JwtClaimsSet.builder().issuer(ISSUER)
                .subject("socio").issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build()))
                .getTokenValue();
    }

    @Test
    @DisplayName("un testigo de socio revocado no pasa del decodificador")
    void revoked() {
        JwtRevocationService revocation = mock(JwtRevocationService.class);
        when(revocation.isStillValid(eq("socio"), anyLong())).thenReturn(false);

        assertThatThrownBy(() -> ResourceServerConfig.partnerJwtDecoder(keys, revocation, ISSUER).decode(token))
                .isInstanceOf(JwtValidationException.class).hasMessageContaining("revoked");
    }

    @Test
    @DisplayName("sin revocación, pasa")
    void inForce() {
        JwtRevocationService revocation = mock(JwtRevocationService.class);
        when(revocation.isStillValid(eq("socio"), anyLong())).thenReturn(true);

        assertThat(ResourceServerConfig.partnerJwtDecoder(keys, revocation, ISSUER).decode(token).getSubject())
                .isEqualTo("socio");
    }
}
