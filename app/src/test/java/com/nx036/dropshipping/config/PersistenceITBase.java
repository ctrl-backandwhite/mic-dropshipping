package com.nx036.dropshipping.config;

import com.nx036.dropshipping.catalog.application.service.AppHiddenCategories;
import com.nx036.dropshipping.common.config.AuditingConfig;
import com.nx036.dropshipping.common.infrastructure.security.crypto.TokenCryptoService;
import com.nx036.dropshipping.testsupport.TestContainersConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * Base de los tests de integración de PERSISTENCIA (Fase 3): slice {@link DataJpaTest} sobre un
 * Postgres real (Testcontainers), con el esquema creado por Liquibase ({@code replace = NONE} evita
 * el datasource embebido). Valida el JPQL/{@code @Query}/{@code @Modifying} contra el motor real,
 * que es donde fallan en silencio frente a H2.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
/*-
 * TokenCryptoService entra a mano porque @DataJpaTest no carga servicios, y Hibernate lo necesita para
 * construir EncryptedAtRestConverter (datos de cobro de afiliados cifrados). Sin él no arranca NINGUNA
 * prueba de repositorio: falla la creación del entityManagerFactory.
 */
@Import({TestContainersConfiguration.class, AuditingConfig.class, TokenCryptoService.class, AppHiddenCategories.class})
public abstract class PersistenceITBase {
}
