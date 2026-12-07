package com.nexaplatform.dropshipping.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Sondeo del entorno de pruebas REAL de 4PX ({@code open-test.4px.com}).
 *
 * <p><b>Se salta sola sin credenciales</b>, y eso no es una comodidad: así no toca la red en
 * integración continua, donde una prueba que depende de un tercero convierte un servicio caído en una
 * construcción roja. Para ejecutarla:
 *
 * <pre>
 * set -a; . ~/.config/nx036/fourpx.env; set +a
 * mvn test -Dtest=FourPxSandboxProbeTest
 * </pre>
 *
 * <p>Las credenciales viven en {@code ~/.config/nx036/fourpx.env} (fichero {@code 600}, directorio
 * {@code 700}) y <b>no entran en el repositorio</b>: son las compartidas que 4PX publica en su guía de
 * incorporación, así que lo que se crea con ellas lo ve cualquiera que las use. No se manda ahí ningún
 * dato real de un comprador.
 *
 * <p>Lo que comprueba es el contrato que ningún documento de 4PX describe bien, y que es donde una
 * integración se rompe en silencio: que la firma que derivamos de su SDK <b>la acepta su servidor</b>,
 * que «no existe» llega como un ÉXITO con la lista vacía y que una firma inválida se clasifica como
 * fallo permanente en vez de reintentarse para siempre.
 *
 * <p>Lo que <b>no</b> puede comprobar: la cotización, el seguimiento y la corrección de peso. Esas tres
 * interfaces solo existen en producción («只支持生产环境调用»), así que el precio que el checkout
 * enseñaría con 4PX <b>no está probado</b> hasta apuntar allí.
 */
@DisplayName("4PX · sondeo del sandbox real (se salta sin credenciales)")
@EnabledIfEnvironmentVariable(named = "FOURPX_APP_KEY", matches = ".+")
class FourPxSandboxProbeTest {

    /** Un número de pedido que no puede existir en su sistema, para provocar el «no existe». */
    private static final String REF_INVENTADA = "NX036-PROBE-NO-EXISTE-0001";

    private FourPxClient cliente(String appSecret) {
        FourPxClient cliente = new FourPxClient();
        ReflectionTestUtils.setField(cliente, "baseUrl",
                System.getenv().getOrDefault("FOURPX_BASE_URL", "https://open-test.4px.com"));
        ReflectionTestUtils.setField(cliente, "appKey", System.getenv("FOURPX_APP_KEY"));
        ReflectionTestUtils.setField(cliente, "appSecret", appSecret);
        ReflectionTestUtils.setField(cliente, "language", "en");
        return cliente;
    }

    private FourPxClient cliente() {
        return cliente(System.getenv("FOURPX_APP_SECRET"));
    }

    /**
     * La firma. Es lo único que no está documentado en ninguna de sus dos fuentes: sale de
     * {@code com.fpx.api.utils.SignUtil} de su SDK, y esta prueba es la que dice si su servidor piensa
     * lo mismo que su SDK.
     */
    @Test
    void suServidorAceptaLaFirmaQueDerivamosDeSuSdk() {
        FourPxResponse respuesta = cliente().call("ds.xms.logistics_product.getlist", "1.0.0",
                new FourPxRequests.LogisticsProducts("5"));

        assertThat(respuesta.ok()).as("la firma del SDK no es la que espera su servidor").isTrue();
    }

    /**
     * Los canales que la cuenta tiene REALMENTE abiertos.
     *
     * <p>No se afirma nada sobre cuáles son: estas credenciales son del sandbox compartido y sus canales
     * no dicen nada de los nuestros. Lo que se comprueba es que la interfaz responde con la forma
     * esperada, que es de donde tendrá que salir el código de canal cuando haya cuenta propia — su
     * catálogo público es comercial y no dice qué puede usar una cuenta.
     */
    @Test
    void losCanalesAbiertosLleganConSuCodigoYSuNombre() {
        FourPxResponse respuesta = cliente().call("ds.xms.logistics_product.getlist", "1.0.0",
                new FourPxRequests.LogisticsProducts("5"));

        assertThat(respuesta.hasData()).isTrue();
        for (JsonNode canal : respuesta.data()) {
            assertThat(canal.path("logistics_product_code").asText("")).isNotBlank();
        }
    }

    /**
     * 🔴 La trampa que rompe la idempotencia si se lee mal.
     *
     * <p>Consultar un pedido inventado <b>NO</b> devuelve el {@code DS000017} que documentan: devuelve
     * un ÉXITO con {@code data} vacío. Código que compruebe {@code result} y dé por hecho que hay datos
     * trata un pedido inexistente como correcto — y entonces el alta idempotente «reutiliza» una guía
     * que no existe.
     */
    @Test
    void unPedidoQueNoExisteLlegaComoExitoConLaListaVacia() {
        FourPxResponse respuesta = cliente().call("ds.xms.order.get", "1.1.0",
                new FourPxRequests.GetOrder(REF_INVENTADA));

        assertThat(respuesta.ok()).as("«no existe» llega como fallo, no como éxito vacío").isTrue();
        assertThat(respuesta.hasData()).as("devolvió datos de un pedido que no existe").isFalse();
    }

    /**
     * Una firma inválida tiene que ser PERMANENTE.
     *
     * <p>Si se clasificara como transitoria, un despliegue con la AppKey mal puesta reintentaría cada
     * minuto para siempre sin que nadie se enterara, en vez de caer de inmediato en la bandeja de
     * incidencias. Y el código HTTP es 200 también aquí, así que el único que lo delata es {@code result}.
     */
    @Test
    void conLaFirmaMalElFalloEsPermanenteYSeExplicaEnEspanol() {
        FourPxClient conSecretoMalo = cliente("secreto-que-no-es-el-nuestro");

        assertThatThrownBy(() -> conSecretoMalo.call("ds.xms.logistics_product.getlist", "1.0.0",
                new FourPxRequests.LogisticsProducts("5"))).isInstanceOf(FulfillmentFailure.class)
                .hasMessageContaining("firma").extracting(e -> ((FulfillmentFailure) e).kind())
                .isEqualTo(FulfillmentFailure.Kind.PERMANENT);
    }
}
