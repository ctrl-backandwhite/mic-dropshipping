package com.nexaplatform.dropshipping.infrastructure.security.jwt;

import com.nexaplatform.dropshipping.infrastructure.security.jwk.JwkKeyService;
import com.nexaplatform.dropshipping.infrastructure.security.oauth.JwtRevocationService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.UUID;

/**
 * Emite y valida los JWT de USUARIO usados por el SPA (auth Bearer, sin cookies).
 *
 * <p>Firma con el mismo {@code JWKSource} RSA del authorization server (rotado por
 * {@code JwkKeyService}) — así el {@link JwtDecoder} compartido valida estos tokens.
 * Emite dos tokens:
 * <ul>
 *   <li><b>access</b> (claim {@code typ=access}, TTL 60 min): lleva {@code sub}=userId,
 *       {@code email}, {@code role} y {@code authorities} (p.ej. {@code ROLE_ADMIN}).</li>
 *   <li><b>refresh</b> (claim {@code typ=refresh}, TTL 14 días): solo {@code sub}; se canjea
 *       en {@code /api/auth/refresh} por un nuevo par.</li>
 * </ul>
 * El logout llama a {@link #revokeAll(String)} (revocación por {@code sub} en Redis vía
 * {@link JwtRevocationService}); el refresh comprueba esa revocación antes de renovar.
 */
@Service
@RequiredArgsConstructor
public class UserTokenService {

    /** Claim con el dispositivo (fila de {@code user_session}) para el que se emitió el testigo. */
    public static final String DISPOSITIVO = "sid";

    private static final Duration ACCESS_TTL = Duration.ofMinutes(60);
    private static final Duration REFRESH_TTL = Duration.ofDays(14);

    private final JwtEncoder jwtEncoder;
    private final JwtDecoder jwtDecoder;
    private final JwtRevocationService revocationService;
    private final JwkKeyService jwkKeyService;

    @Value("${nexadrop.oauth.issuer}")
    private String issuer;

    /** Par de tokens emitido al hacer login o refresh. */
    public record Tokens(String accessToken, String refreshToken, long expiresInSeconds) {
    }

    /** Lo que dice un refresco válido: de quién es y desde qué dispositivo (nulo en los emitidos antes del 22-dic). */
    public record Refresco(UUID userId, UUID dispositivo) {
    }

    /**
     * Emite un nuevo par access+refresh para el usuario autenticado.
     *
     * <p>{@code dispositivo} es la fila de {@code user_session} y viaja como {@link #DISPOSITIVO} en los dos testigos.
     * Es lo que permite cerrar UN dispositivo: antes se reconocía por la cookie o la cabecera que mandaba el propio
     * cliente, y a uno revocado le bastaba con dejar de mandarla para seguir dentro.
     */
    public Tokens issue(UUID userId, String email, String role, Collection<String> authorities, UUID dispositivo) {
        Instant now = Instant.now();
        JwtClaimsSet access = JwtClaimsSet.builder().issuer(issuer).issuedAt(now).expiresAt(now.plus(ACCESS_TTL))
                .subject(userId.toString()).claim("email", email).claim("role", role)
                .claim("authorities", new ArrayList<>(authorities)).claim("typ", "access")
                .claim(DISPOSITIVO, dispositivo.toString()).build();
        // `jti` único por refresh → permite detectar reuso (rotación) en /api/auth/refresh.
        JwtClaimsSet refresh = JwtClaimsSet.builder().issuer(issuer).issuedAt(now).expiresAt(now.plus(REFRESH_TTL))
                .subject(userId.toString()).id(UUID.randomUUID().toString()).claim("typ", "refresh")
                .claim(DISPOSITIVO, dispositivo.toString()).build();
        // Firmar indicando el `kid` de la clave ACTIVA: tras una rotación hay >1 clave en el
        // JWKSource (las viejas siguen para validar) y, sin `kid`, el encoder no sabe cuál usar.
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(jwkKeyService.activeKid()).build();
        String accessToken = jwtEncoder.encode(JwtEncoderParameters.from(header, access)).getTokenValue();
        String refreshToken = jwtEncoder.encode(JwtEncoderParameters.from(header, refresh)).getTokenValue();
        return new Tokens(accessToken, refreshToken, ACCESS_TTL.toSeconds());
    }

    /**
     * Valida un refresh token (firma, expiración, tipo, revocación) y lo CONSUME (rotación):
     * cada refresh es de un solo uso. Si llega un refresh ya canjeado (mismo {@code jti}),
     * se asume robo → se revocan TODOS los tokens del sujeto y se rechaza. Lanza {@link BadCredentialsException} si algo no cuadra.
     */
    public Refresco validateAndRotate(String refreshToken) {
        Jwt jwt = decodifica(refreshToken);
        // Detección de reuso: el jti solo puede canjearse una vez. Si ya estaba consumido,
        // es un refresh robado reutilizado → "panic": revoca todo el sujeto (cierra la sesión
        // del atacante y del usuario legítimo, que tendrá que volver a entrar).
        if (!revocationService.consumeRefreshJti(jwt.getId())) {
            revocationService.revokeAllForClient(jwt.getSubject());
            throw new BadCredentialsException("Refresh token reuse detected");
        }
        return refresco(jwt);
    }

    /**
     * Valida un refresco SIN consumirlo. Solo para el que guarda el propio servidor ({@code SesionWebService}): no viaja
     * nunca, así que no hay reuso que detectar.
     */
    public Refresco valida(String refreshToken) {
        return refresco(decodifica(refreshToken));
    }

    private static Refresco refresco(Jwt jwt) {
        String dispositivo = jwt.getClaimAsString(DISPOSITIVO);
        return new Refresco(UUID.fromString(jwt.getSubject()),
                dispositivo == null ? null : UUID.fromString(dispositivo));
    }

    /** Firma, caducidad, tipo y revocación. */
    private Jwt decodifica(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new BadCredentialsException("Missing refresh token");
        }
        Jwt jwt;
        try {
            jwt = jwtDecoder.decode(refreshToken);
        } catch (JwtException e) {
            throw new BadCredentialsException("Invalid or expired refresh token");
        }
        if (!"refresh".equals(jwt.getClaimAsString("typ"))) {
            throw new BadCredentialsException("Not a refresh token");
        }
        long issuedAt = jwt.getIssuedAt() != null ? jwt.getIssuedAt().getEpochSecond() : 0L;
        if (!revocationService.isStillValid(jwt.getSubject(), issuedAt)) {
            throw new BadCredentialsException("Refresh token revoked");
        }
        return jwt;
    }

    /** Revoca todos los tokens del usuario (logout). Efecto inmediato sobre access y refresh. */
    public void revokeAll(String subject) {
        revocationService.revokeAllForClient(subject);
    }

    /** El dispositivo que va firmado en el testigo de quien llama, o {@code null} si se emitió sin él. */
    public static UUID dispositivoDe(Authentication autenticacion) {
        String dispositivo = autenticacion instanceof JwtAuthenticationToken jwt
                ? jwt.getToken().getClaimAsString(DISPOSITIVO)
                : null;
        return dispositivo == null ? null : UUID.fromString(dispositivo);
    }
}
