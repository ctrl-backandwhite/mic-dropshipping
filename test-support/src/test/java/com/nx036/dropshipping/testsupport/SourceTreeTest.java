package com.nx036.dropshipping.testsupport;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Las pruebas que recorren el código ven todos los módulos")
class SourceTreeTest {

    @Test
    @DisplayName("los módulos salen del pom padre, y están los de siempre")
    void modulesComeFromTheParentPom() {
        assertThat(SourceTree.modules()).extracting(m -> m.getFileName().toString()).contains("common", "app",
                "test-support");
    }

    @Test
    @DisplayName("hay código de cada módulo declarado")
    void everyModuleContributesSources() {
        List<Path> sources = SourceTree.mainJava();

        assertThat(SourceTree.modules()).allSatisfy(
                module -> assertThat(sources).as("%s", module.getFileName()).anyMatch(f -> f.startsWith(module)));
    }
}
