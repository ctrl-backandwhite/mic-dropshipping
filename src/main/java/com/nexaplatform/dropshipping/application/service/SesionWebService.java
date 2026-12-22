package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.usecase.UserUseCase;
import com.nexaplatform.dropshipping.domain.model.User;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.WebSessionEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.WebSessionRepository;
import com.nexaplatform.dropshipping.infrastructure.security.crypto.TokenCryptoService;
import com.nexaplatform.dropshipping.infrastructure.security.jwt.UserTokenService;
import com.nexaplatform.dropshipping.infrastructure.security.oauth.JwtRevocationService;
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
public class SesionWebService {

    /** Decisión del titular (22-dic-2026): 24 horas sin uso y 7 días en total, igual para todos. */
    public static final Duration SIN_USO = Duration.ofHours(24);
    public static final Duration TOTAL = Duration.ofDays(7);

    /** Cada cuánto se anota el uso: escribir en cada petición sería una escritura por cada foto del catálogo. */
    private static final Duration ANOTA_USO_CADA = Duration.ofMinutes(5);
    /** Se renueva un poco antes de caducar, para que el testigo no muera a mitad de la petición. */
    private static final Duration MARGEN_DE_RENOVACION = Duration.ofSeconds(60);
    /** 32 bytes en Base64 para URL, sin relleno. Lo que no tenga esta forma no llega a la base. */
    private static final Pattern IDENTIFICADOR = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final WebSessionRepository repository;
    private final TokenCryptoService crypto;
    private final UserTokenService userTokenService;
    private final JwtRevocationService revocationService;
    private final UserUseCase userUseCase;
    private final PlatformTransactionManager transactionManager;

    private final SecureRandom azar = new SecureRandom();

    /**
     * Abre una sesión y devuelve su identificador, que solo existe en la cookie. Cierra la que hubiera antes en ese
     * mismo navegador: el identificador es NUEVO en cada entrada, así que uno plantado de antemano no sirve de nada.
     */
    public String abre(UUID userId, UUID dispositivo, UserTokenService.Tokens tokens) {
        byte[] aleatorio = new byte[32];
        azar.nextBytes(aleatorio);
        String id = Base64.getUrlEncoder().withoutPadding().encodeToString(aleatorio);
        Instant ahora = Instant.now();
        repository.cierraLasDelDispositivo(dispositivo, ahora);
        repository.save(WebSessionEntity.builder().idHash(hash(id)).userId(userId).deviceSessionId(dispositivo)
                .accessToken(crypto.encrypt(tokens.accessToken())).refreshToken(crypto.encrypt(tokens.refreshToken()))
                .accessIssuedAt(ahora).accessExpiresAt(ahora.plusSeconds(tokens.expiresInSeconds())).createdAt(ahora)
                .lastUsedAt(ahora).expiresAt(ahora.plus(TOTAL)).build());
        return id;
    }

    /** ¿Tiene forma de identificador nuestro? Lo decide sin tocar la base. */
    public static boolean pareceIdentificador(String id) {
        return id != null && IDENTIFICADOR.matcher(id).matches();
    }

    /** El testigo de acceso vigente de esa sesión, o vacío si no existe, caducó o se cerró. */
    public Optional<String> accesoDe(String id) {
        if (!pareceIdentificador(id)) {
            return Optional.empty();
        }
        String hash = hash(id);
        Instant ahora = Instant.now();
        WebSessionEntity sesion = repository.findById(hash).orElse(null);
        if (sesion == null || !viva(sesion, ahora)) {
            return Optional.empty();
        }
        // Un «cierra todo» dado desde otro sitio (contraseña, rol, reuso de un refresco de la app) vale también aquí.
        if (!revocationService.isStillValid(sesion.getUserId().toString(),
                sesion.getAccessIssuedAt().getEpochSecond())) {
            repository.cierra(hash, ahora);
            return Optional.empty();
        }
        if (caduca(sesion, ahora)) {
            return renueva(hash);
        }
        if (sesion.getLastUsedAt().isBefore(ahora.minus(ANOTA_USO_CADA))) {
            repository.anotaUso(hash, ahora);
        }
        return descifra(sesion);
    }

