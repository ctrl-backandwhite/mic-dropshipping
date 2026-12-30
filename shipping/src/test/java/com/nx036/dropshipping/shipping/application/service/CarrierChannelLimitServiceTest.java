package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.ChannelLimit;
import com.nx036.dropshipping.shipping.application.service.CarrierChannelLimitService.LimitSource;
import com.nx036.dropshipping.shipping.infrastructure.persistence.entity.CarrierChannelLimitEntity;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierChannelLimitRepository;
import com.nx036.dropshipping.shipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Resolución del límite de bulto por (canal, país).
 *
 * <p>El peso máximo por bulto NO es un número global: lo fija el transportista canal a canal y país a
 * país. La línea de ropa admite 30 kg a España y solo 15 kg a Dinamarca; la de carga general divide el
 * peso volumétrico entre 8000 mientras que la de ropa no lo aplica en absoluto. Con un escalar único se
 * cotiza y se despacha por un límite que no es el del envío que se está haciendo: o se parte de más
 * —guías y coste de sobra— o de menos, y entonces el transportista rechaza el bulto o lo repesa y
 * factura la diferencia contra el margen.
 *
 * <p>Lo que se fija aquí es el ORDEN de resolución, que es lo único que puede romperse en silencio:
 * fila exacta del país → fila comodín del canal → configuración global. Ese último escalón se conserva
 * a propósito para el entorno de pruebas, cuyo canal {@code BPA} no está en la tabla.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CarrierChannelLimitServiceTest {

    /** El nombre con el que YunExpress se identifica como transportista. */
    private static final String YUN_NAME = "YUNEXPRESS";

    private static final String CLOTHING = "FZZXR";
    private static final String GENERAL_CARGO = "THPHR";
    private static final String SANDBOX = "BPA";

    @Mock
    private CarrierChannelLimitRepository repository;

    private CarrierChannelLimitService service;

    @BeforeEach
    void sandboxGlobalConfiguration() {
        service = new CarrierChannelLimitService(repository,
                org.mockito.Mockito.mock(CarrierShippingZoneRepository.class));
        // Los valores que hoy vienen de las variables de entorno: son el último recurso.
        ReflectionTestUtils.setField(service, "maxParcelWeightGramsGlobal", 2000);
        ReflectionTestUtils.setField(service, "volumetricDivisorGlobal", 6000);
    }

    /** Fila de la tabla tal y como la siembra la migración. */
    private static CarrierChannelLimitEntity row(String channel, String country, int maxWeight, int divisor) {
        CarrierChannelLimitEntity e = new CarrierChannelLimitEntity();
        e.setChannelCode(channel);
        e.setCountryCode(country);
        e.setMaxWeightGrams(maxWeight);
        e.setVolumetricDivisor(divisor);
        e.setMinBillableGrams(0);
        e.setMaxLengthMm(600);
        e.setMaxWidthMm(400);
        e.setMaxHeightMm(350);
        e.setSingleParcelOnly(true);
        e.setActive(true);
        return e;
    }

    private void thereIsARow(String channel, String country, CarrierChannelLimitEntity row) {
        when(repository.findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(YUN_NAME, channel,
                country)).thenReturn(Optional.ofNullable(row));
    }

    @Test
    @DisplayName("la fila exacta del país manda sobre el comodín del canal")
    void theExactCountryRowWins() {
        thereIsARow(CLOTHING, "DK", row(CLOTHING, "DK", 15000, 0));
        thereIsARow(CLOTHING, "*", row(CLOTHING, "*", 30000, 0));

        ChannelLimit limit = service.resolve(YUN_NAME, CLOTHING, "DK");

        assertThat(limit.maxWeightGrams()).as("Dinamarca solo admite 15 kg en la línea de ropa").isEqualTo(15000);
        assertThat(limit.source()).isEqualTo(LimitSource.EXACT);
    }

    @Test
    @DisplayName("sin fila del país se usa el comodín del canal")
    void withoutCountryRowTheChannelWildcardIsUsed() {
        thereIsARow(CLOTHING, "ES", null);
        thereIsARow(CLOTHING, "*", row(CLOTHING, "*", 30000, 0));

        ChannelLimit limit = service.resolve(YUN_NAME, CLOTHING, "ES");

        assertThat(limit.maxWeightGrams()).isEqualTo(30000);
        assertThat(limit.source()).isEqualTo(LimitSource.CHANNEL);
    }

    @Test
    @DisplayName("el canal del sandbox, que no está en la tabla, conserva la configuración global")
    void theSandboxChannelKeepsTheGlobalConfiguration() {
        // BPA no se sembró: no existe en producción. Si la resolución no cayera a la configuración, el
        // entorno de pruebas dejaría de partir los pedidos y sus guías de 2 kg empezarían a rechazarse.
        thereIsARow(SANDBOX, "ES", null);
        thereIsARow(SANDBOX, "*", null);

        ChannelLimit limit = service.resolve(YUN_NAME, SANDBOX, "ES");

        assertThat(limit.maxWeightGrams()).isEqualTo(2000);
        assertThat(limit.volumetricDivisor()).isEqualTo(6000);
        assertThat(limit.source()).isEqualTo(LimitSource.GLOBAL);
    }

    @Test
    @DisplayName("sin canal conocido no se consulta la tabla: se responde con la configuración")
    void withoutKnownChannelTheTableIsNotQueried() {
        // Hay puntos del flujo donde todavía no se ha elegido canal. Preguntar por un canal vacío solo
        // gastaría una consulta para no encontrar nada.
        assertThat(service.resolve(YUN_NAME, null, "ES").source()).isEqualTo(LimitSource.GLOBAL);
        assertThat(service.resolve(YUN_NAME, "   ", "ES").source()).isEqualTo(LimitSource.GLOBAL);

        verify(repository, never()).findByCarrierIgnoreCaseAndChannelCodeIgnoreCaseAndCountryCodeIgnoreCase(anyString(),
                anyString(), anyString());
    }

    @Test
    @DisplayName("una fila desactivada no cuenta y se sigue bajando por la cadena")
    void aDisabledRowDoesNotCount() {
        // Desactivar una excepción es la forma de volver al valor del canal sin borrar el dato ni perder
        // de dónde salía.
        CarrierChannelLimitEntity disabled = row(CLOTHING, "DK", 15000, 0);
        disabled.setActive(false);
        thereIsARow(CLOTHING, "DK", disabled);
        thereIsARow(CLOTHING, "*", row(CLOTHING, "*", 30000, 0));

        ChannelLimit limit = service.resolve(YUN_NAME, CLOTHING, "DK");

        assertThat(limit.maxWeightGrams()).isEqualTo(30000);
        assertThat(limit.source()).isEqualTo(LimitSource.CHANNEL);
    }

    @Test
    @DisplayName("el país se busca sin distinguir mayúsculas ni espacios sobrantes")
    void theCountryIsNormalizedBeforeSearching() {
        thereIsARow(CLOTHING, "DK", row(CLOTHING, "DK", 15000, 0));

        assertThat(service.resolve(YUN_NAME, " fzzxr ", " dk ").maxWeightGrams()).isEqualTo(15000);
    }

    @Test
    @DisplayName("divisor 0 significa que el canal NO aplica peso volumétrico")
    void aZeroDivisorMeansNoVolumetricWeight() {
        // La ficha de la línea de ropa lo dice literalmente: «所有国家：包裹实际重量不计材积». Tratar el 0
        // como «usa el divisor por defecto» facturaría un peso que el transportista no cobra.
        thereIsARow(CLOTHING, "*", row(CLOTHING, "*", 30000, 0));
        thereIsARow(GENERAL_CARGO, "*", row(GENERAL_CARGO, "*", 30000, 8000));

        assertThat(service.resolve(YUN_NAME, CLOTHING, null).appliesVolumetric()).isFalse();
        assertThat(service.resolve(YUN_NAME, GENERAL_CARGO, null).appliesVolumetric()).isTrue();
        assertThat(service.resolve(YUN_NAME, GENERAL_CARGO, null).volumetricDivisor()).isEqualTo(8000);
    }

    @Test
    @DisplayName("sin país se salta la búsqueda exacta y se va directo al comodín del canal")
    void withoutCountryItGoesStraightToTheWildcard() {
        thereIsARow(CLOTHING, "*", row(CLOTHING, "*", 30000, 0));

        assertThat(service.resolve(YUN_NAME, CLOTHING, null).source()).isEqualTo(LimitSource.CHANNEL);
        assertThat(service.resolve(YUN_NAME, CLOTHING, "").source()).isEqualTo(LimitSource.CHANNEL);
    }
}
