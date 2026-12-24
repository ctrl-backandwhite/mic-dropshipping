package com.nx036.dropshipping.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * El código fuente de TODOS los módulos, para las pruebas que lo recorren buscando algo prohibido.
 *
 * <p>Cada prueba corre con su módulo como carpeta de trabajo, así que un {@code Path.of("src/main/java")} solo ve ese
 * módulo: seguiría en verde sin mirar el resto. La lista sale del {@code pom.xml} padre, y un módulo sin código es un
 * error, no una carpeta que se salta.
 */
public final class SourceTree {

    private static final Pattern MODULE = Pattern.compile("<module>([^<]+)</module>");
    private static final String ROOT_MARKER = "eclipse-java-formatter.xml";

    private SourceTree() {
    }

    /** Todos los {@code .java} de producción del repositorio. */
    public static List<Path> mainJava() {
        List<Path> sources = new ArrayList<>();
        for (Path module : modules()) {
            Path folder = module.resolve("src/main/java");
            try (Stream<Path> files = Files.walk(folder)) {
                List<Path> found = files.filter(f -> f.toString().endsWith(".java")).toList();
                if (found.isEmpty()) {
                    throw new IllegalStateException("El módulo " + module.getFileName() + " no tiene código");
                }
                sources.addAll(found);
            } catch (IOException e) {
                throw new UncheckedIOException("No se pudo leer " + folder, e);
            }
        }
        return sources;
    }

    /** Las carpetas de los módulos que declara el padre. */
    public static List<Path> modules() {
        Path root = root();
        try {
            Matcher declared = MODULE.matcher(Files.readString(root.resolve("pom.xml")));
            List<Path> modules = new ArrayList<>();
            while (declared.find()) {
                modules.add(root.resolve(declared.group(1).trim()));
            }
            if (modules.isEmpty()) {
                throw new IllegalStateException("El pom.xml de " + root + " no declara módulos");
            }
            return modules;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Un fichero de configuración de la aplicación ({@code application.yml}…): vive en {@code app}, no en cada módulo. */
    public static Path configuration(String name) {
        return root().resolve("app/src/main/resources").resolve(name);
    }

    /** La raíz del repositorio, se lance la prueba desde ella o desde un módulo. */
    public static Path root() {
        Path folder = Path.of("").toAbsolutePath();
        while (folder != null && !Files.exists(folder.resolve(ROOT_MARKER))) {
            folder = folder.getParent();
        }
        if (folder == null) {
            throw new IllegalStateException("No se encuentra la raíz del repositorio (" + ROOT_MARKER + ")");
        }
        return folder;
    }
}
