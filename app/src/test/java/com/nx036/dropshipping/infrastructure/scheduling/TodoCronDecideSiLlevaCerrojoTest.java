package com.nx036.dropshipping.infrastructure.scheduling;

import com.nx036.dropshipping.testsupport.SourceTree;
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
     * Los que NO llevan cerrojo, y por qué.
     *
     * <p>Los dos primeros reclaman su trabajo de forma atómica en la base, así que varias réplicas a
     * la vez se REPARTEN las filas en vez de repetirlas — que es justo lo que se quiere de un
     * vaciador de cola.
     *
     * <p>El tercero es de otra naturaleza y conviene no confundirlos: <b>repite el trabajo a
     * propósito, una vez por réplica</b>, porque lo que calienta vive en la MEMORIA de cada JVM. Un
     * cerrojo ahí no ahorra: deja frías a todas las réplicas menos una, y encima a la que no
     * atiende tráfico. Medido en preproducción el 22-oct-2026.
     */
    private record Exento(int cuantos, String porque) {
    }

    /**
     * CUÁNTOS crones de cada fichero van sin cerrojo, no «este fichero está exento».
     *
     * <p>La diferencia importa y costó verla: `PrecalentadorDeCatalogo` tiene DOS crones, uno con
     * cerrojo y otro sin él. Eximiendo el fichero entero se dejaba de vigilar también al que SÍ debe
     * llevarlo, y el día que alguien se lo quitara no fallaría nada aquí.
     */
    private static final Map<String, Exento> SIN_CERROJO_A_PROPOSITO = Map.of("OutboxDispatcher.java",
            new Exento(1, "toma los eventos con SELECT ... FOR UPDATE SKIP LOCKED: N réplicas se reparten el lote"),
            "EmailQueueService.java",
            new Exento(1, "reclama cada correo con un UPDATE condicional (reclamarParaEnvio) antes de enviarlo"),
            "PrecalentadorDeCatalogo.java",
            new Exento(1, "precalientaElPrecio calienta una caché EN MEMORIA: con cerrojo solo se calentaría un JVM"),
            "InvalidacionDePreciosEntreReplicas.java",
            new Exento(1, "la marca de «precio cambiado» vive en la memoria de la réplica que recibió el lote: "
                    + "con cerrojo, otra réplica la volcaría sin nada anotado y la nota se quedaría sin avisar"),
            "VigilanteDeRebajas.java",
            new Exento(1, "vacía la caché EN MEMORIA de cada réplica cuando una rebaja cruza su hora: con cerrojo "
                    + "solo la limpiaría una"));

    @Test
    @DisplayName("ningún cron se queda sin decidir si corre en una réplica o en todas")
    void todoCronDecideSuConcurrencia() throws IOException {
        List<String> sinDecidir = new ArrayList<>();

        try (Stream<Path> ficheros = SourceTree.mainJava().stream()) {
            for (Path fichero : ficheros.filter(f -> f.toString().endsWith(".java")).toList()) {
                String codigo = Files.readString(fichero);
                if (!ANOTACION_PROGRAMADO.matcher(codigo).find()) {
                    continue;
                }
                String nombre = fichero.getFileName().toString();
                Exento exento = SIN_CERROJO_A_PROPOSITO.get(nombre);
                int programados = cuenta(ANOTACION_PROGRAMADO, codigo);
                int conCerrojo = cuenta(ANOTACION_CERROJO, codigo) + (exento == null ? 0 : exento.cuantos());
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
        assertThat(SIN_CERROJO_A_PROPOSITO.values()).allSatisfy(e -> {
            assertThat(e.porque()).isNotBlank();
            // Y cuántos: un cero exime sin eximir nada y deja la entrada como ruido.
            assertThat(e.cuantos()).isPositive();
        });
    }

    @Test
    @DisplayName("las excepciones declaradas siguen existiendo")
    void lasExcepcionesNoSeFosilizan() throws IOException {
        // Si una clase se renombra o se borra, su excepción se queda aquí tapando a la siguiente que
        // se llame igual. Es la misma vuelta de tuerca que la lista DEUDA del frontend.
        for (String nombre : SIN_CERROJO_A_PROPOSITO.keySet()) {
            try (Stream<Path> ficheros = SourceTree.mainJava().stream()) {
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
