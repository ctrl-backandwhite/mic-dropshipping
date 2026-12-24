package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El mapeo de los 431 códigos de trayectoria de 4PX.
 *
 * <p>Lo que estas pruebas defienden es la decisión de fondo: <b>la incidencia la decide el código
 * completo y no el tramo</b>. Dentro del tramo de aduana de exportación conviven catorce defectos de la
 * declaración y cuatro hitos de tránsito normal, y confundirlos tiene dos precios distintos y los dos
 * se pagan: tratar el tramo entero como problema levanta una alarma falsa cada vez que un paquete pasa
 * la aduana y le esconde al comprador el «despachado»; tratarlo entero como hito le manda un correo
 * diciéndole que su pedido ha sido decomisado.
 */
@DisplayName("Trayectoria de 4PX · el tramo da el estado, el código decide si es un problema")
class FourPxTrackSegmentTest {

    // ---------------------------------------------------------------- el tramo da el estado

    @Test
    void theSegmentComesFromTheMiddleLetterNotTheCodeLength() {
        // FPX_S_OKCC tiene dos letras más que FPX_S_OK y los dos son el mismo tramo: entregado.
        assertThat(FourPxTrackSegment.from("FPX_S_OK")).isEqualTo(FourPxTrackSegment.ENTREGADO);
        assertThat(FourPxTrackSegment.from("FPX_S_OKCC")).isEqualTo(FourPxTrackSegment.ENTREGADO);
    }

