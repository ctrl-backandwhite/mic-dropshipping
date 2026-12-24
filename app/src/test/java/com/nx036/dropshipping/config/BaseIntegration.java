package com.nx036.dropshipping.config;

import com.nx036.dropshipping.application.service.CarrierRateService;
import com.nx036.dropshipping.application.service.MarginService;
import com.nx036.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.infrastructure.security.RateLimitFilter;
import com.nx036.dropshipping.testsupport.TestContainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.time.Duration;
import java.util.List;

/**
 * Base de los tests de integración de ENDPOINT (Fase 4): arranca el contexto completo con un servidor
 * real en puerto aleatorio + Postgres de Testcontainers, expone un {@link WebTestClient} apuntando al
 * servidor y un {@link JwtTestUtil} para autenticar por rol. Limpia las tablas antes de cada test.
 *
 * <p>Sin core: {@link TestContainersConfiguration} y {@link JwtTestUtil} se importan desde este repo.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({TestContainersConfiguration.class, JwtTestUtil.class})
public abstract class BaseIntegration {

    @LocalServerPort
    private int port;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected JwtTestUtil jwt;

    /**
     * Sin broker real en los tests, {@code kafkaTemplate.send(...)} bloquea {@code max.block.ms}
     * (60s) buscando metadata y revienta el arranque. Lo mockeamos: los envíos (fire-and-forget,
     * p.ej. product.ingested) quedan en no-op. Si un test necesita verificar publicación, stubea aquí.
     */
    @MockitoBean
    protected KafkaTemplate<String, Object> kafkaTemplate;

    protected WebTestClient client;

    @Autowired(required = false)
    private CacheManager cacheManager;

    /** Su caché de tasas vive fuera del {@link CacheManager}; ver {@link #vaciarCaches()}. */
    @Autowired(required = false)
    private CurrencyRateService currencyRateService;

    /** Lo mismo con las reglas de margen y el ajuste MOQ; ver {@link #vaciarCaches()}. */
    @Autowired(required = false)
    private MarginService marginService;

    /** Y con la tarifa del transportista, que gobierna porte y arancel; ver {@link #vaciarCaches()}. */
    @Autowired(required = false)
    private CarrierRateService carrierRateService;

    /**
     * El filtro de límite de peticiones, para devolverle la cuota entre pruebas.
     *
     * <p>Los buckets viven en la JVM y el contexto de Spring se comparte entre clases: sin reiniciarlo,
     * una clase que hace muchas peticiones agota la cuota de la IP y la SIGUIENTE recibe 429 sin que nada
     * esté mal en lo que prueba. No se apaga el límite: hay pruebas que verifican justamente que corta al
     * pasar del tope, y apagarlo las dejaría sin objeto.
     */
    @Autowired(required = false)
    private RateLimitFilter rateLimitFilter;

    @BeforeEach
    void setUpClientAndCleanDb() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(30)).build();
        cleanAllTables();
        sembrarElContratoDeLasLineas();
        vaciarCaches();
        if (rateLimitFilter != null) {
            rateLimitFilter.reset();
        }
    }

    /**
     * Vacía las cachés de aplicación además de las tablas.
     *
     * <p>Vaciar solo la base NO deja el sistema limpio: Caffeine vive en la JVM y el contexto de Spring se
     * comparte entre clases de prueba, así que lo que una dejó cacheado —listados, fichas, precios,
     * resultados de búsqueda— sobrevive al TRUNCATE y la siguiente lo lee como si fuera suyo. Un test cuyo
     * resultado depende de quién se ejecutó antes no certifica nada.
     *
     * <p>Y no basta con las del {@link CacheManager}: {@link CurrencyRateService} lleva su PROPIA caché en
     * memoria, con una ventana de cinco minutos que ningún vaciado alcanzaba. Como {@link #cleanAllTables()}
     * borra también {@code currency_rate}, la caché y la base quedaban descolgadas: durante los primeros
     * cinco minutos de vida de la JVM el proceso seguía sirviendo las tasas que sembró la migración —así
     * que una clase sola pasaba— y, al vencer la ventana dentro de una clase que no repone divisas, la
     * recarga dejaba la caché VACÍA y con sello nuevo otros cinco minutos. A partir de ahí, toda lectura
     * del catálogo con precio en yuanes respondía 404 «Unknown source currency: CNY»: eran los 12 casos de
     * búsqueda y los 5 de la API de partners que solo fallaban con la suite entera. Invalidándola aquí, la
     * siguiente lectura la reconstruye con las divisas que haya sembrado el test que está corriendo.
     *
     * <p><b>Y exactamente lo mismo con {@link MarginService}</b>, que se quedó fuera cuando se arregló lo
     * anterior. Cachea las reglas de margen y el ajuste MOQ con la misma ventana de cinco minutos. El
     * {@code TRUNCATE} se lleva esas filas, así que el precio que calculaba dependía de lo que hubiera
     * dejado otra clase de prueba: {@code CatalogFlowIT} daba precios DISTINTOS en cada vuelta del
     * circuito —4,21 frente a 2,55 para el mismo producto— con las mismas filas en la base, y sus
     * pruebas de orden y de filtro por precio fallaban solo allí. Un factor del margen a la mitad frente
     * al margen entero explica la diferencia.
     *
     * <p>Y la tercera de la misma familia, {@link CarrierRateService}: otra caché propia de cinco
     * minutos, con las tarifas de porte por país y canal. Nadie la vaciaba tampoco. Todavía no ha dado
     * un fallo —no hay ninguna clase que siembre tarifas y otra que dependa de no tenerlas— pero
     * gobierna el porte y el arancel, así que el día que lo dé costará lo mismo que este.
     *
     * <p>La lección, para la próxima caché que alguien escriba a mano: <b>si no la gestiona el
     * {@link CacheManager}, este método no la ve</b>, y el síntoma no es un fallo claro sino una prueba
     * que pasa sola y falla acompañada.
     */
    protected void vaciarCaches() {
        if (currencyRateService != null) {
            currencyRateService.invalidateCache();
        }
        if (marginService != null) {
            marginService.invalidateCache();
        }
        if (carrierRateService != null) {
            carrierRateService.invalida();
        }
        if (cacheManager == null) {
            return;
        }
        for (String nombre : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(nombre);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    /**
     * Repone lo que el {@code TRUNCATE} se lleva y un pedido ya no puede vender sin: el contrato de las
     * líneas de transporte y una partida arancelaria por defecto en los productos.
     *
     * <p><b>Por qué.</b> Un canal sin fila en {@code carrier_channel_rule} ya NO es «admite todo»: no se
     * ofrece ni se emite, y un producto sin partida no cotiza por ningún canal. Antes las pruebas de
     * integración no sembraban ni lo uno ni lo otro y creaban pedidos igualmente, que es justo el hueco
     * que se cerró. Las doce líneas son las de la migración v186, para que las pruebas vean el contrato
     * real; la partida por defecto (6912, cerámica: mercancía general) la ponen los productos que los
     * tests insertan sin ella. Un test que quiera un producto sin partida la anula con un
     * {@code UPDATE ... SET hs_code = NULL} tras insertarlo.
     */
    protected void sembrarElContratoDeLasLineas() {
        jdbcTemplate.update("""
                INSERT INTO carrier_channel_rule (carrier, channel_code, capitulos_admitidos, admite_bateria) VALUES
                ('YUNEXPRESS', 'FZZXR', '61,62,6401,6402,6404,640520,65', false), ('YUNEXPRESS', 'THPHR', NULL, false),
                ('YUNEXPRESS', 'THZXR', NULL, true), ('YUNEXPRESS', 'ZBZXRPH', NULL, false),
                ('YUNEXPRESS', 'DHZXRPH', NULL, false), ('FOURPX', 'S1427', '61,62,65,6302', false),
                ('FOURPX', 'S5234', '61,62,65,6302', false), ('FOURPX', 'S5537', '61,62,65,6302', false),
                ('FOURPX', 'QC', NULL, false), ('FOURPX', 'O5', NULL, false), ('FOURPX', 'S5058', NULL, false),
                ('FOURPX', 'S5554', NULL, false)
                ON CONFLICT (carrier, channel_code) DO NOTHING
                """);
        // Solo se altera la tabla cuando falta: el ALTER pide un cerrojo exclusivo y el trabajo de fondo
        // de la aplicación sigue vivo mientras se limpia.
        String porDefecto = jdbcTemplate
                .queryForObject("SELECT column_default FROM information_schema.columns WHERE table_name = 'product' "
                        + "AND column_name = 'hs_code' AND table_schema = 'public'", String.class);
        if (porDefecto == null) {
            jdbcTemplate.execute("ALTER TABLE product ALTER COLUMN hs_code SET DEFAULT '691200'");
        }
    }

    /** Cuántas veces se reintenta el vaciado cuando Postgres corta un interbloqueo. */
    private static final int INTENTOS_DE_VACIADO = 3;

    /** TRUNCATE de todas las tablas de negocio (deja fuera las de Liquibase). */
    protected void cleanAllTables() {
        // jwk_keys se excluye: la clave RSA activa se genera al arrancar el contexto (una sola vez);
        // si se truncara, JwtTestUtil no podría firmar tokens en los tests siguientes.
        //
        // El ORDER BY NO es cosmético. Sin él, `pg_tables` devuelve las filas en el orden en que están
        // en el catálogo, que cambia entre ejecuciones; y como `TRUNCATE a, b, c` toma un bloqueo
        // exclusivo por tabla EN EL ORDEN EN QUE SE LISTAN, cada pasada pedía los bloqueos en un orden
        // distinto. Eso es exactamente lo que se necesita para un interbloqueo por orden de bloqueo.
        List<String> tables = jdbcTemplate.queryForList("SELECT tablename FROM pg_tables WHERE schemaname = 'public' "
                + "AND tablename NOT LIKE 'databasechange%' AND tablename <> 'jwk_keys' " + "ORDER BY tablename",
                String.class);
        if (tables.isEmpty()) {
            return;
        }
        String joined = String.join(", ", tables.stream().map(t -> "\"" + t + "\"").toList());
        vaciaReintentandoElInterbloqueo("TRUNCATE TABLE " + joined + " RESTART IDENTITY CASCADE");
    }

    /**
     * Vacía reintentando si Postgres corta un interbloqueo.
     *
     * <p>Un orden estable quita la MITAD del problema: la que dependía de nosotros. La otra mitad no se
     * puede ordenar, porque la otra parte del ciclo es el trabajo de fondo de la aplicación —los
     * consumidores de Kafka, el vaciado de la bandeja de salida, los planificadores— que sigue vivo
     * mientras se limpia y toma sus bloqueos en el orden que le dicta el negocio, no el alfabético.
     *
     * <p>Lo que se rompía: UNA prueba al azar de las 996 moría por pasada, y nunca la misma. Un fallo
     * así no se lee como un defecto sino como «la batería es inestable», y una batería que siempre está
     * en rojo por un motivo que nadie mira deja de ser una puerta. El interbloqueo, además, lo detecta
     * Postgres y mata a UNA de las dos partes: cuando nos toca, la otra transacción ya ha terminado, así
     * que reintentar acto seguido basta.
     *
     * <p>Sin esperas por reloj a propósito —la norma del repositorio las prohíbe y aquí no hacen falta:
     * el detector de interbloqueos ya ha esperado su propio plazo antes de contestar.
     */
    private void vaciaReintentandoElInterbloqueo(String sentencia) {
        ConcurrencyFailureException ultimo = null;
        for (int intento = 1; intento <= INTENTOS_DE_VACIADO; intento++) {
            try {
                jdbcTemplate.execute(sentencia);
                return;
            } catch (ConcurrencyFailureException e) {
                ultimo = e;
            }
        }
        throw ultimo;
    }

    protected String bearer(String token) {
        return "Bearer " + token;
    }
}
