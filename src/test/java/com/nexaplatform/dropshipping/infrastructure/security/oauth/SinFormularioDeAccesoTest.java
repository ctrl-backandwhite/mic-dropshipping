package com.nexaplatform.dropshipping.infrastructure.security.oauth;

import com.nexaplatform.dropshipping.application.service.DeviceSessionService;
import com.nexaplatform.dropshipping.application.service.SesionWebService;
import com.nexaplatform.dropshipping.application.service.TotpService;
import com.nexaplatform.dropshipping.application.usecase.UserUseCase;
import com.nexaplatform.dropshipping.infrastructure.security.GeolocalizacionDelCdn;
import com.nexaplatform.dropshipping.infrastructure.security.jwt.UserTokenService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockPropertySource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** No queda ningún formulario de acceso del servidor: validaba la contraseña sin segundo factor. */
class SinFormularioDeAccesoTest {

    private static AnnotationConfigWebApplicationContext contexto;
    private static MockMvc mvc;

    @Configuration
    @EnableWebSecurity
    static class Dobles {

        @Bean
        ClientRegistrationRepository registros() {
            return new InMemoryClientRegistrationRepository(
                    CommonOAuth2Provider.GOOGLE.getBuilder("google").clientId("id").clientSecret("s").build());
        }

        @Bean
        CorsConfigurationSource corsConfigurationSource() {
            return new UrlBasedCorsConfigurationSource();
        }

        @Bean
        UserUseCase userUseCase() {
            return mock(UserUseCase.class);
        }

        @Bean
        UserTokenService userTokenService() {
            return mock(UserTokenService.class);
        }

        @Bean
        DeviceSessionService deviceSessionService() {
            return mock(DeviceSessionService.class);
        }

        @Bean
        TotpService totpService() {
            return mock(TotpService.class);
        }

        @Bean
        SesionWebService sesionWebService() {
            return mock(SesionWebService.class);
        }

        @Bean
        GeolocalizacionDelCdn cdn() {
            return new GeolocalizacionDelCdn();
        }

        @Bean
        GithubOAuth2UserService github() {
            return mock(GithubOAuth2UserService.class);
        }

        @Bean
        IdTokensDeGoogleConsumidos consumidos() {
            return mock(IdTokensDeGoogleConsumidos.class);
        }
    }

    @BeforeAll
    static void arranca() {
        contexto = new AnnotationConfigWebApplicationContext();
        contexto.setServletContext(new MockServletContext());
        contexto.getEnvironment().getPropertySources()
                .addFirst(new MockPropertySource().withProperty("nexadrop.storefront.base-url", "http://front")
                        .withProperty("nexadrop.mobile.oauth-callback-url", "nx036://auth")
                        .withProperty("spring.security.oauth2.client.registration.google.client-id", "id"));
        contexto.register(Dobles.class, DefaultSecurityConfig.class);
        contexto.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(contexto).apply(springSecurity()).build();
    }

    @AfterAll
    static void cierra() {
        contexto.close();
    }

    @Test
    @DisplayName("lo protegido responde 401, sin redirigir a ninguna página de acceso")
    void sinRedireccion() throws Exception {
        for (String ruta : new String[]{"/swagger-ui.html", "/v3/api-docs", "/actuator/metrics", "/otra"}) {
            var respuesta = mvc.perform(get(ruta).accept(MediaType.TEXT_HTML)).andReturn().getResponse();
            assertThat(respuesta.getStatus()).as(ruta).isEqualTo(401);
            assertThat(respuesta.getRedirectedUrl()).as(ruta).isNull();
        }
    }

    @Test
    @DisplayName("mandar usuario y contraseña a /login ya no valida nada")
    void sinFormulario() throws Exception {
        var respuesta = mvc.perform(post("/login").with(csrf()).param("username", "a@b.c").param("password", "x"))
                .andReturn().getResponse();

        assertThat(respuesta.getRedirectedUrl()).isNull();
    }

    @Test
    @DisplayName("el acceso social sigue saliendo hacia el proveedor")
    void accesoSocial() throws Exception {
        var respuesta = mvc.perform(get("/oauth2/authorization/google")).andReturn().getResponse();

        assertThat(respuesta.getRedirectedUrl()).startsWith("https://accounts.google.com/");
    }

    @Test
    @DisplayName("las sondas de Kubernetes pasan sin sesión y las métricas no")
    void sondasSinSesion() throws Exception {
        // Donde no hay puerto de gestión aparte, un 401 aquí hace que Kubernetes reinicie el pod sin parar.
        for (String sonda : new String[]{"/actuator/health", "/actuator/health/readiness",
                "/actuator/health/liveness"}) {
            assertThat(mvc.perform(get(sonda)).andReturn().getResponse().getStatus()).as(sonda).isEqualTo(404);
        }
        for (String interior : new String[]{"/actuator/prometheus", "/actuator/metrics", "/actuator/health/db"}) {
            assertThat(mvc.perform(get(interior)).andReturn().getResponse().getStatus()).as(interior).isEqualTo(401);
        }
    }
}
