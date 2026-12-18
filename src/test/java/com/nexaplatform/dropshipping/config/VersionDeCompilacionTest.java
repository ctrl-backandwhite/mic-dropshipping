package com.nexaplatform.dropshipping.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.info.BuildInfoContributor;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.info.BuildProperties;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code /actuator/info} devuelve {@code build.version} porque el plugin de Spring Boot genera
 * {@code META-INF/build-info.properties} (goal {@code build-info}). Si alguien lo quita del pom, esta
 * prueba falla en vez de enterarse uno en PRE al preguntar qué versión corre.
 */
class VersionDeCompilacionTest {

    @Test
    void laCompilacionPublicaSuVersionEnInfo() throws IOException {
        Properties props = new Properties();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/build-info.properties")) {
            assertThat(in).as("build-info.properties generado por spring-boot:build-info").isNotNull();
            props.load(in);
        }
        // Spring Boot guarda las claves con el prefijo «build.» y BuildProperties espera verlas sin él.
        Properties sinPrefijo = new Properties();
        props.forEach((k, v) -> sinPrefijo.put(k.toString().replaceFirst("^build\\.", ""), v));
        BuildProperties build = new BuildProperties(sinPrefijo);
        assertThat(build.getVersion()).matches("\\d+\\.\\d+\\.\\d+(-[\\w.]+)?");

        Info.Builder info = new Info.Builder();
        new BuildInfoContributor(build).contribute(info);
        @SuppressWarnings("unchecked")
        Map<String, Object> bloque = (Map<String, Object>) info.build().getDetails().get("build");
        assertThat(bloque).containsEntry("version", build.getVersion());
    }
}
