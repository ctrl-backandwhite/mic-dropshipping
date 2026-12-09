package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.domain.enums.EstadoDelAlmacen;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient.CreateRequest;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient.Outcome;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.YunFulfillmentClient.RemoteOrder;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * El cliente SOAP contra un servidor local que responde con los sobres REALES del OMS (los de la
 * documentación, y los de Failure/lista medidos contra producción el 3-dic-2026 con llamadas de solo
 * lectura). No usa credenciales verdaderas: el token y la clave de aquí son inventados.
 */
class YunFulfillmentClientTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOKEN = "token-de-prueba";
    private static final String KEY = "clave-de-prueba";

    /** Sobre de éxito de createConsolidationOrder, tal cual el PDF (§4). */
    private static final String SUCCESS_CREATE = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><SOAP-ENV:Envelope"
            + " xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\" xmlns:ns1=\"http://www.example.org/Ec/\">"
            + "<SOAP-ENV:Body><ns1:callServiceResponse><response>{\"ask\":\"Success\",\"message\":\"Success\","
            + "\"order_code\":\"000094251202000004\"}</response></ns1:callServiceResponse></SOAP-ENV:Body>"
            + "</SOAP-ENV:Envelope>";

    /** Failure REAL medido en producción: credenciales inválidas. errCode llega como número. */
    private static final String FAILURE = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><SOAP-ENV:Envelope"
            + " xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\" xmlns:ns1=\"http://www.example.org/Ec/\">"
            + "<SOAP-ENV:Body><ns1:callServiceResponse><response>{\"ask\":\"Failure\",\"message\":\"appToken\\/appKey"
            + "\\u975e\\u6cd5\",\"Error\":{\"errMessage\":\"appToken\\/appKey\\u975e\\u6cd5\",\"errCode\":50001}}"
            + "</response></ns1:callServiceResponse></SOAP-ENV:Body></SOAP-ENV:Envelope>";

    private HttpServer server;
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String reply = SUCCESS_CREATE;
    private YunFulfillmentClient client;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/default/svc/web-service", ex -> {
            lastBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = reply.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        client = clientFor("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static YunFulfillmentClient clientFor(String baseUrl) {
        YunFulfillmentClient c = new YunFulfillmentClient();
        ReflectionTestUtils.setField(c, "baseUrl", baseUrl);
        ReflectionTestUtils.setField(c, "appToken", TOKEN);
        ReflectionTestUtils.setField(c, "appKey", KEY);
        return c;
    }

    private static CreateRequest request(boolean verify) {
        return new CreateRequest("CNCHASHAN", "多个快递一个YT单", List.of("SF123", "JT456"), List.of("YT999"),
                "Consolidar en un solo envío", verify);
    }

    @Test
    void unaRespuestaSuccessDevuelveElNumeroDeOrdenDelAlmacen() {
        Outcome out = client.createConsolidationOrder(request(true));

        assertThat(out.success()).isTrue();
        assertThat(out.orderCode()).isEqualTo("000094251202000004");
        assertThat(out.errMessage()).isNull();
    }

    @Test
    void unaRespuestaFailureNoEsUnaExcepcionYConservaElMotivoDelAlmacen() {
        // Qué se rompería: si un Failure lanzara excepción, el motivo exacto se perdería y el admin vería
        // «fallo genérico» en vez de «appToken/appKey inválido» o «YT duplicado».
        reply = FAILURE;

        Outcome out = client.createConsolidationOrder(request(true));

        assertThat(out.success()).isFalse();
        assertThat(out.orderCode()).isNull();
        assertThat(out.errCode()).isEqualTo("50001");
        assertThat(out.errMessage()).isEqualTo("appToken/appKey非法");
        assertThat(out.reason()).isEqualTo("[50001] appToken/appKey非法");
    }

    @Test
    void elSobreLlevaElServicioLasCredencialesYLosParametrosExactosDelPdf() throws IOException {
        client.createConsolidationOrder(request(false));

        String body = lastBody.get();
        assertThat(body).contains("<service>createConsolidationOrder</service>")
                .contains("<appToken>" + TOKEN + "</appToken>").contains("<appKey>" + KEY + "</appKey>");
        String paramsJson = body.substring(body.indexOf("<paramsJson>") + 12, body.indexOf("</paramsJson>"))
                .replace("&quot;", "\"").replace("&amp;", "&");
        JsonNode params = JSON.readTree(paramsJson);
        // El nombre del servicio va en chino EXACTO y varios números van separados por comas, sin espacios.
        assertThat(params.path("warehouse_code").asText()).isEqualTo("CNCHASHAN");
        assertThat(params.path("service_type_name").asText()).isEqualTo("多个快递一个YT单");
        assertThat(params.path("domestic_number").asText()).isEqualTo("SF123,JT456");
        assertThat(params.path("tracking_number").asText()).isEqualTo("YT999");
        assertThat(params.path("comment").asText()).isEqualTo("Consolidar en un solo envío");
        // verify=0 es borrador: así se certifica sin que el almacén procese nada.
        assertThat(params.path("verify").asText()).isEqualTo("0");
    }

    @Test
    void conVerifyEncendidoElSobreManda1AlaRevisionDelAlmacen() throws IOException {
        client.createConsolidationOrder(request(true));

        assertThat(lastBody.get()).contains("verify&quot;:&quot;1&quot;");
    }

    @Test
    void sinNotaNoSeMandaElCampoComment() {
        // «更换包装» no admite observaciones: mandar el campo, aunque sea vacío, invalidaría la orden.
        client.createConsolidationOrder(
                new CreateRequest("CNCHASHAN", "更换包装", List.of("SF123"), List.of("YT999"), "", true));

        assertThat(lastBody.get()).doesNotContain("comment");
    }

    @Test
    void losCaracteresXmlDelContenidoViajanEscapadosYNoRompenElSobre() {
        client.createConsolidationOrder(
                new CreateRequest("CNCHASHAN", "更换包装", List.of("A&B<1>"), List.of("YT1"), "nota \"x\" & 'y'", true));

        assertThat(lastBody.get()).doesNotContain("A&B<1>").contains("A&amp;B");
    }

    @Test
    void laListaDeOrdenesDevuelveLosYtParaAclararUnaCreacionDudosa() {
        reply = envelope("{\"ask\":\"Success\",\"message\":\"\",\"pagination\":{\"page\":1,\"pageSize\":\"100\"},"
                + "\"nextPage\":\"false\",\"count\":\"2\",\"data\":[{\"order_code\":\"0000942512020000A1\","
                + "\"service_type_name\":\"\\u591a\\u4e2a\\u5feb\\u9012\\u4e00\\u4e2aYT\\u5355\",\"order_status\":\"0\","
                + "\"domestic_number\":\"SF123,JT456\",\"tracking_number\":\"YT999\"},{\"order_code\":\"0000942512020000A2\","
                + "\"order_status\":\"4\",\"domestic_number\":\"X\",\"tracking_number\":\"YT111\"}]}");

        List<RemoteOrder> orders = client.listOrdersCreatedSince(Instant.parse("2026-12-03T00:00:00Z"));

        assertThat(orders).hasSize(2);
        assertThat(orders.get(0).orderCode()).isEqualTo("0000942512020000A1");
        assertThat(orders.get(0).serviceTypeName()).isEqualTo("多个快递一个YT单");
        assertThat(orders.get(0).trackingNumbers()).containsExactly("YT999");
        assertThat(orders.get(0).domesticNumbers()).containsExactly("SF123", "JT456");
        assertThat(orders.get(0).discarded()).isFalse();
        assertThat(orders.get(1).discarded()).isTrue();
        // La ventana de búsqueda va en la hora de China (UTC+8).
        assertThat(lastBody.get()).contains("create_date_from&quot;:&quot;2026-12-03 08:00:00");
    }

    @Test
    void laListaVaciaRealDeProduccionNoDaOrdenes() {
        reply = envelope("{\"ask\":\"Success\",\"message\":\"\",\"pagination\":{\"page\":1,\"pageSize\":\"5\"},"
                + "\"nextPage\":\"false\",\"count\":\"0\",\"data\":[]}");

        assertThat(client.listOrdersCreatedSince(Instant.now())).isEmpty();
    }

    @Test
    void laListaPaginaMientrasElAlmacenDigaNextPageTrue() {
        reply = envelope("{\"ask\":\"Success\",\"message\":\"\",\"nextPage\":\"true\",\"count\":\"1\",\"data\":"
                + "[{\"order_code\":\"P1\",\"order_status\":\"0\",\"domestic_number\":\"\",\"tracking_number\":\"YT1\"}]}");

        // Siempre «hay siguiente»: se corta en el tope de páginas en vez de girar sin fin.
        assertThat(client.listOrdersCreatedSince(Instant.now())).hasSize(5);
    }

    @Test
    void unFailureDeLaListaSeTrataComoFalloDeTransporteNoComoListaVacia() {
        // Qué se rompería: tomar un Failure por «lista vacía» haría concluir que la orden dudosa NO existe
        // y recrearla, duplicando la orden en el almacén.
        reply = FAILURE;

        assertThatThrownBy(() -> client.listOrdersCreatedSince(Instant.now()))
                .isInstanceOf(YunFulfillmentException.class).hasMessageContaining("50001");
    }

    @Test
    void unHttp500PuedeHaberLlegadoAlAlmacenYSeMarcaComoDudoso() {
        status = 500;
        reply = "<error/>";

        assertThatThrownBy(() -> client.createConsolidationOrder(request(true)))
                .isInstanceOfSatisfying(YunFulfillmentException.class,
                        e -> assertThat(e.requestMayHaveReached()).isTrue())
                .hasMessageContaining("HTTP 500");
    }

    @Test
    void unaRespuestaSinElementoResponseEsUnFalloDeProtocolo() {
        reply = "<Envelope><Body/></Envelope>";

        assertThatThrownBy(() -> client.createConsolidationOrder(request(true)))
                .isInstanceOf(YunFulfillmentException.class).hasMessageContaining("<response>");
    }

    @Test
    void unaRespuestaQueNoEsXmlNiJsonSeRechazaSinTragarse() {
        reply = "esto no es xml";

        assertThatThrownBy(() -> client.createConsolidationOrder(request(true)))
                .isInstanceOf(YunFulfillmentException.class);
    }

    @Test
    void unaRespuestaConDoctypeSeRechazaPorSeguridad() {
        // La respuesta viene de fuera: una entidad externa (XXE) no puede resolverse.
        reply = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><r><response>&x;"
                + "</response></r>";

        assertThatThrownBy(() -> client.createConsolidationOrder(request(true)))
                .isInstanceOf(YunFulfillmentException.class);
    }

    @Test
    void sinConexionLaPeticionNoLlegoAlAlmacenYSePuedeReintentarSinMiedo() throws IOException {
        int closedPort;
        try (ServerSocket s = new ServerSocket(0)) {
            closedPort = s.getLocalPort();
        }
        YunFulfillmentClient sinServidor = clientFor("http://127.0.0.1:" + closedPort);

        assertThatThrownBy(() -> sinServidor.createConsolidationOrder(request(true))).isInstanceOfSatisfying(
                YunFulfillmentException.class, e -> assertThat(e.requestMayHaveReached()).isFalse());
    }

    @Test
    void sinCredencialesNoSeLlamaAlAlmacen() {
        YunFulfillmentClient vacio = new YunFulfillmentClient();

        assertThat(vacio.hasCredentials()).isFalse();
        assertThatThrownBy(() -> vacio.createConsolidationOrder(request(true))).isInstanceOfSatisfying(
                YunFulfillmentException.class, e -> assertThat(e.requestMayHaveReached()).isFalse());
        assertThat(lastBody.get()).isNull();
    }

    @Test
    void elMensajeDeErrorNuncaLlevaLasCredenciales() {
        status = 500;

        assertThatThrownBy(() -> client.createConsolidationOrder(request(true))).satisfies(e -> {
            assertThat(e.getMessage()).doesNotContain(TOKEN).doesNotContain(KEY);
        });
    }

    @Test
    void failureSinMotivoTieneUnaFraseLegible() {
        Outcome out = new Outcome(false, null, null, null, null);

        assertThat(out.reason()).contains("sin motivo");
    }

    @Test
    void cancelarLlevaElOrderCodeYElMotivoYDevuelveSuccess() throws IOException {
        // Sobre de éxito de cancelConsolidationOrder, tal cual el PDF (§6).
        reply = envelope("{\"ask\":\"Success\",\"message\":\"Success\",\"order_code\":\"000094251202000001\"}");

        Outcome out = client.cancelConsolidationOrder("000094251202000001", "取消 pedido");

        assertThat(out.success()).isTrue();
        assertThat(lastBody.get()).contains("<service>cancelConsolidationOrder</service>");
        String body = lastBody.get();
        String paramsJson = body.substring(body.indexOf("<paramsJson>") + 12, body.indexOf("</paramsJson>"))
                .replace("&quot;", "\"").replace("&amp;", "&");
        JsonNode params = JSON.readTree(paramsJson);
        assertThat(params.path("order_code").asText()).isEqualTo("000094251202000001");
        assertThat(params.path("reason").asText()).isEqualTo("取消 pedido");
    }

    @Test
    void cancelarConFailureDevuelveElMotivoDelAlmacenSinExcepcion() {
        reply = FAILURE;

        Outcome out = client.cancelConsolidationOrder("X", "motivo");

        assertThat(out.success()).isFalse();
        assertThat(out.reason()).isEqualTo("[50001] appToken/appKey非法");
    }

    private static String envelope(String json) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><SOAP-ENV:Envelope xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/"
                + "soap/envelope/\" xmlns:ns1=\"http://www.example.org/Ec/\"><SOAP-ENV:Body><ns1:callServiceResponse>"
                + "<response>" + json + "</response></ns1:callServiceResponse></SOAP-ENV:Body></SOAP-ENV:Envelope>";
    }

    // ---------------------------------------------------------------- consultarOrden (getConsolidationOrderByCode)

    /** El sobre del PDF (§7) con la orden recién creada: nada ha llegado, todo en yuanes ("RMB" en la doc). */
    private static String envelopeDeData(String dataJson) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><SOAP-ENV:Envelope"
                + " xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\" xmlns:ns1=\"http://www.example.org/Ec/\">"
                + "<SOAP-ENV:Body><ns1:callServiceResponse><response>{\"ask\":\"Success\",\"message\":\"\",\"data\":"
                + dataJson.replace("&", "&amp;")
                + "}</response></ns1:callServiceResponse></SOAP-ENV:Body></SOAP-ENV:Envelope>";
    }

    private static final String ORDEN_DEL_PDF = "{\"order_code\":\"000094251202000004\",\"order_status\":\"0\","
            + "\"exceptions\":[],\"domestic_number\":\"nafmefafefe685752,ngoanfegnao57421\","
            + "\"date_create\":\"2025-12-02 17:12:21\",\"date_check\":null,\"date_offshelf\":null,"
            + "\"date_packed\":null,\"date_outbound\":null,\"arrival_details\":["
            + "{\"domestic_number\":\"nafmefafefe685752\",\"arrival_time\":null},"
            + "{\"domestic_number\":\"ngoanfegnao57421\",\"arrival_time\":null}],\"fee_details\":["
            + "{\"fee_type\":\"1\",\"fee_name\":\"a\",\"fee\":\"2.00\",\"currency_code\":\"RMB\"},"
            + "{\"fee_type\":\"1\",\"fee_name\":\"b\",\"fee\":\"3.00\",\"currency_code\":\"RMB\"},"
            + "{\"fee_type\":\"2\",\"fee_name\":\"c\",\"fee\":\"12.50\",\"currency_code\":\"CNY\"},"
            + "{\"fee_type\":\"3\",\"fee_name\":\"d\",\"fee\":\"99.00\",\"currency_code\":\"USD\"}]}";

    @Test
    void consultarUnaOrdenSinNovedadDevuelveRevisionConNadaLlegadoYLaSumaDeTarifasEnYuanes() {
        reply = envelopeDeData(ORDEN_DEL_PDF);

        EstadoDeOrdenDelAlmacen e = client.consultarOrden("000094251202000004");

        assertThat(lastBody.get()).contains("getConsolidationOrderByCode").contains("000094251202000004");
        assertThat(e.estado()).isEqualTo(EstadoDelAlmacen.EN_REVISION);
        assertThat(e.llegadas()).containsOnlyKeys("nafmefafefe685752", "ngoanfegnao57421");
        assertThat(e.llegadas().values()).containsOnlyNulls();
        assertThat(e.reempaquetadoEl()).isNull();
        assertThat(e.salidaEl()).isNull();
        assertThat(e.incidencias()).isEmpty();
        // Qué se rompe: sumar la tarifa en dólares como si fueran yuanes inflaría el coste del almacén.
        assertThat(e.costeCnyCents()).isEqualTo(1750L);
    }

    @Test
    void lasFechasDelAlmacenSeLeenEnHoraDeChinaYNoEnUtc() {
        reply = envelopeDeData("{\"order_status\":\"2\",\"exceptions\":[],\"arrival_details\":["
                + "{\"domestic_number\":\"SF1\",\"arrival_time\":\"2026-12-07 08:30:00\"},"
                + "{\"domestic_number\":\"SF2\",\"arrival_time\":null}],"
                + "\"date_packed\":\"2026-12-08 10:00:00\",\"date_outbound\":\"2026-12-09 00:30:00\",\"fee_details\":[]}");

        EstadoDeOrdenDelAlmacen e = client.consultarOrden("X");

        assertThat(e.estado()).isEqualTo(EstadoDelAlmacen.ENVIADA);
        // Qué se rompe: leerlas como UTC adelantaría ocho horas la llegada y la salida que ve el admin.
        assertThat(e.llegadas().get("SF1")).isEqualTo(Instant.parse("2026-12-07T00:30:00Z"));
        assertThat(e.llegadas().get("SF2")).isNull();
        assertThat(e.reempaquetadoEl()).isEqualTo(Instant.parse("2026-12-08T02:00:00Z"));
        assertThat(e.salidaEl()).isEqualTo(Instant.parse("2026-12-08T16:30:00Z"));
    }

    @Test
    void unaFechaCeroOEnBlancoCuentaComoNoLlegada() {
        reply = envelopeDeData("{\"order_status\":\"1\",\"exceptions\":[],\"arrival_details\":["
                + "{\"domestic_number\":\"SF1\",\"arrival_time\":\"0000-00-00 00:00:00\"},"
                + "{\"domestic_number\":\"SF2\",\"arrival_time\":\"\"}],\"date_packed\":\"\",\"fee_details\":[]}");

        EstadoDeOrdenDelAlmacen e = client.consultarOrden("X");

        assertThat(e.llegadas().values()).containsOnlyNulls();
        assertThat(e.reempaquetadoEl()).isNull();
    }

    @Test
    void lasIncidenciasSeDevuelvenComoTextoLegible() {
        reply = envelopeDeData("{\"order_status\":\"3\",\"exceptions\":[{\"exception_type\":\"Sin pedido\","
                + "\"exception_info\":\"No coincide el nacional\"},{\"exception_type\":\"\",\"exception_info\":\"Bulto roto\"}],"
                + "\"arrival_details\":[],\"fee_details\":[]}");

        EstadoDeOrdenDelAlmacen e = client.consultarOrden("X");

        assertThat(e.estado()).isEqualTo(EstadoDelAlmacen.INCIDENCIA);
        assertThat(e.incidencias()).containsExactly("Sin pedido: No coincide el nacional", "Bulto roto");
    }

    @Test
    void unCodigoDeEstadoQueNoConocemosNoRompeYDejaElEstadoVacio() {
        reply = envelopeDeData("{\"order_status\":\"9\",\"exceptions\":[],\"arrival_details\":[],\"fee_details\":[]}");

        EstadoDeOrdenDelAlmacen e = client.consultarOrden("X");

        // Qué se rompe: el almacén estrena un estado y el seguimiento de TODAS las órdenes se cae.
        assertThat(e.estado()).isNull();
        assertThat(e.codigoEstado()).isEqualTo("9");
    }

    @Test
    void elSoapFaultDeMemoriaDelAlmacenEsAlmacenNoRespondeConSuMotivo() {
        // Medido el 9-dic-2026 contra producción: HTTP 500 con este Fault en getConsolidationOrderByCode.
        status = 500;
        reply = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><SOAP-ENV:Envelope"
                + " xmlns:SOAP-ENV=\"http://schemas.xmlsoap.org/soap/envelope/\"><SOAP-ENV:Body><SOAP-ENV:Fault>"
                + "<faultcode>SOAP-ENV:Server</faultcode><faultstring>Allowed memory size of 134217728 bytes exhausted"
                + " (tried to allocate 4096 bytes)</faultstring></SOAP-ENV:Fault></SOAP-ENV:Body></SOAP-ENV:Envelope>";

        assertThatThrownBy(() -> client.consultarOrden("YF08949261207000001")).isInstanceOf(AlmacenNoResponde.class)
                .hasMessageContaining("Allowed memory size of 134217728 bytes exhausted");
    }

    @Test
    void unFailureDeNegocioAlConsultarTambienEsAlmacenNoResponde() {
        reply = FAILURE;

        assertThatThrownBy(() -> client.consultarOrden("X")).isInstanceOf(AlmacenNoResponde.class);
    }

    @Test
    void unCorteDeConexionAlConsultarEsAlmacenNoResponde() {
        server.stop(0);

        assertThatThrownBy(() -> client.consultarOrden("X")).isInstanceOf(AlmacenNoResponde.class);
    }
}
