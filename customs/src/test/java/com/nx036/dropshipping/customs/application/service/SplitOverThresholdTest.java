package com.nx036.dropshipping.customs.application.service;

import com.nx036.dropshipping.currency.infrastructure.integration.currency.CurrencyRateService;
import com.nx036.dropshipping.currency.infrastructure.persistence.entity.CurrencyRateEntity;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.CustomsValuation;
import com.nx036.dropshipping.customs.application.service.CustomsValuationService.DutyCoverage;
import com.nx036.dropshipping.customs.infrastructure.persistence.entity.CountryCustomsRuleEntity;
import com.nx036.dropshipping.customs.infrastructure.persistence.repository.CountryCustomsRuleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Un pedido de más de 150 EUR se divide en paquetes por debajo del límite")
class SplitOverThresholdTest {

    private static final BigDecimal EUR_USD = new BigDecimal("1.17");

    private final CountryCustomsRuleRepository repository = mock(CountryCustomsRuleRepository.class);
    private final CurrencyRateService currency = mock(CurrencyRateService.class);
    private final CustomsValuationService service = new CustomsValuationService(repository, currency);

    @BeforeEach
    void spainSplits() {
        when(currency.find(anyString())).thenReturn(Optional.of(new CurrencyRateEntity()));
        when(currency.toUsd(any(BigDecimal.class), eq("EUR")))
                .thenAnswer(i -> i.<BigDecimal>getArgument(0).multiply(EUR_USD).setScale(4, RoundingMode.HALF_UP));
        when(currency.usdTo(any(BigDecimal.class), eq("EUR")))
                .thenAnswer(i -> i.<BigDecimal>getArgument(0).divide(EUR_USD, 2, RoundingMode.HALF_UP));
        rule("SPLIT");
    }

    private void rule(String policy) {
        CountryCustomsRuleEntity r = new CountryCustomsRuleEntity();
        r.setCountryCode("ES");
        r.setTaxMode("DDP");
        r.setDeMinimisAmount(new BigDecimal("150"));
        r.setDeMinimisCurrency("EUR");
        r.setOverThresholdPolicy(policy);
        r.setPerArticleFeeAmount(new BigDecimal("5"));
        r.setPerArticleFeeCurrency("EUR");
        r.setCarrierMaxAmount(new BigDecimal("150"));
        r.setCarrierMaxCurrency("EUR");
        r.setCarrierMaxAltAmount(new BigDecimal("155"));
        r.setCarrierMaxAltCurrency("USD");
        r.setActive(true);
        when(repository.findByCountryCodeIgnoreCase("ES")).thenReturn(Optional.of(r));
    }

    private CustomsValuation valuate(int order, DutyParcel... parcels) {
        return service.valuate("ES", order, 0, List.of(parcels));
    }

    @Test
    @DisplayName("300 USD en tres paquetes de 100: se vende y cada uno paga su partida")
    void severalParcelsBelowTheLimit() {
        CustomsValuation v = valuate(30_000, new DutyParcel(10_000, 1), new DutyParcel(10_000, 1),
                new DutyParcel(10_000, 1));

        assertThat(v.blocked()).isFalse();
        // Sin esto la guía saldría sin el prepago del IVA y sin IOSS.
        assertThat(v.deMinimisExceeded()).isFalse();
        assertThat(v.handlingFeeCents()).isEqualTo(1755);
    }

    @Test
    @DisplayName("Un artículo que él solo pasa del límite no se puede dividir: no se vende")
    void anArticleOverTheLimitIsRejected() {
        CustomsValuation v = valuate(26_000, new DutyParcel(10_000, 1), new DutyParcel(16_000, 1));

        assertThat(v.blocked()).isTrue();
        assertThat(v.deMinimisLabel()).isEqualTo("155 USD");
    }

    @Test
    @DisplayName("Con BLOCK se sigue midiendo el pedido entero")
    void blockStillMeasuresTheWholeOrder() {
        rule("BLOCK");

        assertThat(valuate(30_000, new DutyParcel(10_000, 1), new DutyParcel(20_000, 1)).blocked()).isTrue();
        assertThat(service.splitsOverThreshold("ES")).isFalse();
    }

    @Test
    void onlySplitSplits() {
        assertThat(service.splitsOverThreshold("ES")).isTrue();
        assertThat(service.splitsOverThreshold("ZZ")).isFalse();
    }

    @Test
    @DisplayName("Lo que falta o sobra del arancel son euros exactos, con cualquier número de partidas")
    void coverageIsExactInEuros() {
        for (int lines = 0; lines <= 30; lines++) {
            int duty = new BigDecimal(5 * lines).multiply(EUR_USD).movePointRight(2).setScale(0, RoundingMode.HALF_UP)
                    .intValue();
            for (int covered = 0; covered <= 60; covered++) {
                DutyCoverage c = service.coverage(duty, new BigDecimal(covered), "EUR");

                assertThat(inEuros(c.chargedCents()))
                        .isEqualByComparingTo(new BigDecimal(Math.max(0, 5 * lines - covered)));
                assertThat(inEuros(c.leftoverCents()))
                        .isEqualByComparingTo(new BigDecimal(Math.max(0, covered - 5 * lines)));
            }
        }
    }

    private static BigDecimal inEuros(int cents) {
        return BigDecimal.valueOf(cents, 2).divide(EUR_USD, 2, RoundingMode.HALF_UP);
    }
}
