package com.nx036.dropshipping.identity.application.service;

import com.nx036.dropshipping.common.infrastructure.security.crypto.TokenCryptoService;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.domain.model.User;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.WebSessionEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.WebSessionRepository;
import com.nx036.dropshipping.identity.infrastructure.security.jwt.UserTokenService;
import com.nx036.dropshipping.identity.infrastructure.security.oauth.JwtRevocationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Las sesiones de la web, guardadas en el servidor (patrón Backend For Frontend, RFC 10017 § 6.1).
 *
 * <p>El navegador lleva en una cookie un identificador al azar que no significa nada fuera de aquí; los dos testigos se
 * quedan en {@code web_session}, cifrados. Este servicio abre la sesión, devuelve el testigo de acceso de cada
 * petición —renovándolo cuando toca— y la cierra.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WebSessionService {

    /** Decisión del titular (22-dic-2026): 24 horas sin uso y 7 días en total, igual para todos. */
    public static final Duration UNUSED = Duration.ofHours(24);
    public static final Duration TOTAL = Duration.ofDays(7);

    /** Cada cuánto se anota el uso: escribir en cada petición sería una escritura por cada foto del catálogo. */
    private static final Duration RECORD_USE_EVERY = Duration.ofMinutes(5);
    /** Se renueva un poco antes de caducar, para que el testigo no muera a mitad de la petición. */
    private static final Duration RENEWAL_MARGIN = Duration.ofSeconds(60);
    /** 32 bytes en Base64 para URL, sin relleno. Lo que no tenga esta forma no llega a la base. */
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final WebSessionRepository repository;
    private final TokenCryptoService crypto;
    private final UserTokenService userTokenService;
    private final JwtRevocationService revocationService;
    private final UserUseCase userUseCase;
    private final PlatformTransactionManager transactionManager;

    private final SecureRandom randomSource = new SecureRandom();

    /**
     * Abre una sesión y devuelve su identificador, que solo existe en la cookie. Cierra la que hubiera antes en ese
     * mismo navegador: el identificador es NUEVO en cada entrada, así que uno plantado de antemano no sirve de nada.
     */
    public String open(UUID userId, UUID device, UserTokenService.Tokens tokens) {
        byte[] random = new byte[32];
        randomSource.nextBytes(random);
        String id = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        Instant now = Instant.now();
        repository.closeThoseOfDevice(device, now);
        repository.save(WebSessionEntity.builder().idHash(hash(id)).userId(userId).deviceSessionId(device)
                .accessToken(crypto.encrypt(tokens.accessToken())).refreshToken(crypto.encrypt(tokens.refreshToken()))
                .accessIssuedAt(now).accessExpiresAt(now.plusSeconds(tokens.expiresInSeconds())).createdAt(now)
                .lastUsedAt(now).expiresAt(now.plus(TOTAL)).build());
        return id;
    }

    /** ¿Tiene forma de identificador nuestro? Lo decide sin tocar la base. */
    public static boolean looksLikeIdentifier(String id) {
        return id != null && IDENTIFIER.matcher(id).matches();
    }

    /** El testigo de acceso vigente de esa sesión, o vacío si no existe, caducó o se cerró. */
    public Optional<String> accessTokenOf(String id) {
        if (!looksLikeIdentifier(id)) {
            return Optional.empty();
        }
        String hash = hash(id);
        Instant now = Instant.now();
        WebSessionEntity session = repository.findById(hash).orElse(null);
        if (session == null || !alive(session, now)) {
            return Optional.empty();
        }
        // Un «cierra todo» dado desde otro sitio (contraseña, rol, reuso de un refresco de la app) vale también aquí.
        if (!revocationService.isStillValid(session.getUserId().toString(),
                session.getAccessIssuedAt().getEpochSecond())) {
            repository.close(hash, now);
            return Optional.empty();
        }
        if (expires(session, now)) {
            return renew(hash);
        }
        if (session.getLastUsedAt().isBefore(now.minus(RECORD_USE_EVERY))) {
            repository.recordUse(hash, now);
        }
        return decrypt(session);
    }

    /*-
     * Una sola renovación aunque la pidan veinte peticiones a la vez: la fila va bloqueada, y quien espera se
     * encuentra el testigo ya renovado y lo usa.
     *
     * El refresco se valida SIN consumir su identificador. La detección de reuso protege un testigo que viaja; este no
     * sale nunca de aquí, y si la transacción fallara después de consumirlo, el siguiente intento parecería un robo y
     * cerraría todas las sesiones de la persona, también la del móvil.
     */
    private Optional<String> renew(String hash) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            Instant now = Instant.now();
            WebSessionEntity session = repository.lock(hash).orElse(null);
            if (session == null || !alive(session, now)) {
                return Optional.empty();
            }
            if (!expires(session, now)) {
                return decrypt(session);
            }
            User user;
            try {
                userTokenService.validate(crypto.decryptCiphertext(session.getRefreshToken()));
                user = userUseCase.findById(session.getUserId());
            } catch (BadCredentialsException | TokenCryptoService.CryptoException e) {
                log.info("::> [SESION WEB] No se renueva la de {}: {}", session.getUserId(), e.getMessage());
                session.setClosedAt(now);
                return Optional.empty();
            }
            if (!user.isOperational(now)) {
                session.setClosedAt(now);
                return Optional.empty();
            }
            // El rol sale de la ficha y no del testigo viejo: aquí es donde un cambio de rol se hace efectivo.
            UserTokenService.Tokens newOnes = userTokenService.issue(user.getId(), user.getEmail(),
                    user.getRole().name(), Set.of(user.getRole().authority()), session.getDeviceSessionId());
            session.setAccessToken(crypto.encrypt(newOnes.accessToken()));
            session.setRefreshToken(crypto.encrypt(newOnes.refreshToken()));
            session.setAccessIssuedAt(now);
            session.setAccessExpiresAt(now.plusSeconds(newOnes.expiresInSeconds()));
            session.setLastUsedAt(now);
            return Optional.of(newOnes.accessToken());
        });
    }

    /** Las cerradas y las caducadas no sirven ni para consultarlas: se borran cada noche. */
    @Scheduled(cron = "0 40 3 * * *")
    @SchedulerLock(name = "limpiar-sesiones-web", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    public void clean() {
        Instant now = Instant.now();
        int deleted = repository.deleteDeadOnes(now, now.minus(UNUSED));
        if (deleted > 0) {
            log.info("::> [SESION WEB] Borradas {} sesiones cerradas o caducadas", deleted);
        }
    }

    private static boolean alive(WebSessionEntity s, Instant now) {
        return s.getClosedAt() == null && s.getExpiresAt().isAfter(now) && s.getLastUsedAt().isAfter(now.minus(UNUSED));
    }

    private static boolean expires(WebSessionEntity s, Instant now) {
        return !s.getAccessExpiresAt().isAfter(now.plus(RENEWAL_MARGIN));
    }

    /** Si la clave maestra ya no abre la fila, no hay sesión: se vuelve a entrar, no se devuelve un error. */
    private Optional<String> decrypt(WebSessionEntity session) {
        try {
            return Optional.of(crypto.decryptCiphertext(session.getAccessToken()));
        } catch (TokenCryptoService.CryptoException e) {
            log.warn("::> [SESION WEB] Ninguna clave abre la sesión de {}", session.getUserId());
            return Optional.empty();
        }
    }

    static String hash(String id) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
