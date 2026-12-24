package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.application.service.EuComplianceService.ResponsiblePersonView;
import com.nx036.dropshipping.catalog.domain.enums.EuOperatorRole;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.EuResponsiblePersonEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategorySafetyWarningRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.EuResponsiblePersonRepository;
import com.nx036.dropshipping.common.infrastructure.cache.CacheNames;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Lecturas cacheadas del bloque de cumplimiento de la UE.
 *
 * <p>Vive en un bean aparte de {@link EuComplianceService} A PROPÓSITO: {@code @Cacheable} funciona por
 * proxy, y una llamada entre métodos del mismo bean no pasa por él. Si estos métodos estuvieran junto a los
 * que los consumen, el caché quedaría anulado sin que nada fallara —cada ficha volvería a la base de
 * datos— y solo se notaría en la latencia. Es el mismo fallo silencioso que ya se corrigió al limpiar Sonar.
 */
@Component
@RequiredArgsConstructor
public class EuComplianceLookup {

    /** La tabla es de fila única: el operador económico es uno para todo el mercado. */
    static final short SINGLE_ROW = 1;

    private final EuResponsiblePersonRepository responsibleRepository;
    private final CategorySafetyWarningRepository warningRepository;

    /**
     * Operador económico configurado, con la etiqueta de su figura ya traducida.
     *
     * <p>Vacío si la fila no existe: es un estado real —entorno recién levantado— y la ficha del comprador
     * tiene que pintarse igualmente; quien avisa es el panel de admin, no un error en el escaparate.
     */
    // Spring DESENVUELVE el Optional antes de guardarlo, así que un Optional.empty() llega al caché como
    // null — y el gestor se configura con allowNullValues(false), de modo que la petición entera revienta.
    // No es un caso raro: es el estado normal de un entorno recién levantado, y tumbaba la ficha de
    // CUALQUIER producto. Con `unless` el vacío no se cachea; lo que se repite es un findById por clave
    // primaria. Va SIN `sync = true` porque Spring no admite las dos cosas a la vez.
    //
    // La condición es `#result == null` y NO `#result.isEmpty()`: dentro de `unless`, Spring ya ha
    // desenvuelto el Optional, así que `#result` es el propio ResponsiblePersonView (o null si estaba
    // vacío). Llamar ahí a isEmpty() lanza SpelEvaluationException y convierte la lectura en un 500.
    @Cacheable(cacheNames = CacheNames.CACHE_EU_RESPONSIBLE, key = "#lang", unless = "#result == null")
    @Transactional(readOnly = true)
    public Optional<ResponsiblePersonView> responsible(String lang) {
        return responsibleRepository.findById(SINGLE_ROW).map(e -> toView(e, lang));
    }

    /** Advertencias de seguridad que alcanzan a una categoría, heredadas de toda su cadena de ancestros. */
    @Cacheable(cacheNames = CacheNames.CACHE_EU_WARNINGS, key = "#categoryId + ':' + #lang", sync = true)
    @Transactional(readOnly = true)
    public List<String> safetyWarnings(UUID categoryId, String lang) {
        if (categoryId == null) {
            return List.of();
        }
        return warningRepository.textsForCategory(categoryId, lang);
    }

    /** Convierte la entidad a la vista pública, resolviendo la figura del art. 4.2 y si está completa. */
    static ResponsiblePersonView toView(EuResponsiblePersonEntity e, String lang) {
        EuOperatorRole role = EuOperatorRole.from(e.getRole());
        // El art. 16.3 exige dirección postal Y correo electrónico. Sin código postal la dirección no
        // permite contactar, así que cuenta como incompleta aunque el resto esté relleno.
        boolean complete = padding(e.getName()) && padding(e.getAddressLine()) && padding(e.getPostalCode())
                && padding(e.getCity()) && padding(e.getCountry()) && padding(e.getEmail());
        return new ResponsiblePersonView(e.getName(), e.getAddressLine(), e.getPostalCode(), e.getCity(), e.getRegion(),
                e.getCountry(), e.getEmail(), e.getPhone(), role.name(), role.label(lang), e.isEnabled(), complete);
    }

    static boolean padding(String s) {
        return s != null && !s.isBlank();
    }
}
