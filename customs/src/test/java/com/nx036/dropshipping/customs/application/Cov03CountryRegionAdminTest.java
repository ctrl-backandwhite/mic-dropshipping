package com.nx036.dropshipping.customs.application;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.common.infrastructure.persistence.entity.CountryRegionEntity;
import com.nx036.dropshipping.common.infrastructure.persistence.repository.CountryRegionRepository;
import com.nx036.dropshipping.customs.application.service.CountryTaxService;
import com.nx036.dropshipping.customs.infrastructure.persistence.entity.CountryTaxRateEntity;
import com.nx036.dropshipping.customs.infrastructure.persistence.repository.CountryTaxRateRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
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
 * Administración del impuesto por país y por región (estado/provincia).
 *
 * <p>El desplegable del checkout se rellena con estas regiones y el IVA cobrado depende de cuál elija el
 * comprador: una región de más (inactiva) o un código sin normalizar hace que se cobre el impuesto de
 * otro sitio.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov03CountryRegionAdminTest {

    @Mock
    CountryTaxRateRepository repository;
    @Mock
    CountryRegionRepository regionRepository;

    @InjectMocks
    CountryTaxService service;

    private static CountryRegionEntity region(String country, String codeText, Integer bps, boolean active) {
        return CountryRegionEntity.builder().countryCode(country).regionCode(codeText).regionName(codeText).rateBps(bps)
                .active(active).build();
    }

    /* ==================== regiones para el checkout ==================== */

    @Test
    void theCheckoutDropdownOnlyAsksForActiveRegions() {
        CountryRegionEntity ca = region("US", "CA", 725, true);
        when(regionRepository.findByCountryCodeIgnoreCaseAndActiveTrueOrderByPositionAscRegionNameAsc("US"))
                .thenReturn(List.of(ca));

        assertThat(service.regionsFor("  US  ")).containsExactly(ca);
    }

    @Test
    void withoutACountryThereAreNoRegionsAndTheDbIsNotQueried() {
        assertThat(service.regionsFor(null)).isEmpty();
        assertThat(service.regionsFor("   ")).isEmpty();
        verify(regionRepository, never())
                .findByCountryCodeIgnoreCaseAndActiveTrueOrderByPositionAscRegionNameAsc(anyString());
    }

    /* ==================== administración de regiones ==================== */

    @Test
    void theAdminAlsoSeesDisabledRegionsToReactivateThem() {
        CountryRegionEntity inactive = region("US", "NY", 400, false);
        when(regionRepository.findByCountryCodeIgnoreCaseOrderByPositionAscRegionNameAsc("US"))
                .thenReturn(List.of(inactive));

        assertThat(service.listRegionsAdmin("US")).containsExactly(inactive);
        assertThat(service.listRegionsAdmin(null)).isEmpty();
        assertThat(service.listRegionsAdmin("  ")).isEmpty();
    }

    @Test
    void aNewRegionIsSavedWithUppercaseCodes() {
        // Si el código se guardara como lo escribe el administrador, la dirección "us/ca" no encontraría
        // su tasa y se cobraría el IVA nacional.
        when(regionRepository.findByCountryCodeIgnoreCaseAndRegionCodeIgnoreCase("US", "CA"))
                .thenReturn(Optional.empty());
        when(regionRepository.save(any(CountryRegionEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        CountryRegionEntity stored = service.regionUpsert(" us ", " ca ", "California", 725, true, 3);

        assertThat(stored.getCountryCode()).isEqualTo("US");
        assertThat(stored.getRegionCode()).isEqualTo("CA");
        assertThat(stored.getRegionName()).isEqualTo("California");
        assertThat(stored.getRateBps()).isEqualTo(725);
        assertThat(stored.getPosition()).isEqualTo(3);
    }

    @Test
    void aRegionWithoutOwnRateIsSavedAsNullToInheritTheNationalOne() {
        // Nulo y cero NO son lo mismo: cero significa "aquí no se cobra impuesto" y nulo "usa el del país".
        when(regionRepository.findByCountryCodeIgnoreCaseAndRegionCodeIgnoreCase("ES", "MD"))
                .thenReturn(Optional.empty());
        when(regionRepository.save(any(CountryRegionEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.regionUpsert("ES", "MD", "Madrid", null, true, null).getRateBps()).isNull();
    }

    @Test
    void aNegativeRegionRateIsFixedToZeroAndGivesNoMoneyBack() {
        when(regionRepository.findByCountryCodeIgnoreCaseAndRegionCodeIgnoreCase("US", "OR"))
                .thenReturn(Optional.empty());
        when(regionRepository.save(any(CountryRegionEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.regionUpsert("US", "OR", "Oregon", -500, true, null).getRateBps()).isZero();
    }

    @Test
    void editingARegionNeitherCreatesAnotherNorLosesItsPosition() {
        CountryRegionEntity existing = region("US", "CA", 725, true);
        existing.setPosition(7);
        when(regionRepository.findByCountryCodeIgnoreCaseAndRegionCodeIgnoreCase("US", "CA"))
                .thenReturn(Optional.of(existing));
        when(regionRepository.save(any(CountryRegionEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        CountryRegionEntity stored = service.regionUpsert("US", "CA", "California", 800, false, null);

        assertThat(stored).isSameAs(existing);
        assertThat(stored.getRateBps()).isEqualTo(800);
        assertThat(stored.isActive()).isFalse();
        assertThat(stored.getPosition()).isEqualTo(7); // sin posición indicada se conserva la que tenía
    }

    @Test
    void deletingAMissingRegionReturnsNotFoundInsteadOfDoingNothing() {
        when(regionRepository.findByCountryCodeIgnoreCaseAndRegionCodeIgnoreCase("US", "ZZ"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.regionDelete("US", "ZZ")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void deletingAnExistingRegionReallyRemovesIt() {
        CountryRegionEntity ca = region("US", "CA", 725, true);
        when(regionRepository.findByCountryCodeIgnoreCaseAndRegionCodeIgnoreCase("US", "CA"))
                .thenReturn(Optional.of(ca));

        service.regionDelete(" US ", " CA ");

        verify(regionRepository).delete(ca);
    }

    /* ==================== administración de tasas nacionales ==================== */

    @Test
    void theRateListIsSortedByCountryCode() {
        CountryTaxRateEntity es = CountryTaxRateEntity.builder().countryCode("ES").rateBps(2100).active(true).build();
        when(repository.findAllByOrderByCountryCodeAsc()).thenReturn(List.of(es));

        assertThat(service.listAll()).containsExactly(es);
    }

    @Test
    void editingACountryRateReusesItsRowAndDoesNotDuplicateTheCountry() {
        // Dos filas para el mismo país harían que el IVA aplicado dependiera de cuál se leyera primero.
        CountryTaxRateEntity existing = CountryTaxRateEntity.builder().countryCode("ES").rateBps(2100).active(true)
                .build();
        when(repository.findByCountryCodeIgnoreCase("ES")).thenReturn(Optional.of(existing));
        when(repository.save(any(CountryTaxRateEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        CountryTaxRateEntity stored = service.upsert("es", "IVA reducido", 1000, false);

        assertThat(stored).isSameAs(existing);
        assertThat(stored.getRateBps()).isEqualTo(1000);
        assertThat(stored.isActive()).isFalse();
    }

    @Test
    void deletingTheRateOfAnExistingCountryReallyRemovesIt() {
        CountryTaxRateEntity es = CountryTaxRateEntity.builder().countryCode("ES").rateBps(2100).active(true).build();
        when(repository.findByCountryCodeIgnoreCase("ES")).thenReturn(Optional.of(es));

        service.delete("  ES ");

        verify(repository).delete(es);
    }
}
