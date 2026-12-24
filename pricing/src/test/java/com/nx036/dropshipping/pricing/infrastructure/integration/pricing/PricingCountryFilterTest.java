package com.nx036.dropshipping.pricing.infrastructure.integration.pricing;

import com.nx036.dropshipping.common.application.service.PricingCountryHolder;
import com.nx036.dropshipping.common.infrastructure.security.CdnGeolocation;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.UserEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.UserRepository;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * De dónde sale el país que decide el precio.
 *
 * <p>Qué se rompe si esto falla, medido el 26-ago-2026 sobre el catálogo real: el mismo producto y el
 * mismo usuario —con ES grabado en su ficha— salía a <b>13,72 EUR</b> con {@code X-Country: ES} y a
 * <b>12,07 EUR</b> con {@code X-Country: US}, sin arancel de 3 EUR y sin IVA del 21 %. La cabecera la
 * pone el navegador y cualquiera podía escribirla desde la consola: un 12 % de descuento a voluntad, más
 * saltarse el derecho de aduana de un pedido que igualmente se enviaba a Zaragoza.
 *
 * <p>La regla que fija esta clase: <b>a un usuario identificado se le cobra por su país de registro</b>,
 * que vive en el servidor. La cabecera solo vale para quien no ha iniciado sesión.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PricingCountryFilterTest {

    @Mock
    UserRepository userRepository;

    /*
     * Instancia REAL y no un doble: sin secreto configurado se comporta como siempre —confía en la
     * geolocalización—, que es justo lo que ejercitan los casos de abajo. Un mock devolvería null y todos
     * ellos pasarían a probar el camino equivocado sin decir nada.
     */
    @Spy
    CdnGeolocation cdn = new CdnGeolocation();

    @InjectMocks
    PricingCountryFilter filter;

    private static final UUID USER_ID = UUID.randomUUID();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        PricingCountryHolder.clear();
    }

    /** Deja al usuario autenticado con el país que tenga grabado en su ficha. */
    private void authenticatedUserWith(String country) {
        authenticatedUserWith(country, "ROLE_USER");
    }

    private void authenticatedUserWith(String country, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(USER_ID.toString(),
                null, AuthorityUtils.createAuthorityList(role)));
        UserEntity u = new UserEntity();
        u.setId(USER_ID);
        u.setCountry(country);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(u));
    }

    /** Corre el filtro y devuelve el país que quedó fijado mientras duraba la petición. */
    private String resolvedCountry(MockHttpServletRequest req) throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        FilterChain chain = (a, b) -> seen.set(PricingCountryHolder.get());
        filter.doFilter(req, new MockHttpServletResponse(), chain);
        return seen.get();
    }

    @Test
    void aSignedInUserIsChargedByTheirRegistrationCountry() throws Exception {
        authenticatedUserWith("ES");
        MockHttpServletRequest req = new MockHttpServletRequest();
        // El navegador dice que está en Estados Unidos. No cuela.
        req.addHeader("X-Country", "US");

        assertThat(resolvedCountry(req)).isEqualTo("ES");
    }

    /** Ni con la cabecera del CDN: la ficha del usuario manda sobre cualquier cosa que llegue por HTTP. */
    @Test
    void notEvenTheCdnHeaderOverridesTheUserCountry() throws Exception {
        authenticatedUserWith("ES");
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("CF-IPCountry", "US");

        assertThat(resolvedCountry(req)).isEqualTo("ES");
    }

    /** Quien no ha iniciado sesión no tiene ficha: ahí la cabecera del CDN es la mejor pista que hay. */
    @Test
    void theGuestGetsTheCountryReportedByTheCdn() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("CF-IPCountry", "FR");

        assertThat(resolvedCountry(req)).isEqualTo("FR");
        verify(userRepository, never()).findById(any());
    }

    /**
     * El CDN gana a lo que diga el navegador: la cabecera de geolocalización la pone la infraestructura y
     * el cliente no la puede falsear; X-Country sí.
     */
    @Test
    void forTheGuestTheCdnBeatsTheBrowserHeader() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-Country", "US");
        req.addHeader("CF-IPCountry", "ES");

        assertThat(resolvedCountry(req)).isEqualTo("ES");
    }

    /** Sin sesión y sin CDN —desarrollo local, o un CDN que no lo rellena— queda la cabecera del cliente. */
    @Test
    void withoutSessionAndCdnTheClientHeaderIsAccepted() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-Country", "PT");

        assertThat(resolvedCountry(req)).isEqualTo("PT");
    }

    /** Un usuario sin país en su ficha no bloquea nada: se sigue con las pistas de la petición. */
    @Test
    void ifTheUserHasNoCountryItFallsBackToTheHeaders() throws Exception {
        authenticatedUserWith(null);
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("CF-IPCountry", "IT");

        assertThat(resolvedCountry(req)).isEqualTo("IT");
    }

    /** Algunos CDN mandan XX o T1 (Tor) cuando no saben el país: eso no es un país. */
    @Test
    void cdnMarkersThatAreNotACountryAreIgnored() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("CF-IPCountry", "XX");
        req.addHeader("X-Vercel-IP-Country", "T1");

        assertThat(resolvedCountry(req)).isNull();
    }

    /** El hilo vuelve al pool limpio: si no, la siguiente petición hereda el país de la anterior. */
    @Test
    void theCountryDoesNotStickToTheThreadAfterwards() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("CF-IPCountry", "DE");

        resolvedCountry(req);

        assertThat(PricingCountryHolder.get()).isNull();
    }

    /** Un token con un subject que no es un UUID no puede tumbar la petición entera. */
    @Test
    void aSubjectThatIsNotAnIdentifierDoesNotBlowUp() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("no-es-un-uuid",
                null, AuthorityUtils.createAuthorityList("ROLE_USER")));
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("CF-IPCountry", "NL");

        assertThat(resolvedCountry(req)).isEqualTo("NL");
    }

    /** Un USER con ficha ES que manda X-Country: CO sigue pagando por ES: el cliente no manda sobre su ficha. */
    @Test
    void aRegularUserDoesNotChangeCountryWithTheHeader() throws Exception {
        authenticatedUserWith("ES", "ROLE_USER");
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-Country", "CO");

        assertThat(resolvedCountry(req)).isEqualTo("ES");
    }

    /** Excepcion del admin (17-dic-2026): ve los precios reales del pais que elige en el selector. */
    @Test
    void theAdminSeesTheChosenCountryEvenIfTheirProfileSaysAnother() throws Exception {
        authenticatedUserWith("ES", "ROLE_ADMIN");
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-Country", "CO");

        assertThat(resolvedCountry(req)).isEqualTo("CO");
    }

    @Test
    void theAdminHeaderIsNormalizedToUppercase() throws Exception {
        authenticatedUserWith("ES", "ROLE_ADMIN");
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-Country", " co ");

        assertThat(resolvedCountry(req)).isEqualTo("CO");
    }

    @Test
    void theInvalidAdminHeaderIsIgnored() throws Exception {
        for (String badOne : new String[]{"c0l", "", "COL", "C", "1A", "C-"}) {
            authenticatedUserWith("ES", "ROLE_ADMIN");
            MockHttpServletRequest req = new MockHttpServletRequest();
            req.addHeader("X-Country", badOne);

            assertThat(resolvedCountry(req)).as("X-Country=" + badOne).isEqualTo("ES");
        }
    }

    /** Un invitado sigue como siempre: CDN primero y luego X-Country. */
    @Test
    void theGuestStillGoesByCdnAndThenHeader() throws Exception {
        MockHttpServletRequest withCdn = new MockHttpServletRequest();
        withCdn.addHeader("X-Country", "CO");
        withCdn.addHeader("CF-IPCountry", "FR");
        assertThat(resolvedCountry(withCdn)).isEqualTo("FR");

        MockHttpServletRequest withoutCdn = new MockHttpServletRequest();
        withoutCdn.addHeader("X-Country", "CO");
        assertThat(resolvedCountry(withoutCdn)).isEqualTo("CO");
    }
}
