package com.nx036.dropshipping.catalog.infrastructure.integration.bus;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * Recoge los descartes del bus y anota en cada producto que el destino lo rechazó.
 *
 * <p>Va en el entorno que PUBLICA (preproducción), no en el que consume: es quien necesita enterarse de
 * que un producto verificado no llegó. Se enciende con {@code nexadrop.bus.consumir-descartes}, un
 * interruptor propio, porque preproducción NO consume productos —los aplicaría sobre su propio catálogo—
 * y solo lee este tema.
 *
 * <p>Llegan dos formas de mensaje y se aceptan las dos: el {@link RejectedProduct} que escribe el
 * consumidor cuando rechaza una ficha, y la copia cruda de un mensaje que agotó sus reintentos
 * (categoría que no existe en destino, base caída…), cuyo motivo viaja en la cabecera de la excepción.
 *
 * <p><b>Nunca lanza.</b> El tema de descartes es el destino del manejador de errores del bus: un fallo
 * aquí reenviaría el mensaje al mismo tema y lo leería otra vez, sin fin.
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "nexadrop.bus", name = "consumir-descartes", havingValue = "true")
@ConditionalOnExpression("${nexadrop.bus.enabled:false}")
public class RejectionsBusConsumer {

    /** Cabecera con el mensaje de la excepción que escribe Spring Kafka al apartar un mensaje. */
    static final String REASON_HEADER = "kafka_dlt-exception-message";

    private static final int MAX_REASON = 500;

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final ProductRepository products;

    public RejectionsBusConsumer(ProductRepository products) {
        this.products = products;
    }

    @KafkaListener(topics = BusEvent.DESCARTES, containerFactory = "busListenerContainerFactory")
    public void receive(ConsumerRecord<String, String> record) {
        try {
            record(record);
        } catch (RuntimeException e) {
            log.warn("Bus -> descarte ilegible o no anotable (clave {}): {}", record.key(), e.toString());
        }
    }

    private void record(ConsumerRecord<String, String> record) {
        JsonNode message = leer(record.value());
        String externalId = externalIdDe(message, record.key());
        if (externalId == null) {
            // Una categoría u otro mensaje que no es de un producto: no hay producto al que anotarle nada.
            log.info("Bus -> descarte sin producto (clave {}), se ignora", record.key());
            return;
        }
        String reason = trimToLength(reasonOf(message, record));
        int anotados = products.markRejectedAtDestination(externalId, reason, Instant.ofEpochMilli(record.timestamp()));
        log.warn("Bus -> producto {} rechazado en destino ({} anotado): {}", externalId, anotados, reason);
    }

    /** El valor puede venir como objeto JSON o como TEXTO que contiene el JSON (la copia cruda del descarte). */
    private static JsonNode leer(String valor) {
        try {
            JsonNode node = MAPPER.readTree(valor);
            return node.isTextual() ? MAPPER.readTree(node.asText()) : node;
        } catch (Exception e) {
            throw new IllegalArgumentException("Descarte ilegible", e);
        }
    }

    private static String externalIdDe(JsonNode message, String clave) {
        if (message.hasNonNull("externalId")) {
            return message.get("externalId").asText();
        }
        JsonNode sheet = message.get("ficha");
        if (sheet != null && sheet.hasNonNull("externalId")) {
            return sheet.get("externalId").asText();
        }
        // Un producto certificado o retirado se publica con su identificador de origen como clave.
        boolean isProductOne = message.has("ficha") || message.has("slug");
        return isProductOne ? clave : null;
    }

    private static String reasonOf(JsonNode message, ConsumerRecord<String, String> record) {
        if (message.hasNonNull("motivo") && message.hasNonNull("externalId")) {
            return message.get("motivo").asText();
        }
        Header header = record.headers().lastHeader(REASON_HEADER);
        String fromBroker = header == null
                ? "sin motivo registrado"
                : new String(header.value(), StandardCharsets.UTF_8);
        return "NO_APLICADO_EN_DESTINO: " + fromBroker;
    }

    private static String trimToLength(String reason) {
        return reason.length() > MAX_REASON ? reason.substring(0, MAX_REASON) : reason;
    }
}
