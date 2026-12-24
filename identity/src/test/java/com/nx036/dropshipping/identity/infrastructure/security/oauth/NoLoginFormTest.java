package com.nx036.dropshipping.identity.infrastructure.security.oauth;

import com.nx036.dropshipping.common.infrastructure.security.CdnGeolocation;
import com.nx036.dropshipping.identity.application.service.DeviceSessionService;
import com.nx036.dropshipping.identity.application.service.TotpService;
import com.nx036.dropshipping.identity.application.service.WebSessionService;
import com.nx036.dropshipping.identity.application.usecase.UserUseCase;
import com.nx036.dropshipping.identity.infrastructure.security.jwt.UserTokenService;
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
class NoLoginFormTest {

    private static AnnotationConfigWebApplicationContext context;
    private static MockMvc mvc;

    @Configuration
    @EnableWebSecurity
    static class Doubles {

        @Bean
        ClientRegistrationRepository registrations() {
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
        WebSessionService webSessionService() {
            return mock(WebSessionService.class);
        }

        @Bean
        CdnGeolocation cdn() {
            return new CdnGeolocation();
        }

        @Bean
        GithubOAuth2UserService github() {
            return mock(GithubOAuth2UserService.class);
        }

        @Bean
        ConsumedGoogleIdTokens consumidos() {
            return mock(ConsumedGoogleIdTokens.class);
        }
    }

    @BeforeAll
    static void starts() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.getEnvironment().getPropertySources()
                .addFirst(new MockPropertySource().withProperty("nexadrop.storefront.base-url", "http://front")
                        .withProperty("nexadrop.mobile.oauth-callback-url", "nx036://auth")
                        .withProperty("spring.security.oauth2.client.registration.google.client-id", "id"));
        context.register(Doubles.class, DefaultSecurityConfig.class);
        context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @AfterAll
    static void cierra() {
        context.close();
    }

    @Test
    @DisplayName("lo protegido responde 401, sin redirigir a ninguna página de acceso")
    void withoutRedirect() throws Exception {
        for (String path : new String[]{"/swagger-ui.html", "/v3/api-docs", "/actuator/metrics", "/otra"}) {
            var reply = mvc.perform(get(path).accept(MediaType.TEXT_HTML)).andReturn().getResponse();
            assertThat(reply.getStatus()).as(path).isEqualTo(401);
            assertThat(reply.getRedirectedUrl()).as(path).isNull();
        }
    }

    @Test
    @DisplayName("mandar usuario y contraseña a /login ya no valida nada")
    void withoutForm() throws Exception {
        var reply = mvc.perform(post("/login").with(csrf()).param("username", "a@b.c").param("password", "x"))
                .andReturn().getResponse();

        assertThat(reply.getRedirectedUrl()).isNull();
    }

    @Test
    @DisplayName("el acceso social sigue saliendo hacia el proveedor")
    void socialAccess() throws Exception {
        var reply = mvc.perform(get("/oauth2/authorization/google")).andReturn().getResponse();

        assertThat(reply.getRedirectedUrl()).startsWith("https://accounts.google.com/");
    }

    @Test
    @DisplayName("las sondas de Kubernetes pasan sin sesión y las métricas no")
    void probesWithoutSession() throws Exception {
        // Donde no hay puerto de gestión aparte, un 401 aquí hace que Kubernetes reinicie el pod sin parar.
        for (String probe : new String[]{"/actuator/health", "/actuator/health/readiness",
                "/actuator/health/liveness"}) {
            assertThat(mvc.perform(get(probe)).andReturn().getResponse().getStatus()).as(probe).isEqualTo(404);
        }
        for (String interior : new String[]{"/actuator/prometheus", "/actuator/metrics", "/actuator/health/db"}) {
            assertThat(mvc.perform(get(interior)).andReturn().getResponse().getStatus()).as(interior).isEqualTo(401);
        }
    }
}
