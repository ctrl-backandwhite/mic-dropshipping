package com.nexaplatform.dropshipping.infrastructure.persistence.repository;

import com.nexaplatform.dropshipping.config.PersistenceITBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La regla de la línea de ropa de YunExpress TAL COMO LA DEJAN LAS MIGRACIONES, que es la que leen PRE y PRO.
 *
 * <p>Las pruebas unitarias del contrato usan una copia ({@code ContratoDePrueba}); esta comprueba el dato de
 * verdad. El 13-dic-2026 el almacén interceptó unas botas de piel (640391): el contrato solo admite calzado de
 * tela o de piel sintética, y la migración v186 dejaba entrar el capítulo 64 entero.
 */
class ReglaDeLaLineaDeRopaIT extends PersistenceITBase {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void la_linea_de_ropa_solo_admite_el_calzado_de_tela_o_sintetico() {
        String capitulos = jdbc.queryForObject(
                "SELECT capitulos_admitidos FROM carrier_channel_rule WHERE carrier = 'YUNEXPRESS' AND channel_code = 'FZZXR'",
                String.class);

        assertThat(capitulos).isEqualTo("61,62,6401,6402,6404,640520,65");
    }
}
