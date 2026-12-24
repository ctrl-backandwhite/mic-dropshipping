package com.nx036.dropshipping.identity.infrastructure.security.oauth;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.OAuth2AuthorizationServerConfiguration;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
public class ResourceServerConfig {

    /**
     * Chain for partner-facing API: stateless JWT bearer tokens, scope-based authorization.
     * Incluye un filtro de revocación que rechaza tokens emitidos antes de un cambio
     * de plan o de la eliminación de la credencial.
     *
     * <p>SPRING_CSRF_PROTECTION_DISABLED es falso positivo aquí por el mismo motivo que en
     * {@code BffSecurityConfig}: {@link SessionCreationPolicy#STATELESS} hace que Spring Security cambie el
     * {@code SecurityContextRepository} de la cadena por uno que no toca la {@code HttpSession}, así que un
     * {@code JSESSIONID} no autentica nada. Además el consumidor es servidor-a-servidor (integraciones de
     * partner con {@code client_credentials}), no un navegador con cookies: no existe el escenario de
     * «víctima con sesión abierta» que CSRF necesita.
     *
     * <p>SEGURIDAD: el decoder VALIDA el {@code iss} (issuer) contra el issuer de ESTE entorno
     * ({@code nexadrop.oauth.issuer}). Así un token emitido en DES no se acepta en PRE (ni al revés):
     * los tokens quedan ligados a su entorno y no se pueden cruzar. Antes usaba el decoder por defecto,
     * que solo comprobaba la firma y permitía el cruce entre entornos.
     */
    @Bean
    @Order(1)
    public SecurityFilterChain partnerApiFilterChain(HttpSecurity http, JwtRevocationFilter revocationFilter,
            JWKSource<SecurityContext> jwkSource, JwtRevocationService revocationService,
            @Value("${nexadrop.oauth.issuer}") String issuer) {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        JwtGrantedAuthoritiesConverter authoritiesConverter = new JwtGrantedAuthoritiesConverter();
        authoritiesConverter.setAuthoritiesClaimName("scope");
        authoritiesConverter.setAuthorityPrefix("SCOPE_");
        converter.setJwtGrantedAuthoritiesConverter(authoritiesConverter);

        NimbusJwtDecoder decoder = partnerJwtDecoder(jwkSource, revocationService, issuer);

        http.securityMatcher("/api/v1/partner/**")// NOSONAR java:S4502 — API de partners con token Bearer: sin cookies de sesión, CSRF no aplica.
                .csrf(csrf -> csrf.disable()).cors(Customizer.withDefaults()) // NOSONAR java:S4502 — API de partners con Bearer
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(revocationFilter, UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(reg -> reg.requestMatchers("/api/v1/partner/catalog/**")
                        .hasAuthority("SCOPE_catalog.read").requestMatchers("/api/v1/partner/orders/**")
                        .hasAuthority("SCOPE_orders.write").requestMatchers("/api/v1/partner/shop/**")
                        .hasAuthority("SCOPE_shop.sync").anyRequest().authenticated())
                .oauth2ResourceServer(
                        oauth -> oauth.jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(converter)));

        return http.build();
    }

    /**
     * La revocación se comprueba TAMBIÉN aquí, y no solo en {@link JwtRevocationFilter}: el filtro decide por la ruta
     * y el decodificador ve todo testigo que llegue a autenticar algo.
     */
    static NimbusJwtDecoder partnerJwtDecoder(JWKSource<SecurityContext> jwkSource, JwtRevocationService revocation,
            String issuer) {
        NimbusJwtDecoder decoder = (NimbusJwtDecoder) OAuth2AuthorizationServerConfiguration.jwtDecoder(jwkSource);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer),
                new SubjectRevocation(revocation)));
        return decoder;
    }
}
