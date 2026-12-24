package com.nx036.dropshipping.infrastructure.persistence.repository;

import com.nx036.dropshipping.config.PersistenceITBase;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La regla de la línea de ropa de YunExpress TAL COMO LA DEJAN LAS MIGRACIONES, que es la que leen PRE y PRO.
 *
 * <p>Las pruebas unitarias del contrato usan una copia ({@code TestContract}); esta comprueba el dato de
 * verdad. El 13-dic-2026 el almacén interceptó unas botas de piel (640391): el contrato solo admite calzado de
 * tela o de piel sintética, y la migración v186 dejaba entrar el capítulo 64 entero.
 */
@Tag("shipping")
class ClothingLineRuleIT extends PersistenceITBase {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void the_clothing_line_only_admits_textile_or_synthetic_footwear() {
        String chapters = jdbc.queryForObject(
                "SELECT capitulos_admitidos FROM carrier_channel_rule WHERE carrier = 'YUNEXPRESS' AND channel_code = 'FZZXR'",
                String.class);

        assertThat(chapters).isEqualTo("61,62,6401,6402,6404,640520,65");
    }
}
