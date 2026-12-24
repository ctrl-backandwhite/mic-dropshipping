package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.BaseIntegration;
import com.nx036.dropshipping.identity.infrastructure.security.RateLimitFilter;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EntityType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.origin.OriginTrackedValue;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.CacheManager;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * La FOTO de la aplicación arrancada: rutas, permisos, beans, entidades, tareas, filtros, cachés y configuración.
 *
 * <p>Sirve para demostrar que una reorganización no cambia nada: se hace antes y después y se comparan las carpetas.
 * Los nombres de clase salen SIN paquete, que es lo único que puede cambiar. No corre en la batería normal:
 *
 * <pre>mvn verify -Dit.test=ApplicationSnapshotIT -Dtest=ZZZ -Dsurefire.failIfNoSpecifiedTests=false -Dsnapshot=/ruta</pre>
 */
@EnabledIfSystemProperty(named = "snapshot", matches = ".+")
@Tag("app")
class ApplicationSnapshotIT extends BaseIntegration {

    private static final String OWN_PACKAGE = "com\\.(nexaplatform|nx036)\\.dropshipping\\.(?:[a-z0-9]+\\.)*";
    private static final List<String> ROLES = List.of("USER", "PARTNER", "REVIEWER", "OPERATOR", "ADMIN");

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private EntityManagerFactory entityManagerFactory;
    @Autowired
    private RateLimitFilter rateLimit;

    @Test
    @DisplayName("Guarda la foto de la aplicación en la carpeta indicada")
    void snapshot() throws IOException {
        List<String> beans = beans();
        write("beans.txt", beans);
        write("routes.txt", routes());
        write("permissions.txt", permissions());
        write("entities.txt", entities());
        write("tasks.txt", tasks());
        write("kafka.txt", listeners());
        write("filters.txt", filters());
        write("caches.txt", context.getBean(CacheManager.class).getCacheNames().stream().sorted().toList());
        write("configuration.txt", configuration());
        write("migrations.txt",
                jdbcTemplate.queryForList(
                        "SELECT orderexecuted || ' ' || id || ' ' || author || ' ' || filename || ' ' || md5sum "
                                + "FROM databasechangelog ORDER BY orderexecuted",
                        String.class));
        write("openapi.json", List.of(contract()));
        assertThat(beans).hasSizeGreaterThan(1_000);
    }

