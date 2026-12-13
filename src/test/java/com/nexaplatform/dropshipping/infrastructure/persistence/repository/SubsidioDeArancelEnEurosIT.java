package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.config.PersistenceITBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La v198 pasa el subsidio de arancel de yuanes a euros fijos, con el tope de 5 EUR que decidió el titular.
 *
 * <p>Se ejecuta el UPDATE de la propia migración, leído del fichero, contra tablas TEMPORALES que en esta
 * conexión tapan a {@code product} y {@code currency_rate} (en Postgres la temporal gana a la permanente).
 * Así se prueba la fórmula de verdad con datos de verdad sin sembrar un catálogo entero.
 *
 * <p>Lo que se rompería en producción si fallara: los 37 CNY generales (5,14 EUR al tipo del 13-dic) se
 * quedarían por encima del cargo que cubren, o los subsidios menores se perderían en vez de convertirse.
 */
class SubsidioDeArancelEnEurosIT extends PersistenceITBase {

    private static final String MIGRACION = "db/changelog/schema-v198-subsidio-de-arancel-en-euros.sql";

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void la_columna_nace_en_euros_con_dos_decimales_y_a_cero() {
        Map<String, Object> columna = jdbc
                .queryForMap("SELECT numeric_scale, is_nullable, column_default FROM information_schema.columns "
                        + "WHERE table_name = 'product' AND column_name = 'duty_user_eur'");

        assertThat(columna.get("numeric_scale")).isEqualTo(2);
        assertThat(columna.get("is_nullable")).isEqualTo("NO");
        assertThat(String.valueOf(columna.get("column_default"))).startsWith("0");
    }

    @Test
    void lo_que_pasa_de_5_euros_queda_en_5_y_lo_menor_se_convierte_al_tipo_del_dia() throws IOException {
        String update = updateDeLaMigracion();

        Map<String, BigDecimal> resultado = jdbc.execute((ConnectionCallback<Map<String, BigDecimal>>) con -> {
            try (Statement st = con.createStatement()) {
                st.execute("CREATE TEMP TABLE currency_rate (code varchar(3), rate_vs_usd numeric(18, 8))");
                // Los tipos de PRO del 13-dic-2026: 1 EUR = 7,2044 CNY.
                st.execute("INSERT INTO currency_rate VALUES ('EUR', 0.92704), ('CNY', 6.67875)");
                st.execute("CREATE TEMP TABLE product (external_id text, duty_user_cny numeric(12, 4), "
                        + "duty_user_eur numeric(12, 2) NOT NULL DEFAULT 0)");
                st.execute("INSERT INTO product (external_id, duty_user_cny) VALUES "
                        + "('general', 37), ('errata', 337), ('justo', 36.02), ('menor', 24), ('cero', 0)");
                st.execute(update);
                Map<String, BigDecimal> filas = new LinkedHashMap<>();
                try (ResultSet rs = st.executeQuery("SELECT external_id, duty_user_eur FROM product")) {
                    while (rs.next()) {
                        filas.put(rs.getString(1), rs.getBigDecimal(2));
                    }
                }
                st.execute("DROP TABLE pg_temp.product");
                st.execute("DROP TABLE pg_temp.currency_rate");
                return filas;
            }
        });

        assertThat(resultado.get("general")).isEqualByComparingTo("5.00");
        assertThat(resultado.get("errata")).isEqualByComparingTo("5.00");
        assertThat(resultado.get("justo")).isEqualByComparingTo("5.00");
        // 24 CNY / 7,2044 = 3,331... → 3,33 EUR, provisional hasta que el titular lo ajuste.
        assertThat(resultado.get("menor")).isEqualByComparingTo("3.33");
        assertThat(resultado.get("cero")).isEqualByComparingTo("0");
    }

    /** El UPDATE de la migración, tal cual está en el fichero que corre en PRE y PRO. */
    private static String updateDeLaMigracion() throws IOException {
        String sql = new String(new ClassPathResource(MIGRACION).getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
        int inicio = sql.indexOf("UPDATE product");
        return sql.substring(inicio, sql.indexOf(';', inicio) + 1);
    }
}
