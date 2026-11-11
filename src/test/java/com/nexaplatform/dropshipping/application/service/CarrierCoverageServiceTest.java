package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.CarrierShippingZoneEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CarrierShippingZoneRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * La cobertura, editable desde el panel.
 *
 * <p>Esta pantalla no existía: hasta el 9-nov-2026 los destinos solo se cambiaban con migraciones SQL.
 * Lo que estas pruebas defienden es que no se pueda sembrar cobertura <b>inútil</b>, que es el fallo
 * que no da ningún error: una fila con el transportista mal escrito se guarda, la pantalla la enseña y
 * el destino sigue sin servirse, porque nadie consulta nunca ese nombre.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Cobertura de destinos · no se puede sembrar una fila que nadie consulta")
class CarrierCoverageServiceTest {

    @Mock
    CarrierShippingZoneRepository repositorio;

    private CarrierCoverageService service;

    /** Dos transportistas con nombre, uno de ellos apagado — que sigue teniendo nombre. */
    @BeforeEach
    void preparar() {
        FulfillmentProvider yunExpress = provider("YUNEXPRESS");
        FulfillmentProvider fourPx = provider("FOURPX");
        service = new CarrierCoverageService(repositorio, List.of(yunExpress, fourPx));
        when(repositorio.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private FulfillmentProvider provider(String nombre) {
        return new FulfillmentProvider() {
            @Override
            public String nombre() {
                return nombre;
            }

            @Override
            public boolean isSupported(String countryCode) {
                return false;
            }

            @Override
            public List<SupportedCountry> supportedCountries() {
                return List.of();
            }

            @Override
            public com.nexaplatform.dropshipping.domain.model.ShippingQuote quote(String countryCode,
                    ParcelSpec parcel) {
                return null;
            }

            @Override
            public List<FulfillmentResult> createShipments(com.nexaplatform.dropshipping.domain.model.Order order) {
                return List.of();
            }

            @Override
            public TrackingSnapshot track(String trackingNumber, java.time.Instant forwardedAt, String countryCode) {
                return null;
            }

            @Override
            public com.nexaplatform.dropshipping.domain.enums.TaxMode taxModeFor(String countryCode) {
                return null;
            }
        };
    }

    private CarrierShippingZoneEntity entrada(String carrier, String pais) {
        return CarrierShippingZoneEntity.builder().carrier(carrier).countryCode(pais).countryName("Kenia").zone("AF1")
                .baseCents(900).perKgCents(450).etaMinDays(7).etaMaxDays(14).enabled(true).build();
    }

    // ---------------------------------------------------------------- lo que no se puede sembrar

    /**
     * El fallo silencioso que esto evita: la fila se guardaría, la pantalla la enseñaría y el destino
     * seguiría sin servirse, porque nadie consulta nunca ese nombre de transportista.
     */
    @Test
    void unTransportistaQueNoExisteNoPuedeTenerCobertura() {
        assertThatThrownBy(() -> service.upsert(entrada("FOURPEX", "KE"))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("no existe").hasMessageContaining("FOURPX");
        verify(repositorio, never()).save(any());
    }

    /**
     * «Llego a todas partes» no es una afirmación que ningún transportista pueda sostener, y una fila así
     * habilitaría destinos que no sirve.
     */
    @Test
    void elComodinDePaisNoValeParaLaCobertura() {
        assertThatThrownBy(() -> service.upsert(entrada("FOURPX", "*"))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("país a país");
    }

    @Test
    void unCodigoDePaisQueNoEsIsoDosNoEntra() {
        assertThatThrownBy(() -> service.upsert(entrada("FOURPX", "KEN"))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("ISO-2");
        assertThatThrownBy(() -> service.upsert(entrada("FOURPX", "K1"))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("ISO-2");
    }

    /** Un plazo al revés prometería al comprador una fecha imposible y rompería el orden del checkout. */
    @Test
    void unPlazoDelRevesNoSeGuarda() {
        CarrierShippingZoneEntity alReves = entrada("FOURPX", "KE");
        alReves.setEtaMinDays(20);
        alReves.setEtaMaxDays(7);

        assertThatThrownBy(() -> service.upsert(alReves)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("mínimo");
    }

    /**
     * Pero un plazo máximo a cero es «no lo sé», no un plazo del revés: es lo que el resto de la
     * plataforma entiende por vacío, y bloquearlo impediría dar de alta un destino aún sin medir.
     */
    @Test
    void unPlazoMaximoSinDatoSiSeGuarda() {
        CarrierShippingZoneEntity sinPlazo = entrada("FOURPX", "KE");
        sinPlazo.setEtaMinDays(7);
        sinPlazo.setEtaMaxDays(0);

        assertThat(service.upsert(sinPlazo).getEtaMaxDays()).isZero();
    }

    // ---------------------------------------------------------------- lo que sí hace

    @Test
    void elTransportistaYElPaisSeNormalizanAMayusculas() {
        CarrierShippingZoneEntity guardada = service.upsert(entrada("fourpx", "ke"));

        assertThat(guardada.getCarrier()).isEqualTo("FOURPX");
        assertThat(guardada.getCountryCode()).isEqualTo("KE");
    }

    /** Guardar sobre una pareja que ya existe la SUSTITUYE, no crea una segunda fila. */
    @Test
    void guardarSobreUnDestinoExistenteLoActualiza() {
        CarrierShippingZoneEntity existente = entrada("FOURPX", "KE");
        existente.setEnabled(false);
        when(repositorio.findByCarrierIgnoreCaseAndCountryCodeIgnoreCase("FOURPX", "KE"))
                .thenReturn(Optional.of(existente));

        CarrierShippingZoneEntity guardada = service.upsert(entrada("FOURPX", "KE"));

        assertThat(guardada).isSameAs(existente);
        assertThat(guardada.isEnabled()).isTrue();
    }

    /**
     * Es la acción que permite encender uno de los 17 destinos nuevos sin una migración, que es para lo
     * que existe esta pantalla.
     */
    @Test
    void encenderUnDestinoNuevoEsUnaSolaEscritura() {
        when(repositorio.findByCarrierIgnoreCaseAndCountryCodeIgnoreCase(anyString(), anyString()))
                .thenReturn(Optional.empty());

        assertThat(service.upsert(entrada("FOURPX", "NG")).isEnabled()).isTrue();
        verify(repositorio).save(any());
    }

    /** Un «hecho» sobre una pareja mal escrita dejaría al admin creyendo que retiró un destino. */
    @Test
    void borrarLoQueNoExisteDiceQueNoHabiaNada() {
        when(repositorio.findByCarrierIgnoreCaseAndCountryCodeIgnoreCase(anyString(), anyString()))
                .thenReturn(Optional.empty());

        assertThat(service.delete("FOURPX", "ZZ")).isFalse();
        verify(repositorio, never()).delete(any());
    }

    @Test
    void borrarUnDestinoQueExisteLoRetira() {
        CarrierShippingZoneEntity existente = entrada("FOURPX", "KE");
        when(repositorio.findByCarrierIgnoreCaseAndCountryCodeIgnoreCase("FOURPX", "KE"))
                .thenReturn(Optional.of(existente));

        assertThat(service.delete("fourpx", "ke")).isTrue();
        verify(repositorio).delete(existente);
    }

    /**
     * La pantalla ofrece los transportistas en un desplegable y no como texto libre. Un transportista
     * apagado sigue en la lista: sigue teniendo nombre, y hay que poder sembrarle cobertura ANTES de
     * encenderlo.
     */
    @Test
    void laListaDeTransportistasSaleDeLosQueExistenAunqueEstenApagados() {
        assertThat(service.transportistasDisponibles()).containsExactly("FOURPX", "YUNEXPRESS");
    }
}
