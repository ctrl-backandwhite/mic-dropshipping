package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.PersistenceITBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lo que se cobra por línea de declaración en la Unión Europea es lo que el transportista nos precobra.
 *
 * <p>Por qué existe esta prueba. El importe es DATO ({@code country_customs_rule.per_article_fee_amount}),
 * no código, así que ninguna prueba de la mecánica —por partida, por bulto, umbral de 150 EUR— se entera si
 * el dato se queda viejo. Se quedó: desde el 1-nov-2026 los dos transportistas precobran <b>5 EUR</b> por
 * partida declarada (3 del derecho fijo del Reglamento (UE) 2026/382 más 2 de la tasa de gestión de
 * paquetes) y el checkout siguió cobrando 3 durante dos semanas. Los 2 EUR de diferencia salían del margen
 * en cada línea de cada bulto, sin dar error en ningún sitio.
 *
 * <p>{@code PersistenceITBase} y no {@code BaseIntegration}, por el mismo motivo que
 * {@link DestinationTaxCoverageIT}: aquí se comprueba el estado que deja Liquibase, que es el que se
 * despliega.
 */
@Tag("customs")
@Tag("shipping")
class EuPerLineFeeIT extends PersistenceITBase {

    /** Los 27 Estados miembros: lista LEGAL. */
    private static final List<String> EUROPEAN_UNION = List.of("AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI",
            "FR", "DE", "GR", "HU", "IE", "IT", "LV", "LT", "LU", "MT", "NL", "PL", "PT", "RO", "SK", "SI", "ES", "SE");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("los 27 de la Unión cobran 5 EUR por línea de declaración")
    void theTwentySevenChargeFiveEuros() {
        List<String> withFiveEuros = jdbcTemplate.queryForList("SELECT country_code FROM country_customs_rule"
                + " WHERE per_article_fee_amount = 5.00 AND per_article_fee_currency = 'EUR'", String.class);

        assertThat(withFiveEuros).containsExactlyInAnyOrderElementsOf(EUROPEAN_UNION);
    }

    @Test
    @DisplayName("fuera de la Unión no se cobra nada por línea")
    void outsideTheUnionNothingIsChargedPerLine() {
        // El cargo es de la aduana de la Unión. Un país de fuera con importe aquí cobraría a un comprador
        // de Chile o del Reino Unido un derecho que su aduana no conoce.
        BigDecimal outside = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(per_article_fee_amount), 0) FROM country_customs_rule"
                        + " WHERE country_code NOT IN ('AT','BE','BG','HR','CY','CZ','DK','EE','FI','FR','DE','GR',"
                        + "'HU','IE','IT','LV','LT','LU','MT','NL','PL','PT','RO','SK','SI','ES','SE')",
                BigDecimal.class);

        assertThat(outside).isEqualByComparingTo(BigDecimal.ZERO);
    }
}
