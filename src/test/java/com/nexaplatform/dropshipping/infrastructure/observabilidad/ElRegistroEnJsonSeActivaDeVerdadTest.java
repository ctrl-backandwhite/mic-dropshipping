package com.nexaplatform.dropshipping.infrastructure.observabilidad;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.JsonEncoder;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Que el registro en JSON se active en los entornos que existen, y que no se rompa con una comilla.
 *
 * <p>QUÉ SE ROMPÍA. {@code logback-spring.xml} activaba el formato JSON con
 * {@code <springProfile name="prod">}. Ningún entorno se llama así: los overlays ponen {@code pro},
 * {@code pre} y {@code des}. La rama JSON no se activó <b>nunca</b> y producción llevaba desde el
 * primer día escribiendo texto plano, con la otra rama cogiendo todo el tráfico. Una letra, y nadie
 * podía consultar un registro por campos.
 *
 * <p>Es un fallo que no da ningún síntoma: no falla el arranque, no sale un aviso, y los registros
 * se ven perfectamente — solo que en el formato equivocado. La única forma de notarlo es ir a
 * buscar un campo y no encontrarlo.
 */
class ElRegistroEnJsonSeActivaDeVerdadTest {

    /** Los perfiles que de verdad se usan, tal como los ponen los overlays de despliegue. */
    private static final List<String> PERFILES_DESPLEGADOS = List.of("pro", "pre", "des");

    @Test
    @DisplayName("el formato JSON cuelga de perfiles que EXISTEN")
    void elJsonSeActivaEnLosEntornosReales() throws IOException {
        String configuracion = Files.readString(Path.of("src/main/resources/logback-spring.xml"));

        Matcher m = Pattern.compile("<springProfile name=\"([^\"]+)\">").matcher(configuracion);
        assertThat(m.find()).as("logback-spring.xml no declara ningún perfil").isTrue();
        List<String> declarados = List.of(m.group(1).split("[,\\s]+"));

        assertThat(declarados).as("el bloque JSON tiene que nombrar los perfiles que usan los overlays; "
                + "si nombra uno que no existe —pasó con `prod` frente a `pro`— no se activa nunca "
                + "y nadie se entera").containsExactlyInAnyOrderElementsOf(PERFILES_DESPLEGADOS);
    }

    @Test
    @DisplayName("un mensaje con comillas no rompe la línea de registro")
    void unaComillaNoRompeElJson() {
        // El JSON se construía a mano con un `pattern`, interpolando %message SIN escapar. Un
        // mensaje con una comilla doble —el motivo que devuelve una pasarela de pago, por ejemplo—
        // partía la línea y el recolector la descartaba entera. Justo las que más importan.
        String salida = codifica("Stripe refund failed: \"charge_already_refunded\" (id=pi_123)");

        assertThatCode(() -> JsonMapper.builder().build().readTree(salida))
                .as("la línea de registro tiene que seguir siendo JSON válido:\n%s", salida).doesNotThrowAnyException();
        assertThat(salida).contains("charge_already_refunded");
    }

    @Test
    @DisplayName("un salto de línea tampoco la rompe")
    void unSaltoDeLineaNoRompeElJson() {
        // Una traza de error metida en el mensaje llega con saltos. Sin escapar, cada salto es una
        // línea nueva para el recolector y el registro queda troceado en basura.
        String salida = codifica("fallo al validar:\nlinea 1\nlinea 2");

        assertThatCode(() -> JsonMapper.builder().build().readTree(salida)).doesNotThrowAnyException();
    }

    /**
     * Un mensaje CON PARÁMETROS sale con sus valores, no con la plantilla.
     *
     * <p>El campo {@code message} del JsonEncoder lleva la plantilla sin rellenar —«No se pudo
     * calentar {}/{}»— y el mensaje con sus valores solo sale en {@code formattedMessage}, que hay
     * que pedir con {@code withFormattedMessage}. Faltaba, y del 21 al 22 de octubre de 2026 ninguna
     * línea con parámetros llevó sus valores en preproducción ni en producción. Se vio porque el
     * precalentado avisaba de una combinación mal escrita sin decir cuál.
     *
     * <p>Las pruebas de arriba no lo cazaban por dos motivos a la vez: construyen el codificador a
     * mano, sin las opciones de la configuración, y le pasan mensajes sin parámetros. Por eso esta
     * comprueba LAS DOS cosas: que la configuración pide el mensaje formateado, y que con esa
     * opción los valores llegan a la línea.
     */
    @Test
    @DisplayName("un mensaje con parámetros sale con sus valores, no con «{}»")
    void losParametrosLleganALaLinea() throws IOException {
        String configuracion = Files.readString(Path.of("src/main/resources/logback-spring.xml"));
        assertThat(configuracion).as("la configuración tiene que pedir el mensaje con sus valores")
                .contains("<withFormattedMessage>true</withFormattedMessage>");

        LoggerContext contexto = new LoggerContext();
        contexto.setMDCAdapter(new LogbackMDCAdapter());
        JsonEncoder codificador = new JsonEncoder();
        codificador.setContext(contexto);
        codificador.setWithFormattedMessage(true);
        codificador.start();
        Logger logger = contexto.getLogger("com.nexaplatform.prueba");
        LoggingEvent evento = new LoggingEvent(Logger.FQCN, logger, Level.WARN,
                "No se pudo calentar el precio en {}/{}", null, new Object[]{"EUR", "ES"});

        String salida = new String(codificador.encode(evento));

        // Se lee el CAMPO y no se busca texto: el JSON escapa la barra como «\/», y buscar «EUR/ES»
        // en crudo fallaba con los valores ya puestos.
        assertThat(JsonMapper.builder().build().readTree(salida).path("formattedMessage").asText())
                .as("los valores tienen que estar en la línea:\n%s", salida)
                .isEqualTo("No se pudo calentar el precio en EUR/ES");
    }

    /** Codifica un evento con el MISMO codificador que usa la configuración. */
    private String codifica(String mensaje) {
        LoggerContext contexto = new LoggerContext();
        // El contexto recién creado no trae adaptador de MDC, y el codificador lo lee siempre.
        contexto.setMDCAdapter(new LogbackMDCAdapter());
        JsonEncoder codificador = new JsonEncoder();
        codificador.setContext(contexto);
        codificador.start();

        // El evento se construye con su contexto: sin él, el codificador no puede leer el MDC y
        // revienta con NullPointerException antes de escribir nada.
        Logger logger = contexto.getLogger("com.nexaplatform.prueba");
        LoggingEvent evento = new LoggingEvent(Logger.FQCN, logger, Level.ERROR, mensaje, null, null);

        return new String(codificador.encode(evento));
    }
}