    /*-
     * Una sola renovación aunque la pidan veinte peticiones a la vez: la fila va bloqueada, y quien espera se
     * encuentra el testigo ya renovado y lo usa.
     *
     * El refresco se valida SIN consumir su identificador. La detección de reuso protege un testigo que viaja; este no
     * sale nunca de aquí, y si la transacción fallara después de consumirlo, el siguiente intento parecería un robo y
     * cerraría todas las sesiones de la persona, también la del móvil.
     */
    private Optional<String> renueva(String hash) {
        return new TransactionTemplate(transactionManager).execute(estado -> {
            Instant ahora = Instant.now();
            WebSessionEntity sesion = repository.bloquea(hash).orElse(null);
            if (sesion == null || !viva(sesion, ahora)) {
                return Optional.empty();
            }
            if (!caduca(sesion, ahora)) {
                return descifra(sesion);
            }
            User user;
            try {
                userTokenService.valida(crypto.decryptCifrado(sesion.getRefreshToken()));
                user = userUseCase.findById(sesion.getUserId());
            } catch (BadCredentialsException | TokenCryptoService.CryptoException e) {
                log.info("::> [SESION WEB] No se renueva la de {}: {}", sesion.getUserId(), e.getMessage());
                sesion.setClosedAt(ahora);
                return Optional.empty();
            }
            if (!user.estaOperativa(ahora)) {
                sesion.setClosedAt(ahora);
                return Optional.empty();
            }
            // El rol sale de la ficha y no del testigo viejo: aquí es donde un cambio de rol se hace efectivo.
            UserTokenService.Tokens nuevos = userTokenService.issue(user.getId(), user.getEmail(),
                    user.getRole().name(), Set.of(user.getRole().authority()), sesion.getDeviceSessionId());
            sesion.setAccessToken(crypto.encrypt(nuevos.accessToken()));
            sesion.setRefreshToken(crypto.encrypt(nuevos.refreshToken()));
            sesion.setAccessIssuedAt(ahora);
            sesion.setAccessExpiresAt(ahora.plusSeconds(nuevos.expiresInSeconds()));
            sesion.setLastUsedAt(ahora);
            return Optional.of(nuevos.accessToken());
        });
    }

    /** Las cerradas y las caducadas no sirven ni para consultarlas: se borran cada noche. */
    @Scheduled(cron = "0 40 3 * * *")
    @SchedulerLock(name = "limpiar-sesiones-web", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    public void limpia() {
        Instant ahora = Instant.now();
        int borradas = repository.borraLasMuertas(ahora, ahora.minus(SIN_USO));
        if (borradas > 0) {
            log.info("::> [SESION WEB] Borradas {} sesiones cerradas o caducadas", borradas);
        }
    }

    private static boolean viva(WebSessionEntity s, Instant ahora) {
        return s.getClosedAt() == null && s.getExpiresAt().isAfter(ahora)
                && s.getLastUsedAt().isAfter(ahora.minus(SIN_USO));
    }

    private static boolean caduca(WebSessionEntity s, Instant ahora) {
        return !s.getAccessExpiresAt().isAfter(ahora.plus(MARGEN_DE_RENOVACION));
    }

    /** Si la clave maestra ya no abre la fila, no hay sesión: se vuelve a entrar, no se devuelve un error. */
    private Optional<String> descifra(WebSessionEntity sesion) {
        try {
            return Optional.of(crypto.decryptCifrado(sesion.getAccessToken()));
        } catch (TokenCryptoService.CryptoException e) {
            log.warn("::> [SESION WEB] Ninguna clave abre la sesión de {}", sesion.getUserId());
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