    /** Sin filtros de seguridad: el contrato solo se sirve con sesión de navegador y aquí interesa su contenido. */
    private String contract() {
        try {
            String json = MockMvcBuilders.webAppContextSetup(context).build().perform(get("/v3/api-docs/everything"))
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertThat(json).contains("/api/catalog/products");
            return withoutPackage(new ObjectMapper().readTree(json).toPrettyString());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Los grupos publicados no cubren toda la API; este sí. */
    @TestConfiguration
    static class WholeApi {
        @Bean
        GroupedOpenApi everything() {
            return GroupedOpenApi.builder().group("everything").pathsToMatch("/**").build();
        }
    }

    private List<String> beans() {
        ConfigurableListableBeanFactory beanFactory = ((ConfigurableApplicationContext) context).getBeanFactory();
        Set<String> lines = new TreeSet<>();
        for (String name : beanFactory.getBeanDefinitionNames()) {
            Class<?> type = beanFactory.getType(name, false);
            String typeName = type == null ? "?" : type.getName();
            lines.add(withoutPackage(name) + " : " + withoutPackage(typeName).replaceAll("\\$\\$.*|\\$Proxy\\d+", "")
                    + " " + beanFactory.getBeanDefinition(name).getScope()
                    + (beanFactory.getBeanDefinition(name).isPrimary() ? " primary" : ""));
        }
        return List.copyOf(lines);
    }

    private Map<RequestMappingInfo, HandlerMethod> handlers() {
        return context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class).getHandlerMethods();
    }

    private List<String> routes() {
        return handlers().entrySet().stream().map(e -> {
            HandlerMethod handler = e.getValue();
            PreAuthorize onMethod = AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), PreAuthorize.class);
            PreAuthorize onClass = AnnotatedElementUtils.findMergedAnnotation(handler.getBeanType(),
                    PreAuthorize.class);
            return e.getKey() + " -> " + handler.getBeanType().getSimpleName() + "#" + handler.getMethod().getName()
                    + " handler=" + (onMethod == null ? "-" : onMethod.value()) + " typeName="
                    + (onClass == null ? "-" : onClass.value());
        }).map(ApplicationSnapshotIT::withoutPackage).sorted().toList();
    }

    /** Cada ruta, llamada de verdad por cada papel: lo que importa es a quién se le cierra la puerta. */
    private List<String> permissions() {
        List<String> lines = new ArrayList<>();
        for (RequestMappingInfo mapping : handlers().keySet()) {
            Set<RequestMethod> methods = mapping.getMethodsCondition().getMethods();
            for (String pattern : mapping.getPatternValues()) {
                String uri = pattern.replaceAll("\\{\\*?[^}]+}", "00000000-0000-0000-0000-000000000000");
                for (RequestMethod method : methods.isEmpty() ? Set.of(RequestMethod.GET) : methods) {
                    StringBuilder line = new StringBuilder(
                            method + " " + pattern + " anonimo=" + gate(method, uri, null));
                    for (String role : ROLES) {
                        line.append(' ').append(role).append('=').append(gate(method, uri, jwt.userToken(role)));
                    }
                    lines.add(line.toString());
                }
            }
        }
        lines.sort(null);
        return lines;
    }

    private String gate(RequestMethod method, String uri, String token) {
        rateLimit.reset();
        try {
            WebTestClient.RequestBodySpec request = client.method(HttpMethod.valueOf(method.name())).uri(uri);
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            int status = (method == RequestMethod.GET || method == RequestMethod.DELETE
                    ? request.exchange()
                    : request.contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange())
                    .returnResult(Void.class).getStatus().value();
            return status == 401 || status == 403 ? String.valueOf(status) : "pasa";
        } catch (RuntimeException | AssertionError e) {
            return "pasa";
        }
    }

    private List<String> entities() {
        Set<String> lines = new TreeSet<>();
        for (EntityType<?> entity : entityManagerFactory.getMetamodel().getEntities()) {
            lines.add(entity.getName() + " " + entity.getAttributes().stream().map(ApplicationSnapshotIT::attribute)
                    .sorted().collect(Collectors.joining(", ")));
        }
        return List.copyOf(lines);
    }

    private static String attribute(Attribute<?, ?> a) {
        return a.getName() + ":" + a.getJavaType().getSimpleName() + ":" + a.getPersistentAttributeType();
    }

    private List<String> tasks() {
        return context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                .flatMap(h -> h.getScheduledTasks().stream()).map(ScheduledTask::getTask)
                .map(t -> withoutPackage(t.toString()) + " " + t.getClass().getSimpleName()).sorted().toList();
    }

    private List<String> listeners() {
        return context.getBean(KafkaListenerEndpointRegistry.class).getAllListenerContainers().stream()
                .map(c -> c.getGroupId() + " "
                        + List.of(c.getContainerProperties().getTopics() == null
                                ? new String[0]
                                : c.getContainerProperties().getTopics()))
                .sorted().toList();
    }

    private List<String> filters() {
        List<String> lines = new ArrayList<>();
        context.getBean(FilterChainProxy.class).getFilterChains().forEach(chain -> lines.add(chain.getFilters().stream()
                .map(f -> AopUtils.getTargetClass(f).getSimpleName()).collect(Collectors.joining(" > "))));
        return lines;
    }

    private List<String> configuration() {
        Set<String> lines = new TreeSet<>();
        for (PropertySource<?> source : ((ConfigurableEnvironment) context.getEnvironment()).getPropertySources()) {
            if (source instanceof EnumerablePropertySource<?> enumerable && source.getName().contains("application")) {
                for (String key : enumerable.getPropertyNames()) {
                    if (key.equals("spring.application.pid")) {
                        continue;
                    }
                    Object value = enumerable.getProperty(key);
                    lines.add(
                            withoutPackage(key + "=" + (value instanceof OriginTrackedValue o ? o.getValue() : value)));
                }
            }
        }
        return List.copyOf(lines);
    }

    private static String withoutPackage(String text) {
        return text.replaceAll(OWN_PACKAGE, "").replaceAll("@[0-9a-f]{5,}", "");
    }

    private static void write(String file, List<String> lines) throws IOException {
        Path folder = Files.createDirectories(Path.of(System.getProperty("snapshot")));
        Files.writeString(folder.resolve(file), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }
}
