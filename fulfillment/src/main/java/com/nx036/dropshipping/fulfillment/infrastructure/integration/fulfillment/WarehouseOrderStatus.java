package com.nx036.dropshipping.fulfillment.infrastructure.integration.fulfillment;

import com.nx036.dropshipping.catalog.domain.enums.WarehouseStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Lo que el almacén dice hoy de una orden de consolidación.
 *
 * @param estado         {@code null} si el código de estado es uno que no conocemos
 * @param codigoEstado   el {@code order_status} tal cual vino
 * @param llegadas       seguimiento nacional a hora de llegada; el valor es {@code null} si aún no llegó
 * @param reempaquetadoEl {@code date_packed}
 * @param salidaEl       {@code date_outbound}
 * @param incidencias    los textos de {@code exceptions}; vacío si no hay
 * @param costeCnyCents  suma de las tarifas en yuanes, en céntimos; otras monedas se ignoran
 */
public record WarehouseOrderStatus(WarehouseStatus status, String statusCode, Map<String, Instant> arrivals,
        Instant reempaquetadoEl, Instant departedAt, List<String> incidents, long costeCnyCents) {
}
