package com.nexaplatform.dropshipping.application.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.currency.CurrencyRateService;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierChannelRuleEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierDestinationTermsEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CurrencyRateEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierChannelRuleRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierDestinationTermsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * El valor declarado que cada transportista acepta en cada país.
 *
 * <p>Es un dato del CONTRATO de cada uno. Medido el 11-nov-2026: Serbia admite 50 EUR por 4PX
 * («不接受超过50欧的包裹») y el checkout cotizó y habría cobrado un pedido de 116 USD. El único tope que
 * el sistema conocía vivía en la regla del país y era el de otra línea.
 */
class CarrierContractServiceTest {

    private final CarrierChannelRuleRepository reglas = mock(CarrierChannelRuleRepository.class);
    private final CarrierDestinationTermsRepository condiciones = mock(CarrierDestinationTermsRepository.class);
    private final CurrencyRateService divisas = mock(CurrencyRateService.class);
    private final CarrierContractService contrato = new CarrierContractService(reglas, condiciones, divisas);

    @BeforeEach
    void unEuroSonUnDolarConDiez() {
        lenient().when(divisas.find("EUR")).thenReturn(Optional.of(new CurrencyRateEntity()));
        lenient().when(divisas.toUsd(any(BigDecimal.class), anyString()))
                .thenAnswer(l -> ((BigDecimal) l.getArgument(0)).multiply(new BigDecimal("1.10")));
    }

    private void condicion(String canal, String pais, String minimo, String maximo, String divisa, boolean estricto) {
        lenient()
                .when(condiciones.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase("FOURPX",
                        canal, pais))
                .thenReturn(Optional.of(CarrierDestinationTermsEntity.builder().carrier("FOURPX").channelCode(canal)
                        .countryCode(pais).valorMinimo(minimo == null ? null : new BigDecimal(minimo))
                        .valorMaximo(maximo == null ? null : new BigDecimal(maximo)).divisaValor(divisa)
                        .topeEstricto(estricto).active(true).build()));
    }

    @Test
    @DisplayName("Serbia por 4PX: 50 EUR entran, 50,01 no, y el límite se enseña en SU divisa")
    void elTopeSeAplicaEnLaDivisaDelContrato() {
        condicion("*", "RS", null, "50.00", "EUR", false);

        // 50 EUR = 55,00 USD al cambio de la prueba.
        assertThat(contrato.rechazoPorValor("FOURPX", "QC", "RS", 55_00)).as("el tope exacto se admite").isEmpty();
        assertThat(contrato.rechazoPorValor("FOURPX", "QC", "RS", 55_01)).contains("50 EUR");
    }

    @Test
    @DisplayName("un tope «menos de X» rechaza también el importe exacto")
    void elTopeEstrictoNoAdmiteElImporteExacto() {
        // Noruega: «不接受申报价值等于或超过3000NOK». No es un matiz: 3000 exactos se rechazan.
        condicion("*", "NO", null, "100.00", "USD", true);

        assertThat(contrato.rechazoPorValor("FOURPX", "QC", "NO", 99_99)).isEmpty();
        assertThat(contrato.rechazoPorValor("FOURPX", "QC", "NO", 100_00)).contains("100 USD");
    }

    @Test
    @DisplayName("por debajo del mínimo tampoco se acepta")
    void elMinimoTambienCuenta() {
        // Sudáfrica: «申报价格>5USD/票».
        condicion("*", "ZA", "5.00", null, "USD", false);

        assertThat(contrato.rechazoPorValor("FOURPX", "QC", "ZA", 4_99)).contains("mín. 5 USD");
        assertThat(contrato.rechazoPorValor("FOURPX", "QC", "ZA", 5_00)).isEmpty();
        assertThat(contrato.rechazoPorValor("FOURPX", "QC", "ZA", 900_00)).as("sin máximo no hay tope").isEmpty();
    }

    @Test
    @DisplayName("la condición del canal concreto manda sobre la general del transportista")
    void elCanalConcretoMandaSobreElComodin() {
        condicion("*", "US", null, "248.00", "USD", false);
        condicion("S5554", "US", null, "100.00", "USD", false);

        assertThat(contrato.rechazoPorValor("FOURPX", "S5554", "US", 150_00)).contains("100 USD");
        assertThat(contrato.rechazoPorValor("FOURPX", "QC", "US", 150_00)).isEmpty();
    }

    @Test
    @DisplayName("lo que el contrato no limita, pasa")
    void sinCondicionNoHayTope() {
        assertThat(contrato.rechazoPorValor("FOURPX", "QC", "UA", 5_000_00)).isEmpty();
        assertThat(contrato.rechazoPorValor("YUNEXPRESS", "THPHR", "RS", 5_000_00))
                .as("el tope de 4PX no es el de YunExpress").isEmpty();
        assertThat(contrato.rechazoPorValor(null, "QC", "RS", 5_000_00)).isEmpty();
    }

    @Test
    @DisplayName("una divisa sin cotización NO se lee como dólares")
    void unaDivisaDesconocidaNoSeInterpretaComoDolares() {
        // Leer «40.000 THB» como 40.000 USD dejaría pasar cualquier importe sin que nada lo delate.
        condicion("*", "TH", null, "40000.00", "THB", false);
        lenient().when(divisas.find("THB")).thenReturn(Optional.empty());

        assertThat(contrato.rechazoPorValor("FOURPX", "QC", "TH", 50_000_00))
                .as("sin cambio no se puede evaluar: no se inventa un tope").isEmpty();
    }

