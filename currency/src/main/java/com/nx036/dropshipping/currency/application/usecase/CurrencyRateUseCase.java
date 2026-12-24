package com.nx036.dropshipping.currency.application.usecase;

import com.nx036.dropshipping.common.application.BaseUseCase;
import com.nx036.dropshipping.currency.domain.model.CurrencyRate;
import com.nx036.dropshipping.currency.domain.model.CurrencySyncResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Use-case port for the CRUD/sync side of currency rates; operates on the
 * {@link CurrencyRate} domain model. The conversion side stays in
 * {@code CurrencyRateService} (shared cache, hot path of price conversion).
 */
public interface CurrencyRateUseCase extends BaseUseCase<CurrencyRate, CurrencyRate, UUID> {

    /** Lists active currency rates ordered by code. */
    List<CurrencyRate> listActive();

    /** Lists ALL currencies (active and inactive) ordered by code — for the admin screen. */
    List<CurrencyRate> listAll();

    /** Toggles the active flag of a currency without touching its rate. */
    CurrencyRate setActive(String code, boolean active);

    /** Activates/deactivates several currencies at once; returns how many changed. */
    int bulkSetActive(List<String> codes, boolean active);

    /** Gets a single currency by its ISO code (throws if unknown). */
    CurrencyRate one(String code);

    /** Overrides a rate and optionally toggles its active flag. */
    CurrencyRate updateRate(String code, BigDecimal rateVsUsd, Boolean active);

    /** Syncs rates from the external provider and reports the outcome. */
    CurrencySyncResult sync();

    /** Estado de la sincronización: última ejecución, próxima programada (desde el cron) y el cron en uso. */
    record SyncStatus(Instant lastSyncedAt, Instant nextSyncAt, String cron) {
    }

    /** Devuelve el estado de sincronización para pintar "última actualización" y la cuenta atrás. */
    SyncStatus syncStatus();
}
