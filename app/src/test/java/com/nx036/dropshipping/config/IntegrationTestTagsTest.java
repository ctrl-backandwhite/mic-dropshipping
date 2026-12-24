package com.nx036.dropshipping.config;

import com.nx036.dropshipping.testsupport.SourceTree;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** {@code scripts/modules.py --it} elige las pruebas de integración por su etiqueta: una sin ella no se pasaría nunca. */
class IntegrationTestTagsTest {

    private static final Pattern TAG = Pattern.compile("^@Tag\\(\"([^\"]+)\"\\)", Pattern.MULTILINE);

    @Test
    @DisplayName("Toda prueba de integración dice con @Tag qué módulos cubre, y esos módulos existen")
    void everyIntegrationTestNamesItsModules() throws IOException {
        Set<String> modules = SourceTree.modules().stream().map(m -> m.getFileName().toString())
                .collect(Collectors.toSet());
        List<String> wrong = new ArrayList<>();
        int seen = 0;
        try (Stream<Path> files = Files.walk(SourceTree.root().resolve("app/src/test/java"))) {
            for (Path file : files.filter(f -> f.toString().endsWith("IT.java")).toList()) {
                seen++;
                Matcher tag = TAG.matcher(Files.readString(file));
                int tags = 0;
                while (tag.find()) {
                    tags++;
                    if (!modules.contains(tag.group(1))) {
                        wrong.add(file.getFileName() + ": no existe el módulo " + tag.group(1));
                    }
                }
                if (tags == 0) {
                    wrong.add(file.getFileName() + ": sin @Tag");
                }
            }
        }
        assertThat(seen).isGreaterThan(50);
        assertThat(wrong).isEmpty();
    }
}
