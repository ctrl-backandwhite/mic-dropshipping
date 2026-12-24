package com.nx036.dropshipping.infrastructure.persistence.repository;

import com.nx036.dropshipping.NexaDropApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.beans.Introspector;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Una proyección de Spring Data casa cada getter con el alias que lleva la consulta, y eso no lo mira ni el compilador ni
 * el arranque: con el getter renombrado y el alias no, la cola de compras respondía 500 (24-dic-2026).
 */
@DisplayName("Cada getter de una proyección tiene su alias en la consulta")
class ProjectionAliasTest {

    @Test
    @DisplayName("ninguna consulta deja un getter sin alias")
    void everyProjectionGetterHasAnAlias() throws ClassNotFoundException {
        Set<String> missing = new TreeSet<>();
        int checked = 0;
        for (Method method : queries()) {
            String query = method.getAnnotation(Query.class).value();
            for (Method getter : projection(method.getGenericReturnType())) {
                checked++;
                String property = Introspector.decapitalize(getter.getName().replaceFirst("^(get|is)", ""));
                if (!Pattern.compile("(?i)\\bAS\\s+\"?" + property + "\\b").matcher(query).find()) {
                    missing.add(method.getDeclaringClass().getSimpleName() + "." + method.getName() + " → " + property);
                }
            }
        }

        assertThat(checked).as("si no mira ninguno, la prueba ha dejado de servir").isGreaterThan(3);
        assertThat(missing).isEmpty();
    }

    private static Set<Method> queries() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition definition) {
                return true;
            }
        };
        scanner.addIncludeFilter(new AssignableTypeFilter(Repository.class));
        Set<Method> found = new HashSet<>();
        for (BeanDefinition bean : scanner.findCandidateComponents(NexaDropApplication.class.getPackageName())) {
            for (Method method : Class.forName(bean.getBeanClassName()).getDeclaredMethods()) {
                if (method.isAnnotationPresent(Query.class)) {
                    found.add(method);
                }
            }
        }
        return found;
    }

    /** Los getters de la interfaz propia que devuelve la consulta, sola o dentro de una lista o página. */
    private static Method[] projection(Type returned) {
        Type type = returned instanceof ParameterizedType generic ? generic.getActualTypeArguments()[0] : returned;
        boolean own = type instanceof Class<?> projected && projected.isInterface()
                && projected.getName().startsWith(NexaDropApplication.class.getPackageName());
        return own ? ((Class<?>) type).getDeclaredMethods() : new Method[0];
    }
}
