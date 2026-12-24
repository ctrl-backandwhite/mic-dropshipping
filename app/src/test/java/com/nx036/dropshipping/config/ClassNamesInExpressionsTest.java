package com.nx036.dropshipping.config;

import com.nx036.dropshipping.NexaDropApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Las anotaciones con expresiones ({@code @Cacheable}, {@code @PreAuthorize}…) nombran clases dentro de un texto. Al
 * mover o renombrar una, el compilador no avisa: falla la primera petición que pasa por ahí.
 */
@DisplayName("Las clases nombradas dentro de expresiones existen")
class ClassNamesInExpressionsTest {

    private static final Pattern TYPE = Pattern.compile("T\\(([\\w.$]+)\\)");

    @Test
    @DisplayName("toda clase citada como T(...) en una anotación se puede cargar")
    void everyTypeNamedInAnAnnotationCanBeLoaded() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(true);
        Set<String> named = new TreeSet<>();
        for (BeanDefinition bean : scanner.findCandidateComponents(NexaDropApplication.class.getPackageName())) {
            Class<?> type = Class.forName(bean.getBeanClassName(), false, getClass().getClassLoader());
            Stream.concat(Stream.of(type.getAnnotations()),
                    Stream.of(type.getDeclaredMethods()).map(Method::getAnnotations).flatMap(Stream::of))
                    .map(Annotation::toString).map(TYPE::matcher).flatMap(Matcher::results)
                    .forEach(found -> named.add(found.group(1)));
        }

        assertThat(named).as("si no encuentra ninguna, la prueba ha dejado de mirar").hasSizeGreaterThan(3);
        assertThat(named).allSatisfy(name -> assertThat(Class.forName(name)).isNotNull());
    }
}
