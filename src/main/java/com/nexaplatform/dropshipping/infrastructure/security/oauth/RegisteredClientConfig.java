package com.nexaplatform.dropshipping.infrastructure.security.oauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CustomerSubscriptionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CustomerSubscriptionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Configuration
public class RegisteredClientConfig {

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.
    private static final String SANDBOX = "sandbox";
    private static final String PAID_CLIENT = "demo-partner-paid";
    /** Secreto de partner por defecto del yml: nunca debe usarse en un entorno real. */
    private static final String DEFAULT_PARTNER_SECRET = "dev-partner-secret-change-me";

    @Value("${nexadrop.oauth.partner-api.default-secret}")
    private String partnerSecret;

    @Value("${nexadrop.oauth.partner-api.paid-secret:}")
    private String paidSecret;

    private final PasswordEncoder passwordEncoder;
    private final RegisteredClientRepository repo;
    private final Environment environment;
    private final JdbcTemplate jdbc;

    public RegisteredClientConfig(PasswordEncoder passwordEncoder, RegisteredClientRepository repo,
            Environment environment, JdbcTemplate jdbc) {
        this.passwordEncoder = passwordEncoder;
        this.repo = repo;
        this.environment = environment;
        this.jdbc = jdbc;
    }

    @Bean
    public static RegisteredClientRepository registeredClientRepository(JdbcTemplate jdbc) {
        return new JdbcRegisteredClientRepository(jdbc);
    }

    @Bean
    public static OAuth2AuthorizationService authorizationService(JdbcTemplate jdbc, RegisteredClientRepository repo) {
        return new JdbcOAuth2AuthorizationService(jdbc, repo);
    }

    @Bean
    public static OAuth2AuthorizationConsentService authorizationConsentService(JdbcTemplate jdbc,
            RegisteredClientRepository repo) {
        return new JdbcOAuth2AuthorizationConsentService(jdbc, repo);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seedClients(ApplicationReadyEvent event) {
        // NOTA: los antiguos clientes SPA admin/storefront (authorization_code + PKCE) se
        // eliminaron al migrar el login del SPA a token Bearer propio (/api/auth/login).
        // El authorization server solo conserva el flujo partner (client_credentials).

        // FAIL-CLOSED: en un entorno real (pro/pre) NO se puede arrancar con el secreto de partner por
        // defecto ('dev-partner-secret-change-me'), o cualquiera obtendría un token con scopes de la API
        // de integración usando una credencial pública. Se exige definir PARTNER_DEFAULT_SECRET.
        if (environment.acceptsProfiles(Profiles.of("pro", "pre")) && DEFAULT_PARTNER_SECRET.equals(partnerSecret)) {
            throw new IllegalStateException("El secreto del cliente OAuth de partners es el valor por defecto "
                    + "en un entorno pro/pre. Define PARTNER_DEFAULT_SECRET con un secreto único antes de arrancar.");
        }

        // Free / sandbox tier — 1 req/min. UPSERT: re-aplicamos settings y TTL si ya existe.
        upsertPartnerClient("demo-partner", "Demo Partner — Sandbox / Free (server-to-server)", partnerSecret, SANDBOX);

        siembraElDePago();
    }

    /**
     * El de pago (5 req/min) tiene su PROPIO secreto: antes era el de sandbox con {@code -paid}, así que quien tenía
     * uno tenía los dos. Sin secreto propio no se registra, y la fila que quedara con el derivado se borra.
     */
    private void siembraElDePago() {
        if (paidSecret == null || paidSecret.isBlank()) {
            jdbc.update("DELETE FROM oauth2_registered_client WHERE client_id = ?", PAID_CLIENT);
            return;
        }
        boolean deducible = paidSecret.equals(partnerSecret) || paidSecret.equals(partnerSecret + "-paid");
        if (deducible && environment.acceptsProfiles(Profiles.of("pro", "pre"))) {
            throw new IllegalStateException("PARTNER_PAID_SECRET no puede deducirse del de sandbox en un entorno "
                    + "pro/pre. Define un secreto propio o déjalo vacío.");
        }
        upsertPartnerClient(PAID_CLIENT, "Demo Partner — Paid (server-to-server)", paidSecret, "paid");
    }

    /** Crea o actualiza el RegisteredClient. Idempotente — corrige TTL/plan en reinicio. */
    private void upsertPartnerClient(String clientId, String clientName, String rawSecret, String plan) {
        // Sin secreto configurado no se siembra el cliente: registrarlo con un secreto vacío dejaría la
        // API de partners abierta con una credencial trivial. Mejor no arrancar que arrancar inseguro.
        if (rawSecret == null || rawSecret.isBlank()) {
            throw new IllegalStateException("Falta nexadrop.oauth.partner-api.default-secret: no se puede "
                    + "registrar el cliente OAuth " + clientId);
        }
        RegisteredClient existing = repo.findByClientId(clientId);
        String internalId = existing != null ? existing.getId() : UUID.randomUUID().toString();
        // El contrato de PasswordEncoder no garantiza un resultado no nulo: un encoder que devolviera
        // null registraría el cliente SIN secreto, la misma credencial trivial que evita el guard de arriba.
        String encodedSecret = passwordEncoder.encode(rawSecret);
        if (encodedSecret == null) {
            throw new IllegalStateException(
                    "El codificador devolvió un secreto nulo para el cliente OAuth " + clientId);
        }
        repo.save(RegisteredClient.withId(internalId).clientId(clientId).clientName(clientName)
                .clientSecret(encodedSecret).clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS).scope("catalog.read")
                .scope("orders.write").scope("shop.sync")
                .clientSettings(ClientSettings.builder().setting("nexadrop.plan", plan).build())
                .tokenSettings(TokenSettings.builder().accessTokenTimeToLive(Duration.ofHours(12)).build()).build());
    }