    @Test
    void deliveryIsTheOnlyThingThatMarksTheOrderDelivered() {
        assertThat(FourPxTrackSegment.ENTREGADO.status()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(FourPxTrackSegment.REPARTO_EN_DESTINO.status()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(FourPxTrackSegment.LINEA_PRINCIPAL.status()).isEqualTo(OrderStatus.SHIPPED);
    }

    /**
     * La primera milla y el almacén de origen son todavía «registrado en el transportista»: el paquete no
     * ha salido. Darlos por enviado adelantaría el correo de «en camino» y el reloj del plazo.
     */
    @Test
    void whatHasNotLeftChinaYetIsNotShipped() {
        assertThat(FourPxTrackSegment.PRIMERA_MILLA.status()).isEqualTo(OrderStatus.FORWARDED);
        assertThat(FourPxTrackSegment.ALMACEN_DE_ORIGEN.status()).isEqualTo(OrderStatus.FORWARDED);
        assertThat(FourPxTrackSegment.SALIDA_DEL_PROVEEDOR.status()).isEqualTo(OrderStatus.FORWARDED);
    }

    @Test
    void aCodeWithAnotherShapeIsNotForcedIntoASegment() {
        // Su propio ejemplo de respuesta devuelve "AA", que no coincide con ninguno de los 431. Hasta ver
        // una respuesta real de producción no se sabe si es un ejemplo rancio o un segundo sistema.
        assertThat(FourPxTrackSegment.from("AA")).isNull();
        assertThat(FourPxTrackSegment.from("FPX_")).isNull();
        assertThat(FourPxTrackSegment.from("FPX_Z_NADA")).isNull();
        assertThat(FourPxTrackSegment.from(null)).isNull();
    }

    // ---------------------------------------------------------------- el código decide la incidencia

    /**
     * Los cuatro del tramo de aduana que NO son un problema. {@code FPX_Q_ECC} es además un hito que el
     * comprador quiere ver: su paquete ha pasado la aduana china.
     */
    @ParameterizedTest(name = "{0} es tránsito normal, no una incidencia")
    @ValueSource(strings = {"FPX_Q_UEPC", "FPX_Q_AAEC", "FPX_Q_ECC", "FPX_Q_DFEC"})
    void theFourNormalCustomsProceduresAreNotIncidents(String codeText) {
        assertThat(FourPxCustomsIssue.isIncident(codeText)).isFalse();
        assertThat(FourPxTrackSegment.from(codeText)).isEqualTo(FourPxTrackSegment.ADUANA_DE_EXPORTACION);
    }

    @ParameterizedTest(name = "{0} sí es una incidencia del panel")
    @ValueSource(strings = {"FPX_Q_IP", "FPX_Q_IH", "FPX_Q_HL", "FPX_Q_NW", "FPX_Q_MN", "FPX_Q_PD", "FPX_Q_VE",
            "FPX_Q_DE", "FPX_Q_ER", "FPX_Q_AC", "FPX_Q_HEC", "FPX_Q_ECR", "FPX_Q_ECCD", "FPX_Q_ECI", "FPX_Y_OVER",
            "FPX_Y_DS"})
    void theSixteenProblemsAreIncidents(String codeText) {
        assertThat(FourPxCustomsIssue.isIncident(codeText)).isTrue();
        assertThat(FourPxCustomsIssue.explain(codeText)).isNotBlank();
    }

    @Test
    void aNormalTransitMilestoneIsNeverAnIncident() {
        assertThat(FourPxCustomsIssue.isIncident("FPX_M_HA")).isFalse();
        assertThat(FourPxCustomsIssue.isIncident("FPX_S_OK")).isFalse();
        assertThat(FourPxCustomsIssue.isIncident("FPX_D_FAD")).isFalse();
    }

    /**
     * El sesgo para lo desconocido, y es deliberado: un código nuevo del tramo de aduana vale más que lo
     * vea un administrador que mandarle al comprador un correo con el texto literal del transportista.
     */
    @Test
    void anUnknownCodeOfTheCustomsSegmentIsTreatedAsAProblem() {
        assertThat(FourPxCustomsIssue.isIncident("FPX_Q_LOQUESEA")).isTrue();
        assertThat(FourPxCustomsIssue.of("FPX_Q_LOQUESEA")).isNull();
        assertThat(FourPxCustomsIssue.explain("FPX_Q_LOQUESEA")).contains("no tenemos catalogado");
    }

    @Test
    void anUnknownCodeOfANormalSegmentRaisesNoAlarm() {
        assertThat(FourPxCustomsIssue.isIncident("FPX_M_LOQUESEA")).isFalse();
    }

    @Test
    void aCodeWithAnotherShapeIsNotAnIncident() {
        assertThat(FourPxCustomsIssue.isIncident("AA")).isFalse();
        assertThat(FourPxCustomsIssue.isIncident(null)).isFalse();
    }

    // ---------------------------------------------------------------- de quién es la culpa

    /**
     * Separa «corrige el producto y relanza» de «esto ya no se recupera», y eso decide si tiene sentido
     * volver a intentar el envío.
     */
    @Test
    void foreignBrandAndWrongTariffLineAreFixedInTheCatalog() {
        assertThat(FourPxCustomsIssue.MARCA_AJENA.ourFault()).isTrue();
        assertThat(FourPxCustomsIssue.PARTIDA_INCOMPLETA.ourFault()).isTrue();
        assertThat(FourPxCustomsIssue.MARCA_AJENA.cause()).contains("marca");
    }

    @Test
    void aSeizureIsNotFixedByCorrectingTheSheet() {
        assertThat(FourPxCustomsIssue.DECOMISADO.ourFault()).isFalse();
        assertThat(FourPxCustomsIssue.DESTRUIDO_EN_DESTINO.ourFault()).isFalse();
    }

    @Test
    void theSixteenCodesAreDistinctAndNoneEmpty() {
        // Un código repetido haría que `of` devolviera siempre el primero y la causa enseñada fuera otra.
        assertThat(FourPxCustomsIssue.values()).extracting(FourPxCustomsIssue::code).doesNotHaveDuplicates()
                .allSatisfy(c -> assertThat(c).startsWith("FPX_"));
        assertThat(FourPxCustomsIssue.values()).hasSize(16);
    }
}
