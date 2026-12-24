package com.nx036.dropshipping.infrastructure.security;

import com.nx036.dropshipping.testsupport.SourceTree;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Si hay un solo {@code @PreAuthorize} en la aplicación, la seguridad de método tiene que estar activada.
 *
 * <p>Sin {@code @EnableMethodSecurity}, Spring no crea los proxies y la anotación NO SE EJECUTA: es texto.
 * Hoy no abre ningún agujero —las tres rutas que la llevan cuelgan de {@code /api/admin/**}, que la cadena
 * ya cierra por URL—, pero es peor que no tenerla: el siguiente que escriba
 * {@code @PreAuthorize("hasRole('OPERATOR')")} en un endpoint bajo {@code /api/me/**} creerá que lo ha
 * restringido, y quedará abierto a cualquier usuario autenticado sin un solo síntoma.
 *
 * <p>Las dos salidas válidas son activarla o no usar la anotación. Esta prueba impide la tercera, que es
 * la que había: usarla y que no haga nada.
 */
class MethodSecurityEnabledTest {

    @Test
    @DisplayName("si se usa @PreAuthorize, @EnableMethodSecurity está declarada")
    void ifPreAuthorizeIsUsedMethodSecurityIsEnabled() throws IOException {
        List<String> withPreAuthorize = new ArrayList<>();
        boolean activated = false;

        for (Path source : javaFiles()) {
            String text = Files.readString(source, StandardCharsets.UTF_8);
            if (text.contains("@PreAuthorize")) {
                withPreAuthorize.add(source.getFileName().toString());
            }
            if (text.contains("@EnableMethodSecurity")) {
                activated = true;
            }
        }

        if (withPreAuthorize.isEmpty()) {
            return; // Nadie la usa: la autorización es solo por URL y no hace falta activarla.
        }
        assertThat(activated)
                .as("%s usan @PreAuthorize y no hay @EnableMethodSecurity: esas anotaciones no se ejecutan",
                        withPreAuthorize)
                .isTrue();
    }

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> paths = SourceTree.mainJava().stream()) {
            return paths.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }
}
