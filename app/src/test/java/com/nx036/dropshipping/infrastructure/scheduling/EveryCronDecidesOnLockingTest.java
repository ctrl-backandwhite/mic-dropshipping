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
 * {@code @SchedulerLock} y sin entrar en {@link #DELIBERATELY_UNLOCKED} falla aquí, y quien lo
 * escriba tiene que responder a esa pregunta antes de seguir.
 */
class EveryCronDecidesOnLockingTest {

    private static final Pattern SCHEDULED_ANNOTATION = Pattern.compile("(?m)^\\s*@Scheduled\\b");
    private static final Pattern LOCK_ANNOTATION = Pattern.compile("(?m)^\\s*@SchedulerLock\\b");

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
    private record Exempt(int howMany, String reason) {
    }

    /**
     * CUÁNTOS crones de cada fichero van sin cerrojo, no «este fichero está exento».
     *
     * <p>La diferencia importa y costó verla: `CatalogWarmer` tiene DOS crones, uno con
     * cerrojo y otro sin él. Eximiendo el fichero entero se dejaba de vigilar también al que SÍ debe
     * llevarlo, y el día que alguien se lo quitara no fallaría nada aquí.
     */
    private static final Map<String, Exempt> DELIBERATELY_UNLOCKED = Map.of("OutboxDispatcher.java",
            new Exempt(1, "toma los eventos con SELECT ... FOR UPDATE SKIP LOCKED: N réplicas se reparten el lote"),
            "EmailQueueService.java",
            new Exempt(1, "reclama cada correo con un UPDATE condicional (reclamarParaEnvio) antes de enviarlo"),
            "CatalogWarmer.java",
            new Exempt(1, "precalientaElPrecio calienta una caché EN MEMORIA: con cerrojo solo se calentaría un JVM"),
            "CrossReplicaPriceInvalidation.java",
            new Exempt(1, "la marca de «precio cambiado» vive en la memoria de la réplica que recibió el lote: "
                    + "con cerrojo, otra réplica la volcaría sin nada anotado y la nota se quedaría sin avisar"),
            "PromotionWatcher.java",
            new Exempt(1, "vacía la caché EN MEMORIA de cada réplica cuando una rebaja cruza su hora: con cerrojo "
                    + "solo la limpiaría una"));

    @Test
    @DisplayName("ningún cron se queda sin decidir si corre en una réplica o en todas")
    void everyCronDecidesItsConcurrency() throws IOException {
        List<String> undecided = new ArrayList<>();

        try (Stream<Path> files = SourceTree.mainJava().stream()) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String codeText = Files.readString(file);
                if (!SCHEDULED_ANNOTATION.matcher(codeText).find()) {
                    continue;
                }
                String name = file.getFileName().toString();
                Exempt exempt = DELIBERATELY_UNLOCKED.get(name);
                int scheduled = count(SCHEDULED_ANNOTATION, codeText);
                int withLock = count(LOCK_ANNOTATION, codeText) + (exempt == null ? 0 : exempt.howMany());
                if (scheduled != withLock) {
                    undecided.add("%s: %d @Scheduled y %d @SchedulerLock".formatted(name, scheduled, withLock));
                }
            }
        }

        assertThat(undecided)
                .as("cada @Scheduled necesita su @SchedulerLock, o entrar en SIN_CERROJO_A_PROPOSITO "
                        + "con el motivo escrito. La pregunta es: ¿qué pasa si esto corre dos veces a la vez?")
                .isEmpty();
    }

    @Test
    @DisplayName("toda excepción a la regla lleva su motivo escrito")
    void exceptionsAreJustified() {
        // Una lista de excepciones sin motivos se convierte en el sitio donde se esconde lo que no se
        // quiso pensar. Con el motivo al lado, quien la lea puede comprobar si sigue siendo cierto.
        assertThat(DELIBERATELY_UNLOCKED.values()).allSatisfy(e -> {
            assertThat(e.reason()).isNotBlank();
            // Y cuántos: un cero exime sin eximir nada y deja la entrada como ruido.
            assertThat(e.howMany()).isPositive();
        });
    }

    @Test
    @DisplayName("las excepciones declaradas siguen existiendo")
    void exceptionsDoNotFossilize() throws IOException {
        // Si una clase se renombra o se borra, su excepción se queda aquí tapando a la siguiente que
        // se llame igual. Es la misma vuelta de tuerca que la lista DEUDA del frontend.
        for (String name : DELIBERATELY_UNLOCKED.keySet()) {
            try (Stream<Path> files = SourceTree.mainJava().stream()) {
                assertThat(files.anyMatch(f -> f.getFileName().toString().equals(name)))
                        .as("la excepción declarada para %s apunta a un fichero que ya no existe", name).isTrue();
            }
        }
    }

    /**
     * Solo cuentan las anotaciones DE VERDAD, las que abren línea.
     *
     * <p>Contar la cadena suelta hacía que esta prueba se acusara a sí misma: el javadoc de
     * {@link JobLockConfig} menciona {@code @Scheduled} al explicar la regla, y eso
     * contaba como un cron sin cerrojo.
     */
    private int count(Pattern annotation, String codeText) {
        return (int) annotation.matcher(codeText).results().count();
    }
}
