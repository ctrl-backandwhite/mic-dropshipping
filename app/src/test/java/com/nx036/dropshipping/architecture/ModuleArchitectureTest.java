package com.nx036.dropshipping.architecture;

import com.nx036.dropshipping.testsupport.SourceTree;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lo que Maven no vigila. Maven ya impide que un módulo use a uno de los de abajo; aquí se comprueba el paquete, lo que
 * un módulo puede tocar de otro y hacia dónde apuntan las capas.
 */
class ModuleArchitectureTest {

    private static final String BASE = "com.nx036.dropshipping.";

    /**
     * Clases que ya se saltaban las capas al partir el backend en módulos. Son un tope: no se añade ninguna y, cuando se
     * quita una, se baja el número.
     */
    private static final int APPLICATION_TO_INFRASTRUCTURE = 125;
    private static final int APPLICATION_TO_API = 76;

    /** Pares que ya se llamaban igual antes de partir el backend: `CatalogDtos` y `StorefrontViews`. */
    private static final Set<String> SAME_NAME_BEFORE = Set.of("CategoryView", "SupplierView", "VariantView");

    private static List<String> modules;
    private static JavaClasses classes;

    @BeforeAll
    static void load() {
        modules = SourceTree.modules().stream().map(m -> m.getFileName().toString())
                .filter(m -> !m.equals("app") && !m.equals("test-support")).toList();
        classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.nx036.dropshipping");
        assertThat(classes.size()).as("clases leídas: con pocas, las reglas pasarían sin mirar nada")
                .isGreaterThan(1500);
    }

    @Test
    @DisplayName("Cada clase vive en el paquete de su módulo")
    void everyClassLivesInThePackageOfItsModule() {
        Set<String> misplaced = new TreeSet<>();
        for (JavaClass type : classes) {
            String location = type.getSource().map(s -> s.getUri().toString()).orElse("");
            for (String module : modules) {
                boolean inModule = location.contains("/" + module + "/target/")
                        || location.contains("/dropshipping-" + module + "-");
                if (inModule && !module.equals(moduleOf(type))) {
                    misplaced.add(module + ": " + type.getName());
                }
            }
        }
        assertThat(misplaced).isEmpty();
    }

    @Test
    @DisplayName("Un módulo no usa las implementaciones de otro, solo sus interfaces")
    void noModuleReachesIntoTheImplementationsOfAnother() {
        assertThat(origins(d -> !moduleOf(d.getOriginClass()).equals(moduleOf(d.getTargetClass()))
                && modules.contains(moduleOf(d.getOriginClass()))
                && (d.getTargetClass().getPackageName() + ".").contains(".impl."))).isEmpty();
    }

    @Test
    @DisplayName("El dominio no conoce ninguna otra capa")
    void theDomainKnowsNoOtherLayer() {
        assertThat(origins(d -> "domain".equals(layerOf(d.getOriginClass()))
                && Set.of("api", "application", "infrastructure").contains(layerOf(d.getTargetClass())))).isEmpty();
    }

    @Test
    @DisplayName("No crece el número de clases de application que usan infrastructure o api")
    void theApplicationLayerDoesNotGetMoreCoupled() {
        assertThat(origins(from("application", "infrastructure"))).hasSize(APPLICATION_TO_INFRASTRUCTURE);
        assertThat(origins(from("application", "api"))).hasSize(APPLICATION_TO_API);
    }

    @Test
    @DisplayName("Dos DTO no se llaman igual: la documentación de la API los mezclaría en uno")
    void noTwoDtosShareTheirSimpleName() {
        Map<String, Long> times = classes.stream().filter(c -> c.getPackageName().contains(".dto"))
                .filter(c -> !c.isAnonymousClass() && !c.getSimpleName().endsWith("Builder"))
                .collect(Collectors.groupingBy(JavaClass::getSimpleName, Collectors.counting()));
        assertThat(times).hasSizeGreaterThan(200);
        times.values().removeIf(n -> n == 1);
        assertThat(times.keySet()).isEqualTo(SAME_NAME_BEFORE);
    }

    private static Predicate<Dependency> from(String layer, String target) {
        return d -> layer.equals(layerOf(d.getOriginClass())) && target.equals(layerOf(d.getTargetClass()));
    }

    /** Las clases de primer nivel que tienen alguna dependencia así. */
    private static Set<String> origins(Predicate<Dependency> wrong) {
        return classes.stream().flatMap(c -> c.getDirectDependenciesFromSelf().stream())
                .filter(d -> d.getTargetClass().getName().startsWith(BASE)).filter(wrong)
                .map(d -> d.getOriginClass().getName().replaceAll("\\$.*", ""))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static String moduleOf(JavaClass type) {
        String first = segment(type, 0);
        return modules.contains(first) ? first : "app";
    }

    private static String layerOf(JavaClass type) {
        return segment(type, "app".equals(moduleOf(type)) ? 0 : 1);
    }

    private static String segment(JavaClass type, int position) {
        String name = type.getPackageName();
        String[] parts = name.startsWith(BASE) ? name.substring(BASE.length()).split("\\.") : new String[0];
        return parts.length > position ? parts[position] : "";
    }
}
