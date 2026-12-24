package com.nx036.dropshipping.config;

import com.nx036.dropshipping.NexaDropApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.annotation.AnnotationBeanNameGenerator;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Las anotaciones con expresiones ({@code @Cacheable}, {@code @PreAuthorize}, {@code @Query}…) nombran clases, beans y
 * métodos dentro de un texto. Al mover o renombrar uno, el compilador no avisa y la aplicación arranca: falla la primera
 * petición que pasa por ahí. El 24-dic-2026 doce consultas de producto se quedaron citando un método ya renombrado.
 */
@DisplayName("Lo que se nombra dentro de una expresión existe")
class ClassNamesInExpressionsTest {

    private static final Pattern TYPE = Pattern.compile("\\bT\\((\\w+\\.[\\w.$]+)\\)(?:\\.(\\w+)\\()?");
    private static final Pattern ARGUMENT = Pattern.compile("#([a-z]\\w*)");
    private static final Pattern QUERY_PARAMETER = Pattern.compile("(?<![:\\w]):([a-z]\\w*)");
    private static final Set<String> SPRING_VARIABLES = Set.of("result", "root", "authentication", "this");
    private static final Pattern BEAN = Pattern.compile("@([a-z]\\w*)\\.(\\w+)\\(");

    private final Map<String, Class<?>> beans = new HashMap<>();
    private final Set<String> expressions = new TreeSet<>();
    private final List<Method> methods = new ArrayList<>();

    ClassNamesInExpressionsTest() throws ClassNotFoundException {
        // Todas las clases, también las interfaces: las consultas viven en los repositorios, que no son componentes.
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition definition) {
                return true;
            }
        };
        scanner.addIncludeFilter((reader, factory) -> true);
        for (BeanDefinition definition : scanner.findCandidateComponents(NexaDropApplication.class.getPackageName())) {
            Class<?> type = Class.forName(definition.getBeanClassName(), false, getClass().getClassLoader());
            if (!type.isInterface()) {
                beans.putIfAbsent(AnnotationBeanNameGenerator.INSTANCE.generateBeanName(definition, null), type);
            }
            methods.addAll(List.of(type.getDeclaredMethods()));
            Stream.concat(Stream.of(type.getAnnotations()),
                    Stream.of(type.getDeclaredMethods()).map(Method::getAnnotations).flatMap(Stream::of))
                    .filter(annotation -> !(annotation instanceof DisplayName)).map(Annotation::toString)
                    .forEach(expressions::add);
        }
    }

    @Test
    @DisplayName("toda clase citada como T(...) se puede cargar, y tiene el método que se le llama")
    void everyTypeNamedInAnAnnotationCanBeLoaded() throws ClassNotFoundException {
        Set<String> missing = new TreeSet<>();
        int found = 0;
        for (MatchResult named : matches(TYPE)) {
            found++;
            Class<?> type = Class.forName(named.group(1));
            if (named.group(2) != null && !hasMethod(type, named.group(2))) {
                missing.add(named.group());
            }
        }

        assertThat(found).as("si no encuentra ninguna, la prueba ha dejado de mirar").isGreaterThan(3);
        assertThat(missing).as("métodos que no existen").isEmpty();
    }

    @Test
    @DisplayName("todo bean citado como @nombre.metodo() existe, y tiene ese método")
    void everyBeanNamedInAnAnnotationExists() {
        Set<String> missing = new TreeSet<>();
        int found = 0;
        for (MatchResult named : matches(BEAN)) {
            found++;
            Class<?> type = beans.get(named.group(1));
            if (type == null || !hasMethod(type, named.group(2))) {
                missing.add(named.group());
            }
        }

        assertThat(found).as("si no encuentra ninguno, la prueba ha dejado de mirar").isGreaterThan(3);
        assertThat(missing).as("beans o métodos que no existen").isEmpty();
    }

    @Test
    @DisplayName("todo #argumento de una clave de caché y todo :parámetro de una consulta es un parámetro de su método")
    void everyArgumentNamedInAnExpressionIsAParameter() {
        Set<String> missing = new TreeSet<>();
        int found = 0;
        for (Method method : methods) {
            Set<String> parameters = Stream.of(method.getParameters())
                    .map(p -> p.isAnnotationPresent(Param.class) ? p.getAnnotation(Param.class).value() : p.getName())
                    .collect(Collectors.toSet());
            Cacheable cached = method.getAnnotation(Cacheable.class);
            Query query = method.getAnnotation(Query.class);
            Stream<MatchResult> named = Stream.concat(
                    cached == null
                            ? Stream.empty()
                            : ARGUMENT.matcher(cached.key() + cached.condition() + cached.unless()).results(),
                    // Lo que va entre comillas es dato, no parámetro.
                    query == null
                            ? Stream.empty()
                            : QUERY_PARAMETER.matcher(query.value().replaceAll("'[^']*'", "''")).results());
            for (String name : named.map(m -> m.group(1)).filter(n -> !SPRING_VARIABLES.contains(n)).toList()) {
                found++;
                if (!parameters.contains(name)) {
                    missing.add(method.getDeclaringClass().getSimpleName() + "." + method.getName() + ": " + name);
                }
            }
        }

        assertThat(found).as("si no encuentra ninguno, la prueba ha dejado de mirar").isGreaterThan(100);
        assertThat(missing).as("parámetros que no existen").isEmpty();
    }

    private Iterable<MatchResult> matches(Pattern pattern) {
        return expressions.stream().map(pattern::matcher).flatMap(Matcher::results).toList();
    }

    private static boolean hasMethod(Class<?> type, String name) {
        return Stream.of(type.getMethods()).anyMatch(method -> method.getName().equals(name));
    }
}