    @Test
    @DisplayName("una condición desactivada no se aplica")
    void laCondicionDesactivadaNoCuenta() {
        lenient()
                .when(condiciones.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase("FOURPX", "*",
                        "RS"))
                .thenReturn(Optional.of(CarrierDestinationTermsEntity.builder().carrier("FOURPX").channelCode("*")
                        .countryCode("RS").valorMaximo(new BigDecimal("50")).divisaValor("EUR").active(false).build()));

        assertThat(contrato.rechazoPorValor("FOURPX", "QC", "RS", 900_00)).isEmpty();
    }

    @Test
    @DisplayName("de una cotización con dos transportistas se señala solo la opción cuyo contrato no llega")
    void seSenalanSoloLasOpcionesQueNoLlegan() {
        condicion("*", "RS", null, "50.00", "EUR", false);
        ShippingOption deCuatroPx = new ShippingOption("QC", "Standard", 400, 15, 17, "FOURPX");
        ShippingOption deYunExpress = new ShippingOption("THPHR", "Global", 700, 5, 25, "YUNEXPRESS");
        ShippingQuote cotizacion = new ShippingQuote(true, "RS", 400, "4PX", "4PX", 15, 17, "EU",
                List.of(deCuatroPx, deYunExpress));

        assertThat(contrato.queNoAdmitenElValor(cotizacion, "RS", 116_00)).containsExactly(deCuatroPx);
        assertThat(contrato.queNoAdmitenElValor(cotizacion, "RS", 30_00)).isEmpty();
    }

    // ------------------------------------------------------------------ la regla de mercancía

    private void fila(String carrier, String canal, String capitulos, boolean bateria, boolean activa) {
        lenient().when(reglas.findByCarrierIgnoreCaseAndChannelCodeIgnoreCase(carrier, canal))
                .thenReturn(Optional.of(CarrierChannelRuleEntity.builder().carrier(carrier).channelCode(canal)
                        .capitulosAdmitidos(capitulos).admiteBateria(bateria).active(activa).build()));
    }

    @Test
    @DisplayName("un canal sin fila en la tabla de reglas NO es «admite todo»: es desconocido")
    void unCanalSinFilaEsDesconocido() {
        // Lo que se rompía: sin fila, la regla era SIN_RESTRICCION —cualquier mercancía, con batería— y un
        // canal nuevo que alguien olvidó sembrar se ofrecía para todo. No daba ningún error: el
        // transportista rechazaba el bulto en su almacén, con el pedido ya cobrado.
        assertThat(contrato.reglaDe("FOURPX", "NUEVO").conocida()).isFalse();
    }

    @Test
    @DisplayName("un canal con la fila desactivada también es desconocido")
    void unCanalConLaFilaInactivaEsDesconocido() {
        fila("FOURPX", "QC", null, false, false);

        assertThat(contrato.reglaDe("FOURPX", "QC").conocida())
                .as("desactivar la fila retira el canal; no lo convierte en uno sin restricciones").isFalse();
    }

    @Test
    @DisplayName("sin transportista o sin canal tampoco se sabe qué admite")
    void sinTransportistaOSinCanalEsDesconocido() {
        assertThat(contrato.reglaDe(null, "QC").conocida()).isFalse();
        assertThat(contrato.reglaDe("FOURPX", null).conocida()).isFalse();
        assertThat(contrato.reglaDe("FOURPX", "  ").conocida()).isFalse();
    }

    @Test
    @DisplayName("un canal con fila activa es conocido y trae su regla")
    void unCanalConFilaActivaEsConocido() {
        fila("FOURPX", "S1427", "61,62,65,6302", false, true);

        CarrierContractService.ReglaDeCanal regla = contrato.reglaDe("FOURPX", "S1427");

        assertThat(regla.conocida()).isTrue();
        assertThat(regla.esMercanciaGeneral()).isFalse();
        assertThat(regla.admiteBateria()).isFalse();
        assertThat(regla.prefijosAdmitidos()).containsExactly("61", "62", "65", "6302");
    }

    @Test
    @DisplayName("la variante XXX-YYY hereda la regla de XXX cuando XXX está activa")
    void laVarianteHeredaDeSuLinea() {
        fila("YUNEXPRESS", "FZZXR", "61,62,64,65", false, true);

        CarrierContractService.ReglaDeCanal regla = contrato.reglaDe("YUNEXPRESS", "FZZXR-AMZ");

        assertThat(regla.conocida()).isTrue();
        assertThat(regla.prefijosAdmitidos()).containsExactly("61", "62", "64", "65");
    }

    @Test
    @DisplayName("la variante de una línea sin fila o desactivada es desconocida")
    void laVarianteDeUnaLineaDesconocidaEsDesconocida() {
        fila("YUNEXPRESS", "FZZXR", "61,62,64,65", false, false);

        assertThat(contrato.reglaDe("YUNEXPRESS", "FZZXR-AMZ").conocida()).isFalse();
        assertThat(contrato.reglaDe("YUNEXPRESS", "OTRA-AMZ").conocida()).isFalse();
    }

    @Test
    @DisplayName("el aviso de canal sin regla sale UNA vez por canal, no en cada cotización")
    void elAvisoDeCanalSinReglaSaleUnaVezPorCanal() {
        Logger logger = (Logger) LoggerFactory.getLogger(CarrierContractService.class);
        ListAppender<ILoggingEvent> registro = new ListAppender<>();
        registro.start();
        logger.addAppender(registro);
        try {
            contrato.reglaDe("FOURPX", "SINFILA");
            contrato.reglaDe("FOURPX", "SINFILA");
            contrato.reglaDe("fourpx", "sinfila");
            contrato.reglaDe("FOURPX", "OTROSIN");

            assertThat(registro.list).filteredOn(e -> e.getLevel() == Level.WARN)
                    .as("dos canales distintos, dos avisos; las repeticiones del primero no suman").hasSize(2);
        } finally {
            logger.detachAppender(registro);
        }
    }
}
