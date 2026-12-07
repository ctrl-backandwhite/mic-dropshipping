package com.nexaplatform.dropshipping.infrastructure.integration.bus;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductRepository;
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
 * <p>Llegan dos formas de mensaje y se aceptan las dos: el {@link ProductoDescartado} que escribe el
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
public class DescartesBusConsumer {

    /** Cabecera con el mensaje de la excepción que escribe Spring Kafka al apartar un mensaje. */
    static final String CABECERA_MOTIVO = "kafka_dlt-exception-message";

    private static final int MAX_MOTIVO = 500;

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final ProductRepository productos;

    public DescartesBusConsumer(ProductRepository productos) {
        this.productos = productos;
    }

    @KafkaListener(topics = EventoBus.DESCARTES, containerFactory = "busListenerContainerFactory")
    public void recibir(ConsumerRecord<String, String> registro) {
        try {
            anotar(registro);
        } catch (RuntimeException e) {
            log.warn("Bus -> descarte ilegible o no anotable (clave {}): {}", registro.key(), e.toString());
        }
    }

    private void anotar(ConsumerRecord<String, String> registro) {
        JsonNode mensaje = leer(registro.value());
        String externalId = externalIdDe(mensaje, registro.key());
        if (externalId == null) {
            // Una categoría u otro mensaje que no es de un producto: no hay producto al que anotarle nada.
            log.info("Bus -> descarte sin producto (clave {}), se ignora", registro.key());
            return;
        }
        String motivo = recortar(motivoDe(mensaje, registro));
        int anotados = productos.marcarRechazadoEnDestino(externalId, motivo,
                Instant.ofEpochMilli(registro.timestamp()));
        log.warn("Bus -> producto {} rechazado en destino ({} anotado): {}", externalId, anotados, motivo);
    }

    /** El valor puede venir como objeto JSON o como TEXTO que contiene el JSON (la copia cruda del descarte). */
    private static JsonNode leer(String valor) {
        try {
            JsonNode nodo = MAPPER.readTree(valor);
            return nodo.isTextual() ? MAPPER.readTree(nodo.asText()) : nodo;
        } catch (Exception e) {
            throw new IllegalArgumentException("Descarte ilegible", e);
        }
    }

    private static String externalIdDe(JsonNode mensaje, String clave) {
        if (mensaje.hasNonNull("externalId")) {
            return mensaje.get("externalId").asText();
        }
        JsonNode ficha = mensaje.get("ficha");
        if (ficha != null && ficha.hasNonNull("externalId")) {
            return ficha.get("externalId").asText();
        }
        // Un producto certificado o retirado se publica con su identificador de origen como clave.
        boolean esDeProducto = mensaje.has("ficha") || mensaje.has("slug");
        return esDeProducto ? clave : null;
    }

    private static String motivoDe(JsonNode mensaje, ConsumerRecord<String, String> registro) {
        if (mensaje.hasNonNull("motivo") && mensaje.hasNonNull("externalId")) {
            return mensaje.get("motivo").asText();
        }
        Header cabecera = registro.headers().lastHeader(CABECERA_MOTIVO);
        String delBroker = cabecera == null
                ? "sin motivo registrado"
                : new String(cabecera.value(), StandardCharsets.UTF_8);
        return "NO_APLICADO_EN_DESTINO: " + delBroker;
    }

    private static String recortar(String motivo) {
        return motivo.length() > MAX_MOTIVO ? motivo.substring(0, MAX_MOTIVO) : motivo;
    }
}
