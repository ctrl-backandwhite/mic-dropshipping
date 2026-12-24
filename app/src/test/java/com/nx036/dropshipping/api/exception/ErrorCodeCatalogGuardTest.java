package com.nx036.dropshipping.api.exception;

import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.testsupport.SourceTree;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guardia: toda excepción de negocio con CÓDIGO (primer argumento literal o constante) tiene que estar
 * catalogada en {@link ErrorCode}. Si no lo está, el cliente recibe el texto fijo del lanzador, siempre
 * en el mismo idioma (visto en PRE el 18-dic con CAPTCHA_FAILED y X-Lang: de).
 */
class ErrorCodeCatalogGuardTest {

    private static final Pattern THROW = Pattern.compile(
            "new\\s+(?:Business|Argument|Domain|Conflict|NotFound|RateLimitExceeded)Exception\\(\\s*([A-Za-z_][\\w.]*|\"[^\"]*\")\\s*,");
    private static final Pattern CONSTANT = Pattern
            .compile("static\\s+final\\s+String\\s+(\\w+)\\s*=\\s*\"([A-Z][A-Z0-9_]*)\"");
    private static final Pattern CODE_SHAPE = Pattern.compile("[A-Z][A-Z0-9_]*");

    @Test
    void everyCodeThrownIsInErrorCode() throws IOException {
        Map<String, String> constants = new TreeMap<>();
        Map<String, String> thrown = new TreeMap<>();
        try (Stream<Path> files = SourceTree.mainJava().stream()) {
            for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                Matcher m = CONSTANT.matcher(Files.readString(p));
                while (m.find()) {
                    constants.put(m.group(1), m.group(2));
                }
            }
        }
        try (Stream<Path> files = SourceTree.mainJava().stream()) {
            for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                Matcher m = THROW.matcher(Files.readString(p));
                while (m.find()) {
                    String arg = m.group(1);
                    String code = arg.startsWith("\"")
                            ? arg.substring(1, arg.length() - 1)
                            : constants.get(arg.substring(arg.lastIndexOf('.') + 1));
                    if (code != null && CODE_SHAPE.matcher(code).matches()) {
                        thrown.put(code, p.getFileName().toString());
                    }
                }
            }
        }
        Set<String> missing = new TreeSet<>();
        for (Map.Entry<String, String> e : thrown.entrySet()) {
            if (ErrorCode.localize(e.getKey(), "es") == null) {
                missing.add(e.getKey() + " (" + e.getValue() + ")");
            }
        }
        assertThat(thrown).isNotEmpty();
        assertThat(missing).as("códigos lanzados que no están en ErrorCode").isEmpty();
    }
}
