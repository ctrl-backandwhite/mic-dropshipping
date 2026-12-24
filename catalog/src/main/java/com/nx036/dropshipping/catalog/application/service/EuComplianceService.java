package com.nx036.dropshipping.catalog.application.service;

import com.nx036.dropshipping.catalog.domain.enums.EuOperatorRole;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategorySafetyWarningEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.CategorySafetyWarningTranslationEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.EuResponsiblePersonEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategorySafetyWarningRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.EuResponsiblePersonRepository;
import com.nx036.dropshipping.common.infrastructure.cache.CacheNames;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Cumplimiento del Reglamento (UE) 2023/988 de seguridad general de los productos (aplicable desde el
 * 13-dic-2024) y del Reglamento (UE) 2019/1020 al que remite.
 *
 * <p>Resuelve las tres piezas que la norma obliga a publicar:
 * <ul>
 *   <li><b>Operador económico en la Unión</b> (art. 16.1 y 16.3): nombre, dirección postal y correo
 *       electrónico. Sin él el producto no puede introducirse en el mercado.</li>
 *   <li><b>Fabricante</b> (art. 19.a): nombre, dirección y correo, en la propia oferta en línea.</li>
 *   <li><b>Advertencias de seguridad</b> (art. 19.d), heredadas por la jerarquía de categorías.</li>
 * </ul>
 *
 * <p>El ámbito del 2023/988 es todo producto de consumo salvo medicamentos, alimentos, piensos y seres vivos
 * (art. 2.2): alcanza al catálogo entero, no solo a los eléctricos, las gafas de sol y los relojes que
 * además caen bajo la lista cerrada del art. 4.5 del 2019/1020.
 *
 * <p>Las lecturas cacheadas están en {@link EuComplianceLookup} para que el proxy de caché actúe de verdad.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EuComplianceService {

    private final EuResponsiblePersonRepository responsibleRepository;
    private final CategorySafetyWarningRepository warningRepository;
    private final EuComplianceLookup lookup;

    /**
     * Operador económico tal y como se publica de cara al comprador.
     *
     * @param complete false cuando falta algún dato obligatorio del art. 16.3 (dirección postal completa o
     *                 correo electrónico). Se expone para que el panel de admin pueda avisar; el escaparate
     *                 solo recibe el bloque cuando además está habilitado.
     */
    public record ResponsiblePersonView(String name, String addressLine, String postalCode, String city, String region,
            String country, String email, String phone, String role, String roleLabel, boolean enabled,
            boolean complete) {

        /** Dirección en una línea, tal y como se imprime en la factura y en la ficha. */
        public String formattedAddress() {
            StringBuilder sb = new StringBuilder(addressLine == null ? "" : addressLine);
            boolean withPostalCode = postalCode != null && !postalCode.isBlank();
            if (withPostalCode) {
                sb.append(", ").append(postalCode);
            }
            if (city != null && !city.isBlank()) {
                sb.append(withPostalCode ? " " : ", ").append(city);
            }
            if (country != null && !country.isBlank()) {
                sb.append(" (").append(country).append(')');
            }
            return sb.toString();
        }
    }

    /** Bloque de cumplimiento que viaja con la ficha de producto. */
    public record ProductComplianceView(String manufacturerName, String manufacturerAddress, String manufacturerEmail,
            boolean manufacturerComplete, List<String> safetyWarnings, ResponsiblePersonView responsiblePerson) {

        /**
         * El mismo bloque con el fabricante puesto si faltaba. El art. 19 del Reglamento 2023/988 obliga a nombrarlo
         * en la oferta: es lo único que se publica de la fábrica, y por eso no puede perderse con la marca.
         */
        public ProductComplianceView withManufacturer(String name) {
            return EuComplianceLookup.padding(manufacturerName)
                    ? this
                    : new ProductComplianceView(name, manufacturerAddress, manufacturerEmail, manufacturerComplete,
                            safetyWarnings, responsiblePerson);
        }
    }

    /** Operador económico configurado, esté o no publicable. Lo usa el panel de admin. */
    public Optional<ResponsiblePersonView> responsible(String lang) {
        return lookup.responsible(normalizeLanguage(lang));
    }

    /**
     * Igual que {@link #responsible(String)} pero solo cuando puede publicarse: habilitado y con los datos
     * del art. 16.3 completos. Publicar una dirección a medias no cumple la obligación, así que en ese caso
     * es mejor no pintar el bloque y que el aviso del panel lo delate.
     */
    public Optional<ResponsiblePersonView> publishedResponsible(String lang) {
        return responsible(lang).filter(ResponsiblePersonView::enabled).filter(ResponsiblePersonView::complete);
    }

    /** Advertencias de seguridad que alcanzan a una categoría, heredadas de sus ancestros. */
    public List<String> safetyWarnings(UUID categoryId, String lang) {
        return lookup.safetyWarnings(categoryId, normalizeLanguage(lang));
    }

    /** Bloque completo para la ficha: fabricante del producto + advertencias + operador económico. */
    public ProductComplianceView forProduct(UUID categoryId, String manufacturerName, String manufacturerAddress,
            String manufacturerEmail, String lang) {
        boolean complete = EuComplianceLookup.padding(manufacturerName)
                && EuComplianceLookup.padding(manufacturerAddress) && EuComplianceLookup.padding(manufacturerEmail);
        return new ProductComplianceView(manufacturerName, manufacturerAddress, manufacturerEmail, complete,
                safetyWarnings(categoryId, lang), publishedResponsible(lang).orElse(null));
    }

    /**
     * Guarda el operador económico. Vacía el caché porque el dato se lee en cada ficha y en cada factura: si
     * no, un cambio de dirección tardaría hasta cinco minutos en verse, que es justo el fallo que ya costó
     * depurar con el margen en tiempo real.
     */
    @Caching(evict = {@CacheEvict(cacheNames = CacheNames.CACHE_EU_RESPONSIBLE, allEntries = true),
            @CacheEvict(cacheNames = CacheNames.CACHE_EU_WARNINGS, allEntries = true)})
    @Transactional
    public ResponsiblePersonView updateResponsible(ResponsiblePersonView data, String actor, String lang) {
        EuResponsiblePersonEntity e = responsibleRepository.findById(EuComplianceLookup.SINGLE_ROW)
                .orElseGet(EuResponsiblePersonEntity::new);
        e.setId(EuComplianceLookup.SINGLE_ROW);
        e.setEnabled(data.enabled());
        e.setName(trim(data.name()));
        e.setAddressLine(trim(data.addressLine()));
        e.setPostalCode(trimNullable(data.postalCode()));
        e.setCity(trim(data.city()));
        e.setRegion(trimNullable(data.region()));
        e.setCountry(data.country() == null ? null : data.country().trim().toUpperCase());
        e.setEmail(data.email() == null ? null : data.email().trim().toLowerCase());
        e.setPhone(trimNullable(data.phone()));
        e.setRole(EuOperatorRole.from(data.role()).name());
        e.setUpdatedAt(Instant.now());
        e.setUpdatedBy(actor);
        EuResponsiblePersonEntity stored = responsibleRepository.save(e);
        log.info("Operador económico de la UE actualizado por {} ({} · {})", actor, stored.getName(),
                stored.getCountry());
        return EuComplianceLookup.toView(stored, normalizeLanguage(lang));
    }

    /** Vacía el caché de cumplimiento. Lo usan las pantallas de advertencias tras crear, editar o borrar. */
    @Caching(evict = {@CacheEvict(cacheNames = CacheNames.CACHE_EU_RESPONSIBLE, allEntries = true),
            @CacheEvict(cacheNames = CacheNames.CACHE_EU_WARNINGS, allEntries = true)})
    public void invalidateCache() {
        // El vaciado lo hace la anotación; el método existe para poder pedirlo desde otros servicios.
    }

    /** Una advertencia declarada en una categoría, con sus textos por idioma. */
    public record SafetyWarningView(UUID id, UUID categoryId, String code, int position, boolean active,
            Map<String, String> texts) {
    }

    /** Advertencias declaradas DIRECTAMENTE en una categoría (sin heredar), para el panel. */
    @Transactional(readOnly = true)
    public List<SafetyWarningView> warningsOfCategory(UUID categoryId) {
        return warningRepository.findByCategoryIdOrderByPositionAsc(categoryId).stream()
                .map(EuComplianceService::toWarningView).toList();
    }

    /**
     * Crea o actualiza una advertencia identificada por (categoría, código).
     *
     * <p>Es un upsert por código y no por id porque así la misma llamada sirve para sembrar y para corregir:
     * el panel no necesita saber si la advertencia ya existía. Los textos que no se manden se conservan, de
     * modo que traducir un idioma no borra los demás.
     */
    @Caching(evict = {@CacheEvict(cacheNames = CacheNames.CACHE_EU_RESPONSIBLE, allEntries = true),
            @CacheEvict(cacheNames = CacheNames.CACHE_EU_WARNINGS, allEntries = true)})
    @Transactional
    public SafetyWarningView upsertWarning(UUID categoryId, String code, Integer position, Boolean active,
            Map<String, String> texts, String actor) {
        String codeText = code == null ? "" : code.trim().toUpperCase();
        Instant now = Instant.now();
        CategorySafetyWarningEntity w = warningRepository.findByCategoryIdOrderByPositionAsc(categoryId).stream()
                .filter(x -> codeText.equalsIgnoreCase(x.getCode())).findFirst().orElseGet(() -> {
                    CategorySafetyWarningEntity newOne = new CategorySafetyWarningEntity();
                    newOne.setId(UUID.randomUUID());
                    newOne.setCategoryId(categoryId);
                    newOne.setCode(codeText);
                    newOne.setCreatedAt(now);
                    newOne.setCreatedBy(actor);
                    return newOne;
                });
        if (position != null) {
            w.setPosition(position);
        }
        w.setActive(active == null || active);
        w.setUpdatedAt(now);
        w.setUpdatedBy(actor);
        if (texts != null) {
            applyTexts(w, texts, now);
        }
        return toWarningView(warningRepository.save(w));
    }

    /** Borra una advertencia y sus traducciones. */
    @Caching(evict = {@CacheEvict(cacheNames = CacheNames.CACHE_EU_RESPONSIBLE, allEntries = true),
            @CacheEvict(cacheNames = CacheNames.CACHE_EU_WARNINGS, allEntries = true)})
    @Transactional
    public void deleteWarning(UUID warningId) {
        warningRepository.deleteById(warningId);
    }

    /** Sustituye o añade los textos de los idiomas mandados, dejando intactos los que no vienen. */
    private static void applyTexts(CategorySafetyWarningEntity w, Map<String, String> texts, Instant now) {
        texts.forEach((language, text) -> {
            if (language == null || language.isBlank() || text == null || text.isBlank()) {
                return;
            }
            String lang = language.trim().toLowerCase();
            CategorySafetyWarningTranslationEntity t = w.getTranslations().stream()
                    .filter(x -> lang.equalsIgnoreCase(x.getLanguage())).findFirst().orElseGet(() -> {
                        CategorySafetyWarningTranslationEntity newOne = new CategorySafetyWarningTranslationEntity();
                        newOne.setId(UUID.randomUUID());
                        newOne.setWarningId(w.getId());
                        newOne.setLanguage(lang);
                        newOne.setCreatedAt(now);
                        w.getTranslations().add(newOne);
                        return newOne;
                    });
            t.setText(text.trim());
            t.setUpdatedAt(now);
        });
    }

    private static SafetyWarningView toWarningView(CategorySafetyWarningEntity w) {
        Map<String, String> texts = new LinkedHashMap<>();
        w.getTranslations().forEach(t -> texts.put(t.getLanguage(), t.getText()));
        return new SafetyWarningView(w.getId(), w.getCategoryId(), w.getCode(), w.getPosition(), w.isActive(), texts);
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }

    private static String trimNullable(String s) {
        String t = trim(s);
        return t == null || t.isEmpty() ? null : t;
    }

    private static String normalizeLanguage(String lang) {
        return lang == null || lang.isBlank() ? "es" : lang.trim().toLowerCase();
    }
}
