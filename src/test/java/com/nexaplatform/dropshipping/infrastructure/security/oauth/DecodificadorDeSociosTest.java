package com.nexaplatform.dropshipping.infrastructure.security.oauth;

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

class DecodificadorDeSociosTest {

    private static final String EMISOR = "http://emisor.example";
    private static JWKSource<SecurityContext> claves;
    private static String testigo;

    @BeforeAll
    static void firma() throws Exception {
        RSAKey clave = new RSAKeyGenerator(2048).keyID("k").generate();
        claves = new ImmutableJWKSet<>(new JWKSet(clave));
        testigo = new NimbusJwtEncoder(claves).encode(JwtEncoderParameters.from(JwtClaimsSet.builder().issuer(EMISOR)
                .subject("socio").issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build()))
                .getTokenValue();
    }

    @Test
    @DisplayName("un testigo de socio revocado no pasa del decodificador")
    void revocado() {
        JwtRevocationService revocacion = mock(JwtRevocationService.class);
        when(revocacion.isStillValid(eq("socio"), anyLong())).thenReturn(false);

        assertThatThrownBy(() -> ResourceServerConfig.partnerJwtDecoder(claves, revocacion, EMISOR).decode(testigo))
                .isInstanceOf(JwtValidationException.class).hasMessageContaining("revoked");
    }

    @Test
    @DisplayName("sin revocación, pasa")
    void vigente() {
        JwtRevocationService revocacion = mock(JwtRevocationService.class);
        when(revocacion.isStillValid(eq("socio"), anyLong())).thenReturn(true);

        assertThat(ResourceServerConfig.partnerJwtDecoder(claves, revocacion, EMISOR).decode(testigo).getSubject())
                .isEqualTo("socio");
    }
}
