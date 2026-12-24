package com.nx036.dropshipping.catalog.infrastructure.integration.bus;

import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Lo que preproducción hace con los descartes del bus: anotar en el producto que el destino lo rechazó.
 *
 * <p>Qué se rompía sin esto: 146 productos verificados figuraban como anunciados en preproducción y no
 * existían en producción, sin ningún error visible.
 */
@DisplayName("Lectura de descartes en el entorno que publica")
class DescartesBusConsumerTest {

    private static final long WHEN = 1_700_000_000_000L;

    private ProductRepository productos;
    private RejectionsBusConsumer consumidor;

    @BeforeEach
    void setUp() {
        productos = mock(ProductRepository.class);
        consumidor = new RejectionsBusConsumer(productos);
    }

    private ConsumerRecord<String, String> registro(String clave, String valor) {
        return new ConsumerRecord<>(BusEvent.DESCARTES, 0, 0L, WHEN,
                org.apache.kafka.common.record.TimestampType.CREATE_TIME, 0, 0, clave, valor,
                new org.apache.kafka.common.header.internals.RecordHeaders(), java.util.Optional.empty());
    }

    @Test
    @DisplayName("El rechazo explícito del destino se anota con su identificador y su motivo")
    void explicitRejection() {
        String valor = "{\"version\":4,\"evento\":\"producto.descartado\",\"externalId\":\"P-1\","
                + "\"motivo\":\"ADUANA_INCOMPLETA: P-1: falta partida\"}";

        consumidor.receive(registro("P-1", valor));

        verify(productos).markRejectedAtDestination("P-1", "ADUANA_INCOMPLETA: P-1: falta partida",
                Instant.ofEpochMilli(WHEN));
    }

    @Test
    @DisplayName("La copia cruda de un mensaje agotado (texto con el JSON dentro) se anota con el motivo de la cabecera")
    void rawCopyWithTheReasonFromTheHeader() {
        String internal = "{\"version\":3,\"evento\":\"producto.certificado\",\"ficha\":{\"externalId\":\"P-2\"}}";
        String asText = "\"" + internal.replace("\"", "\\\"") + "\"";
        ConsumerRecord<String, String> r = registro("P-2", asText);
        r.headers().add(RejectionsBusConsumer.REASON_HEADER,
                "Categoría no encontrada".getBytes(StandardCharsets.UTF_8));

        consumidor.receive(r);

        verify(productos).markRejectedAtDestination(eq("P-2"), eq("NO_APLICADO_EN_DESTINO: Categoría no encontrada"),
                any(Instant.class));
    }

    @Test
    @DisplayName("Un descarte de categoría no toca ningún producto")
    void categoryRejection() {
        consumidor.receive(registro("moda", "{\"version\":4,\"evento\":\"categoria.publicada\",\"codigo\":\"moda\"}"));

        verify(productos, never()).markRejectedAtDestination(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("Nunca lanza: un descarte ilegible no puede volver a caer en el tema de descartes")
    void neverThrows() {
        assertThatCode(() -> consumidor.receive(registro("x", "no soy json"))).doesNotThrowAnyException();
        verify(productos, never()).markRejectedAtDestination(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("El motivo largo se recorta para que quepa en el panel")
    void trimmedReason() {
        String largo = "x".repeat(900);
        consumidor.receive(registro("P-3", "{\"externalId\":\"P-3\",\"motivo\":\"" + largo + "\"}"));

        verify(productos).markRejectedAtDestination(eq("P-3"),
                org.mockito.ArgumentMatchers.argThat(m -> m.length() == 500), any(Instant.class));
    }
}