    /**
     * Añade los claims `plan`, `owner_user_id` y `plan_code` al JWT del partner.
     *
     * Orden de resolución del plan (primer match gana):
     *   1. Setting explícito `nexadrop.plan` en RegisteredClient (override manual)
     *   2. Suscripción ACTIVE/TRIALING del owner_user_id linkeado (vía setting
     *      `nexadrop.owner_user_id`) → mapeo de plan.code a tier
     *   3. SANDBOX por defecto
     *
     * Mapeo plan.code → tier:
     *   FREE → sandbox
     *   STARTER, PRO, ENTERPRISE → paid
     *
     * El RateLimitFilter consume `plan` para aplicar 1/min (sandbox) o 5/min (paid).
     */
    @Bean
    public OAuth2TokenCustomizer<JwtEncodingContext> partnerPlanClaimCustomizer(
            CustomerSubscriptionRepository subsRepo) {
        return context -> {
            if (!"access_token".equals(context.getTokenType().getValue()))
                return;
            PartnerPlan plan = resolvePartnerPlan(context.getRegisteredClient().getClientSettings(), subsRepo);
            context.getClaims().claim("plan", plan.tier());
            if (plan.planCode() != null)
                context.getClaims().claim("plan_code", plan.planCode());
            if (plan.ownerUserId() != null)
                context.getClaims().claim("owner_user_id", plan.ownerUserId().toString());
        };
    }

    /** Plan resuelto para el JWT del partner: tier de cuota, código de plan y dueño, si se conocen. */
    private record PartnerPlan(String tier, String planCode, UUID ownerUserId) {
    }

    /**
     * Resuelve el plan del partner por los tres caminos documentados en
     * {@link #partnerPlanClaimCustomizer}, en ese orden. Todo lo que no encaje cae a {@link #SANDBOX}:
     * ante la duda se da la cuota MÁS restrictiva, nunca la de pago.
     */
    private PartnerPlan resolvePartnerPlan(ClientSettings settings, CustomerSubscriptionRepository subsRepo) {
        // (1) Override explícito
        Object explicit = settings.getSetting("nexadrop.plan");
        if (explicit != null && !explicit.toString().isBlank()) {
            return new PartnerPlan(explicit.toString(), "OVERRIDE", null);
        }
        // (2) Resolver desde la suscripción del owner
        Object owner = settings.getSetting("nexadrop.owner_user_id");
        if (owner == null) {
            return new PartnerPlan(SANDBOX, null, null);
        }
        UUID ownerUserId;
        try {
            ownerUserId = UUID.fromString(owner.toString());
        } catch (IllegalArgumentException malformed) {
            return new PartnerPlan(SANDBOX, null, null); // UUID malformado → sandbox, y sin claim de owner
        }
        List<CustomerSubscriptionEntity> active = subsRepo.findActiveByUserId(ownerUserId);
        if (active.isEmpty()) {
            return new PartnerPlan(SANDBOX, null, ownerUserId);
        }
        String planCode = active.get(0).getPlan().getCode();
        return new PartnerPlan(mapPlanCodeToTier(planCode), planCode, ownerUserId);
    }

    private static String mapPlanCodeToTier(String planCode) {
        if (planCode == null)
            return SANDBOX;
        return switch (planCode.toUpperCase()) {
            case "FREE" -> SANDBOX;
            case "STARTER", "PRO", "ENTERPRISE" -> "paid";
            default -> SANDBOX;
        };
    }

    @Bean
    public ObjectMapper authServerObjectMapper() {
        return new ObjectMapper();
    }
}
