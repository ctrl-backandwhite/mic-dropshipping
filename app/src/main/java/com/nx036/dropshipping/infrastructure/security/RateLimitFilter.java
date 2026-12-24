package com.nx036.dropshipping.infrastructure.security;

import com.nx036.dropshipping.common.infrastructure.security.ClientIpResolver;
import com.nx036.dropshipping.common.infrastructure.security.GeolocalizacionDelCdn;
import com.nx036.dropshipping.common.infrastructure.security.IdiomaDeLaPeticion;
import com.nx036.dropshipping.common.infrastructure.security.RutaDeLaPeticion;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.infrastructure.security.ratelimit.BucketFactory;
import com.nx036.dropshipping.common.infrastructure.security.ratelimit.CubosEnMemoria;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Per-client / per-IP rate limiting with RFC-9239-style response headers.
 *
 * Three rule scopes:
 *   - PARTNER  /api/v1/partner/**  → bucket keyed by the VERIFIED JWT subject (client_id), else by client IP.
 *   - PUBLIC   /api/v1/rate-limits,/api/v1/invoices + inbound → bucket keyed by client IP, low quota.
 *   - AUTH     /api/auth/*, /oauth2/token, /login → bucket keyed by client IP, abuse-prevention quota.
 *
 * Every response carries:
 *   RateLimit-Limit:      <capacity>
 *   RateLimit-Remaining:  <tokens_left>
 *   RateLimit-Reset:      <seconds_until_full_refill>
 *   X-RateLimit-Policy:   <rule name>  (vendor-specific, useful for debugging)
 *
 * On 429:
 *   Retry-After: <seconds>
 *
 * Buckets are stored in-memory (single instance). For multi-instance prod, swap the
 * Bucket factory for the Redis-distributed Bucket4j variant.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class RateLimitFilter extends OncePerRequestFilter {

    // Literales repetidos extraídos a constantes (java:S1192): una sola fuente por valor.
    private static final String PER_CLIENT_ID_JWT_SUB = "per client_id (JWT sub)";
    private static final String SANDBOX = "sandbox";
    private static final String PAID = "paid";
    private static final String PER_USER_OR_IP = "per authenticated user, per IP without a valid token";
    private static final String PER_IP = "per IP";

    // Plan 300k: factory inyectable. Por defecto in-memory (suficiente para
    // local/dev y para una sola instancia). En prod multi-instancia se
    // sustituye por DistributedBucketFactory (Bucket4j sobre Redis) y todas
    // las réplicas comparten el mismo bucket → cuota global consistente.
    private final BucketFactory bucketFactory;

    // Nº de proxies de confianza por delante (LB/edge). La IP real del cliente es la que
    // añade el proxy de confianza al final de X-Forwarded-For; los valores que el cliente
    // pueda inyectar quedan a la izquierda. 1 = un único proxy (el caso de Traefik delante).
    @Value("${nexadrop.security.trusted-proxy-count:1}")
    private int trustedProxyCount;

    /**
     * Interruptor del límite. Por defecto ENCENDIDO: apagarlo deja la API sin defensa contra abuso, así
     * que solo debe apagarse en el perfil de pruebas, donde una batería de integración dispara cientos de
     * peticiones seguidas desde la misma IP y el límite las corta con 429 sin que nada esté mal.
     *
     * <p>Se inicializa a {@code true} en la propia declaración y no solo por configuración: un
     * {@code boolean} sin inicializar vale {@code false}, así que quien construya el filtro sin Spring
     * —los tests unitarios lo hacen— se quedaría sin límite y sin enterarse. El fallo por defecto tiene
     * que ser hacia el lado seguro.
     */
    @Value("${nexadrop.ratelimit.enabled:true}")
    private boolean rateLimitEnabled = true;

    /**
     * Cabecera con la que la COMPILACIÓN del front se identifica.
     *
     * <p>Prerenderizar fichas es, visto desde aquí, exactamente lo que la regla {@code storefront.web}
     * existe para frenar: un volcado del catálogo lo más deprisa posible. Solo que no es un extraño, es
     * la propia compilación, y con 100 peticiones por minuto no le caben más de unas quince fichas: el
     * resto se prerenderizaba con una página de error dentro y el build terminaba en verde.
     */
    private static final String CABECERA_DE_COMPILACION = "X-Prerender-Token";

    /**
     * El testigo que trae esa compilación. VACÍO por defecto, o sea apagado: un entorno que no compila
     * nada no debe tener esta puerta abierta, y un despliegue que se olvide de configurarlo se queda
     * exactamente como estaba.
     */
    @Value("${nexadrop.ratelimit.build-token:}")
    private String buildToken = "";

    /** Cuántas peticiones por minuto se le conceden a esa compilación. */
    @Value("${nexadrop.ratelimit.build-capacity:1200}")
    private long buildCapacity = 1200;

    /** Techo de webhooks entrantes por IP, holgado: una plataforma manda los de muchas tiendas desde pocas. */
    private static final int WEBHOOKS_POR_IP = 600;

    private static final Pattern RESENA_POST = Pattern.compile("^/api/catalog/products/[^/]+/reviews$");
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Cubos en memoria de ESTA réplica: con tope y caducidad, para que nadie los haga crecer sin fin. */
    private final CubosEnMemoria buckets = new CubosEnMemoria();
    private final Supplier<JwtDecoder> decodificador;
    private final GeolocalizacionDelCdn cdn;

    /**
     * Inyección por constructor (java:S6813). Va anotado porque hay más constructores: con varios y ninguno
     * marcado, Spring elegiría el vacío y el filtro se quedaría sin la factoría compartida. El decodificador se
     * pide tarde: el filtro nace con el contenedor de servlets, antes que las claves de firma.
     */
    @Autowired
    public RateLimitFilter(BucketFactory bucketFactory, ObjectProvider<JwtDecoder> decodificador,
            GeolocalizacionDelCdn cdn) {
        this(bucketFactory, (Supplier<JwtDecoder>) decodificador::getIfAvailable, cdn);
    }

    RateLimitFilter(BucketFactory bucketFactory, Supplier<JwtDecoder> decodificador, GeolocalizacionDelCdn cdn) {
        this.bucketFactory = bucketFactory;
        this.decodificador = decodificador;
        this.cdn = cdn;
    }

    /** Sin factoría ni verificación de testigos: cubos propios y todo por IP. Lo usan las pruebas del filtro. */
    public RateLimitFilter() {
        this(null, () -> null, new GeolocalizacionDelCdn());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!rateLimitEnabled) {
            chain.doFilter(req, res);
            return;
        }
        String path = RutaDeLaPeticion.de(req);

        // Freno BARATO y previo al cuerpo de la publicación de reseñas; luego sigue el flujo normal.
        if (esPublicacionDeResena(req, path) && !aplicaFrenoPrevioDeResenas(req, res)) {
            return;
        }

        // El testigo solo se mira donde decide algo (socios y cupos por persona) y solo vale si la firma es
        // nuestra: un Bearer inventado lo escribe cualquiera y estrenaría un cubo en cada petición.
        TestigoVerificado testigo = dependeDelTestigo(path) ? testigoVerificado(req).orElse(null) : null;
        String plan = testigo != null && PAID.equalsIgnoreCase(testigo.plan()) ? PAID : SANDBOX;

        RateRule rule = esCompilacionInterna(req, path)
                ? new RateRule("build.prerender", Scope.IP, buildCapacity, Duration.ofMinutes(1))
                : ruleFor(path, plan);
        if (rule == null) {
            chain.doFilter(req, res);
            return;
        }
        // El identificador de tienda lo escribe quien llama: primero el cupo de su IP, y solo si pasa se le abre (o
        // se le cuenta) el cubo de la tienda. Así inventar identificadores no da cupo ni claves sin fin.
        if (rule.scope == Scope.PATH_SEG_3 && !pasaElCupoDeWebhooksPorIp(req, res)) {
            return;
        }
        String key = clave(rule, principal(req, path, rule, testigo));
        ConsumptionProbe probe = consumir(key, rule);
        long resetSeconds = Math.max(0, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
        res.setHeader("RateLimit-Limit", String.valueOf(rule.capacity));
        res.setHeader("RateLimit-Remaining", String.valueOf(Math.max(0, probe.getRemainingTokens())));
        res.setHeader("RateLimit-Reset", String.valueOf(resetSeconds));
        res.setHeader("X-RateLimit-Policy", rule.name);

        if (probe.isConsumed()) {
            chain.doFilter(req, res);
        } else {
            rechaza(res, rule, probe);
        }
    }

    private boolean pasaElCupoDeWebhooksPorIp(HttpServletRequest req, HttpServletResponse res) throws IOException {
        RateRule regla = new RateRule("inbound.shop.ip", Scope.IP, WEBHOOKS_POR_IP, Duration.ofMinutes(1));
        ConsumptionProbe probe = consumir(clave(regla, "ip:" + clientIp(req)), regla);
        if (probe.isConsumed()) {
            return true;
        }
        res.setHeader("X-RateLimit-Policy", regla.name);
        rechaza(res, regla, probe);
        return false;
    }

    private static void rechaza(HttpServletResponse res, RateRule rule, ConsumptionProbe probe) throws IOException {
        long retryAfter = Math.max(1, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
        res.setStatus(429);
        res.setHeader("Retry-After", String.valueOf(retryAfter));
        res.setContentType("application/json");
        res.getWriter().write("{\"code\":\"RATE_LIMITED\",\"message\":\"Too many requests\",\"policy\":\"" + rule.name
                + "\",\"retryAfterSeconds\":" + retryAfter + "}");
    }

    /**
     * Gasta un token del cubo de {@code key}. Usa el cupo distribuido (Redis, compartido entre réplicas) y,
     * si falla, DEGRADA al cubo local en lugar de abrir sin freno.
     */
    private ConsumptionProbe consumir(String key, RateRule rule) {
        try {
            Bucket bucket = bucketFactory != null
                    ? bucketFactory.resolve(key, rule.capacity, rule.period)
                    : cuboLocal(key, rule);
            return bucket.tryConsumeAndReturnRemaining(1);
        } catch (RuntimeException e) {
            // El cupo distribuido (Redis) ha fallado. NO se deja pasar sin freno —eso abriría la fuerza
            // bruta contra el login/registro durante el incidente—: se DEGRADA al cubo LOCAL en memoria,
            // que es exactamente lo que hace PRO cuando RATELIMIT_REDIS está apagado. El límite pasa a ser
            // por réplica (más laxo con varias réplicas), pero SIGUE habiendo límite y el sitio no se cae.
            log.warn("::> [RATELIMIT] cupo distribuido no disponible para '{}', se degrada al cubo local: {}",
                    rule.name, e.toString());
            return cuboLocal(key, rule).tryConsumeAndReturnRemaining(1);
        }
    }

    private static boolean esPublicacionDeResena(HttpServletRequest req, String path) {
        return "POST".equalsIgnoreCase(req.getMethod()) && RESENA_POST.matcher(path).matches();
    }

    /**
     * Cupo previo, SOLO por IP, de los POST de reseñas: 30 por hora. Es deliberadamente más holgado que los
     * del interceptor (3/h y 10/día por usuario, 10/h por IP), que son los que mandan: este solo acota cuántos
     * cuerpos multipart (hasta 10 MB) aceptamos leer, porque el interceptor corre cuando Spring ya los volcó. No
     * usa el {@code sub} del JWT: sin verificar, no sirve de clave.
     *
     * @return {@code false} si respondió 429 y la petición no debe seguir
     */
    private boolean aplicaFrenoPrevioDeResenas(HttpServletRequest req, HttpServletResponse res) throws IOException {
        RateRule regla = new RateRule("review.ip.pre", Scope.IP, 30, Duration.ofHours(1));
        ConsumptionProbe probe = consumir(clave(regla, "ip:" + clientIp(req)), regla);
        if (probe.isConsumed()) {
            return true;
        }
        long retryAfter = Math.max(1, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
        String code = ErrorCode.REVIEW_RATE_LIMITED.name();
        Map<String, Object> cuerpo = new LinkedHashMap<>();
        cuerpo.put("code", code);
        cuerpo.put("message", ErrorCode.localize(code, IdiomaDeLaPeticion.de(req)));
        cuerpo.put("details", List.of());
        cuerpo.put("timestamp", ZonedDateTime.now(ZoneOffset.UTC).toString());
        cuerpo.put("policy", regla.name);
        cuerpo.put("retryAfterSeconds", retryAfter);
        res.setStatus(429);
        res.setHeader("Retry-After", String.valueOf(retryAfter));
        res.setHeader("X-RateLimit-Policy", regla.name);
        res.setContentType("application/json");
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.getWriter().write(JSON.writeValueAsString(cuerpo));
        return false;
    }

    /**
     * El cubo en memoria de ESTA instancia. Es el limitador por defecto cuando no hay cupo distribuido, y
     * la red de seguridad cuando el distribuido (Redis) falla: degradar aquí mantiene el freno por réplica
     * —el mismo que corre PRO sin RATELIMIT_REDIS— en lugar de abrir del todo.
     */
    private Bucket cuboLocal(String key, RateRule rule) {
        return buckets.cubo(key, rule.capacity, rule.period);
    }

    /**
     * First-match wins. Order from most specific to most generic.
     *
     * Partner API quotas son por PLAN:
     *   - sandbox/free → 1 req/min
     *   - paid         → 5 req/min
     *
     * El plan viene del claim `plan` del JWT del partner.
     */
    private RateRule ruleFor(String path, String plan) {
        // El orden importa: primero las reglas de AUTH (las más restrictivas y las que frenan el abuso),
        // luego las de partner por client_id y por último las públicas por IP, que son las más generosas.
        // Si se invirtiera, una ruta de auth caería en el cubo público de 100/min y quedaría sin freno.
        RateRule auth = authRule(path);
        if (auth != null) {
            return auth;
        }
        RateRule partner = partnerRule(path, plan);
        if (partner != null) {
            return partner;
        }
        return publicRule(path);
    }

    /** Cubos anti-abuso de autenticación, todos por IP. */
    private RateRule authRule(String path) {
        // El login real es /api/auth/login (no /login): sin esta regla la fuerza bruta/credential-stuffing
        // pasaba sin freno.
        if (path.equals("/api/auth/login"))
            return new RateRule("auth.login.api", Scope.IP, 10, Duration.ofMinutes(1));
        // El acceso con Google de la app: el token ya lo firma Google, pero cada intento consulta la base y
        // puede crear una cuenta. Mismo techo que el acceso por contraseña.
        if (path.equals("/api/auth/google/id-token"))
            return new RateRule("auth.google.api", Scope.IP, 10, Duration.ofMinutes(1));
        if (path.equals("/api/auth/refresh"))
            return new RateRule("auth.refresh", Scope.IP, 30, Duration.ofMinutes(1));
        if (path.equals("/api/auth/register"))
            return new RateRule("auth.register", Scope.IP, 5, Duration.ofHours(1));
        // Reenvío del email de activación: sin freno se podía bombardear el buzón de una víctima (el CAPTCHA
        // PoW es barato). 5/hora por IP, en línea con el registro.
        // Activar con el código de 6 cifras: el tope de 5 fallos es POR CÓDIGO; este frena a quien prueba muchas
        // cuentas desde la misma IP.
        if (path.equals("/api/auth/activate"))
            return new RateRule("auth.activate", Scope.IP, 20, Duration.ofHours(1));
        if (path.equals("/api/auth/activate/resend"))
            return new RateRule("auth.activate.resend", Scope.IP, 5, Duration.ofHours(1));
        if (path.equals("/api/auth/password-reset/request"))
            return new RateRule("auth.reset.req", Scope.IP, 20, Duration.ofHours(1));
        if (path.equals("/api/auth/password-reset/confirm"))
            return new RateRule("auth.reset.conf", Scope.IP, 5, Duration.ofHours(1));
        if (path.equals("/oauth2/token"))
            return new RateRule("oauth.token", Scope.IP, 30, Duration.ofMinutes(1));
        return null;
    }

    /** Partner API per-client buckets — keyed by JWT subject (client_id), CAPACIDAD por plan. */
    private RateRule partnerRule(String path, String plan) {
        long partnerCapacity = PAID.equals(plan) ? 5L : 1L;
        if (path.startsWith("/api/v1/partner/catalog"))
            return new RateRule("partner.catalog.read", Scope.PARTNER, partnerCapacity, Duration.ofMinutes(1));
        if (path.startsWith("/api/v1/partner/orders"))
            return new RateRule("partner.orders.write", Scope.PARTNER, partnerCapacity, Duration.ofMinutes(1));
        if (path.startsWith("/api/v1/partner/shop"))
            return new RateRule("partner.shop.sync", Scope.PARTNER, partnerCapacity, Duration.ofMinutes(1));
        return null;
    }

    /** Webhooks entrantes y API pública (SPA y desarrolladores): cubos por IP. */
    private RateRule publicRule(String path) {
        // Inbound webhooks signed with HMAC — per shop connection (path segment).
        if (path.startsWith("/api/v1/integrations/shops/") || path.equals("/api/v1/integrations/shops"))
            return new RateRule("inbound.shop", Scope.PATH_SEG_3, 240, Duration.ofMinutes(1));

        // Asistente conversacional: cada mensaje se paga por tokens al proveedor del modelo, así que el
        // freno no es anti-abuso, es control de gasto. Por sujeto del JWT cuando hay sesión (y por IP si
        // no): 15 por minuto es más de lo que teclea una persona y muchísimo menos de lo que cuesta un
        // bucle automatizado.
        // Cada sugerencia cotiza hasta cuatro envíos con el transportista. Es barato para quien
        // compra —una vez por añadir al carrito— y caro si alguien lo llama en bucle.
        if (path.equals("/api/catalog/cart-suggestions"))
            return new RateRule("cart.suggestions", Scope.PARTNER, 20, Duration.ofMinutes(1));

        if (path.equals("/api/chat"))
            return new RateRule("chat.ask", Scope.PARTNER, 15, Duration.ofMinutes(1));

        // Emisión de challenges CAPTCHA: sin freno, un bot puede pedir retos sin límite (el PoW es barato).
        if (path.equals("/api/captcha/challenge"))
            return new RateRule("captcha.challenge", Scope.IP, 60, Duration.ofMinutes(1));

        // Public versioned API (for developers) — per IP, generous but bounded.
        if (path.startsWith("/api/v1/rate-limits") || path.startsWith("/api/v1/invoices"))
            return new RateRule("storefront", Scope.IP, 60, Duration.ofMinutes(1));

        // Public API used by the web SPA (catalog browse + navegación) — per IP. Anti-clonado: frena el
        // volcado masivo del catálogo/fichas sin molestar a un humano (una página son ~3-5 llamadas).
        if (esCaminoDeEscaparate(path))
            return new RateRule("storefront.web", Scope.IP, 100, Duration.ofMinutes(1));

        return null;
    }

    /**
     * Los caminos que sirve el escaparate. Se pregunta desde DOS sitios —la regla pública y la exención
     * de la compilación— y por eso está aquí: si las dos listas se escribieran por separado acabarían
     * discrepando, y la que se quedara corta sería justamente la que decide qué se exime.
     */
    private boolean esCaminoDeEscaparate(String path) {
        return path.startsWith("/api/catalog/") || path.startsWith("/api/search") || path.startsWith("/api/shipping/")
                || path.startsWith("/api/currency/") || path.startsWith("/api/languages")
                || path.startsWith("/api/warehouses") || path.startsWith("/api/academy/")
                || path.startsWith("/api/mentors") || path.startsWith("/api/pod/") || path.startsWith("/api/billing/")
                || path.startsWith("/api/contact") || path.startsWith("/api/newsletter/")
                || path.startsWith("/api/affiliate/");
    }

    /**
     * Si esta petición viene de la compilación del front, y por tanto merece el cupo alto.
     *
     * <p>Tres condiciones, y las tres importan. El testigo tiene que estar CONFIGURADO —sin él la puerta
     * ni existe—; el método tiene que ser GET, de modo que el testigo no abra ningún camino que escriba;
     * y el camino tiene que ser del escaparate público, así que no roza ni la autenticación ni la API de
     * socios, que tienen sus propias reglas y las conservan.
     *
     * <p>Y lo que concede es un CUPO MÁS ALTO, no la ausencia de límite. La diferencia importa el día
     * que el testigo se filtre: quien lo tenga podrá leer el catálogo más deprisa, no vaciarlo sin
     * freno. Es la misma defensa de siempre, con el listón donde le corresponde a una compilación.
     *
     * <p>La comparación es de tiempo constante. Un {@code equals} de cadenas se corta en el primer
     * carácter distinto, y esa diferencia de tiempo es medible: se puede adivinar el testigo letra a
     * letra.
     */
    private boolean esCompilacionInterna(HttpServletRequest req, String path) {
        if (buildToken == null || buildToken.isBlank() || !"GET".equalsIgnoreCase(req.getMethod())) {
            return false;
        }
        String presentado = req.getHeader(CABECERA_DE_COMPILACION);
        if (presentado == null) {
            return false;
        }
        return MessageDigest.isEqual(presentado.getBytes(StandardCharsets.UTF_8),
                buildToken.getBytes(StandardCharsets.UTF_8)) && esCaminoDeEscaparate(path);
    }

    /** A quién se le cuenta. Sin testigo verificado, a la IP: es lo único que quien llama no elige. */
    private String principal(HttpServletRequest req, String path, RateRule rule, TestigoVerificado testigo) {
        return switch (rule.scope) {
            case PARTNER -> testigo != null ? "client:" + testigo.sub() : "ip:" + clientIp(req);
            case PATH_SEG_3 -> {
                String[] segs = path.split("/");
                yield segs.length > 5 ? "shop:" + segs[5] : "ip:" + clientIp(req);
            }
            case IP -> "ip:" + clientIp(req);
        };
    }

    /** Clave de longitud fija: el identificador viene de fuera y no decide cuánto ocupa en memoria o en Redis. */
    private static String clave(RateRule rule, String principal) {
        try {
            byte[] resumen = MessageDigest.getInstance("SHA-256").digest(principal.getBytes(StandardCharsets.UTF_8));
            return rule.name + ":" + rule.capacity + ":" + HexFormat.of().formatHex(resumen);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean dependeDelTestigo(String path) {
        return path.startsWith("/api/v1/partner/") || "/api/chat".equals(path)
                || "/api/catalog/cart-suggestions".equals(path);
    }

    private record TestigoVerificado(String sub, String plan) {
    }

    private Optional<TestigoVerificado> testigoVerificado(HttpServletRequest req) {
        String auth = req.getHeader("Authorization");
        JwtDecoder decoder = decodificador.get();
        if (auth == null || !auth.startsWith("Bearer ") || decoder == null) {
            return Optional.empty();
        }
        try {
            Jwt jwt = decoder.decode(auth.substring(7));
            return jwt.getSubject() == null
                    ? Optional.empty()
                    : Optional.of(new TestigoVerificado(jwt.getSubject(), jwt.getClaimAsString("plan")));
        } catch (JwtException e) {
            return Optional.empty();
        }
    }

    private String clientIp(HttpServletRequest req) {
        return ClientIpResolver.resolve(req, trustedProxyCount, cdn);
    }

    /**
     * Snapshot de políticas para auto-discovery por clientes (GET /api/v1/rate-limits).
     * Las cuotas partner.* dependen del plan del JWT (`plan` claim).
     */
    public List<Map<String, Object>> policies() {
        return List.of(planTiered("partner.catalog.read", "/api/v1/partner/catalog/**", PER_CLIENT_ID_JWT_SUB),
                planTiered("partner.orders.write", "/api/v1/partner/orders/**", PER_CLIENT_ID_JWT_SUB),
                planTiered("partner.shop.sync", "/api/v1/partner/shop/**", PER_CLIENT_ID_JWT_SUB),
                policy("inbound.shop", "/api/v1/integrations/shops/{id}/**", "per shopConnection id", 240, "1m"),
                policy("inbound.shop.ip", "/api/v1/integrations/shops/**", PER_IP, WEBHOOKS_POR_IP, "1m"),
                policy("storefront", "/api/v1/rate-limits, /api/v1/invoices", PER_IP, 60, "1m"),
                policy("storefront.web", "/api/catalog/**, /api/search, ... (navegación pública)", PER_IP, 100, "1m"),
                policy("review.ip.pre", "POST /api/catalog/products/{id}/reviews (antes del cuerpo)", PER_IP, 30, "1h"),
                policy("review.ip", "POST /api/catalog/products/{id}/reviews", PER_IP, 10, "1h"),
                policy("review.user.hour", "POST /api/catalog/products/{id}/reviews", "per authenticated user", 3,
                        "1h"),
                policy("review.user.day", "POST /api/catalog/products/{id}/reviews", "per authenticated user", 10,
                        "1d"),
                policy("chat.ask", "/api/chat", PER_USER_OR_IP, 15, "1m"),
                policy("cart.suggestions", "/api/catalog/cart-suggestions", PER_USER_OR_IP, 20, "1m"),
                policy("oauth.token", "/oauth2/token", PER_IP, 30, "1m"),
                policy("auth.login.api", "/api/auth/login", PER_IP, 10, "1m"),
                policy("auth.refresh", "/api/auth/refresh", PER_IP, 30, "1m"),
                policy("auth.register", "/api/auth/register", PER_IP, 5, "1h"),
                policy("auth.activate", "/api/auth/activate", PER_IP, 20, "1h"),
                policy("auth.reset.req", "/api/auth/password-reset/request", PER_IP, 20, "1h"),
                policy("auth.reset.conf", "/api/auth/password-reset/confirm", PER_IP, 5, "1h"));
    }

    private static Map<String, Object> policy(String name, String path, String scope, int capacity, String period) {
        return Map.of("name", name, "path", path, "scope", scope, "capacity", capacity, "period", period);
    }

    /** Política partner con cuota diferenciada por plan (sandbox vs paid). */
    private static Map<String, Object> planTiered(String name, String path, String scope) {
        return Map.of("name", name, "path", path, "scope", scope, "period", "1m", "tiers", Map.of(SANDBOX, 1, PAID, 5));
    }

    private enum Scope {
        IP, PARTNER, PATH_SEG_3
    }

    private record RateRule(String name, Scope scope, long capacity, Duration period) {
    }

    /**
     * Gancho de pruebas: deja la cuota a cero entre casos.
     *
     * <p>Antes vaciaba SOLO el mapa local, que en la aplicación real no se rellena nunca: en cuanto hay
     * una {@link BucketFactory} inyectada —siempre, salvo en las pruebas unitarias de este filtro, que
     * usan el constructor sin argumentos— los cubos viven dentro de la factoría. El método prometía
     * «wipe state between tests» y no vaciaba nada, así que la cuota que gastaba un caso se arrastraba
     * al siguiente y aparecían 429 donde el caso medía 401/403.
     */
    public void reset() {
        buckets.vacia();
        if (bucketFactory != null) {
            bucketFactory.clear();
        }
    }
}
