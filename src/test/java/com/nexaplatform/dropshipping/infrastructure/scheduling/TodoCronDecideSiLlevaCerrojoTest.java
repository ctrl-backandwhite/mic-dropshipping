package com.nexaplatform.dropshipping.infrastructure.scheduling;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Todo {@code @Scheduled} decide EXPLÍCITAMENTE si lleva cerrojo entre réplicas.
 *
 * <p>QUÉ SE ROMPÍA. El despliegue corre con 2 a 6 réplicas y había 22 métodos programados sin una
 * sola decisión escrita al respecto. Tres se «protegían» con un {@code AtomicBoolean} —un cerrojo
 * POR JVM, que entre pods no hace absolutamente nada— y el resto, ninguna. En la práctica eso son
 * la campaña de productos nuevos mandando el mismo correo N veces, el refresco de la tarifa
 * gastando N veces la cuota del transportista, y la sincronización de envíos creando N guías para
 * el mismo pedido.
 *
 * <p>LA REGLA NO ES «PONER CERROJO A TODO». Un cerrojo sobre un vaciador de cola lo empeora: pasa
 * de seis réplicas repartiéndose el trabajo a cinco mirando. La pregunta que decide es <b>¿qué pasa
 * si esto corre dos veces a la vez?</b> Si la respuesta es «se reparten el trabajo», no lleva; si
 * es «se manda el correo dos veces» o «se gasta la cuota dos veces», sí.
 *
 * <p>Por eso esta prueba no exige cerrojo: exige que la decisión esté TOMADA. Un método nuevo sin
 * {@code @SchedulerLock} y sin entrar en {@link #SIN_CERROJO_A_PROPOSITO} falla aquí, y quien lo
 * escriba tiene que responder a esa pregunta antes de seguir.
 */
class TodoCronDecideSiLlevaCerrojoTest {

    private static final Pattern ANOTACION_PROGRAMADO = Pattern.compile("(?m)^\\s*@Scheduled\\b");
    private static final Pattern ANOTACION_CERROJO = Pattern.compile("(?m)^\\s*@SchedulerLock\\b");

    /**
     * Los que NO llevan cerrojo, y por qué. Reclaman su trabajo de forma atómica en la base, así que
     * varias réplicas a la vez se REPARTEN las filas en vez de repetirlas — que es justo lo que se
     * quiere de un vaciador de cola.
     */
    private static final Map<String, String> SIN_CERROJO_A_PROPOSITO = Map.of("OutboxDispatcher.java",
            "toma los eventos con SELECT ... FOR UPDATE SKIP LOCKED: N réplicas se reparten el lote",
            "EmailQueueService.java",
            "reclama cada correo con un UPDATE condicional (reclamarParaEnvio) antes de enviarlo");

    @Test
    @DisplayName("ningún cron se queda sin decidir si corre en una réplica o en todas")
    void todoCronDecideSuConcurrencia() throws IOException {
        List<String> sinDecidir = new ArrayList<>();

        try (Stream<Path> ficheros = Files.walk(Path.of("src/main/java"))) {
            for (Path fichero : ficheros.filter(f -> f.toString().endsWith(".java")).toList()) {
                String codigo = Files.readString(fichero);
                if (!ANOTACION_PROGRAMADO.matcher(codigo).find()) {
                    continue;
                }
                String nombre = fichero.getFileName().toString();
                if (SIN_CERROJO_A_PROPOSITO.containsKey(nombre)) {
                    continue;
                }
                int programados = cuenta(ANOTACION_PROGRAMADO, codigo);
                int conCerrojo = cuenta(ANOTACION_CERROJO, codigo);
                if (programados != conCerrojo) {
                    sinDecidir.add("%s: %d @Scheduled y %d @SchedulerLock".formatted(nombre, programados, conCerrojo));
                }
            }
        }

        assertThat(sinDecidir)
                .as("cada @Scheduled necesita su @SchedulerLock, o entrar en SIN_CERROJO_A_PROPOSITO "
                        + "con el motivo escrito. La pregunta es: ¿qué pasa si esto corre dos veces a la vez?")
                .isEmpty();
    }

    @Test
    @DisplayName("toda excepción a la regla lleva su motivo escrito")
    void lasExcepcionesSeJustifican() {
        // Una lista de excepciones sin motivos se convierte en el sitio donde se esconde lo que no se
        // quiso pensar. Con el motivo al lado, quien la lea puede comprobar si sigue siendo cierto.
        assertThat(SIN_CERROJO_A_PROPOSITO.values()).allSatisfy(motivo -> assertThat(motivo).isNotBlank());
    }

    @Test
    @DisplayName("las excepciones declaradas siguen existiendo")
    void lasExcepcionesNoSeFosilizan() throws IOException {
        // Si una clase se renombra o se borra, su excepción se queda aquí tapando a la siguiente que
        // se llame igual. Es la misma vuelta de tuerca que la lista DEUDA del frontend.
        for (String nombre : SIN_CERROJO_A_PROPOSITO.keySet()) {
            try (Stream<Path> ficheros = Files.walk(Path.of("src/main/java"))) {
                assertThat(ficheros.anyMatch(f -> f.getFileName().toString().equals(nombre)))
                        .as("la excepción declarada para %s apunta a un fichero que ya no existe", nombre).isTrue();
            }
        }
    }

    /**
     * Solo cuentan las anotaciones DE VERDAD, las que abren línea.
     *
     * <p>Contar la cadena suelta hacía que esta prueba se acusara a sí misma: el javadoc de
     * {@link CerrojoDeTrabajosConfig} menciona {@code @Scheduled} al explicar la regla, y eso
     * contaba como un cron sin cerrojo.
     */
    private int cuenta(Pattern anotacion, String codigo) {
        return (int) anotacion.matcher(codigo).results().count();
    }
}
