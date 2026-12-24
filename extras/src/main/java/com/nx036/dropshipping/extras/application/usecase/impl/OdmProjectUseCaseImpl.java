package com.nx036.dropshipping.extras.application.usecase.impl;

import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.extras.application.usecase.OdmProjectUseCase;
import com.nx036.dropshipping.extras.domain.enums.ExtrasErrorCode;
import com.nx036.dropshipping.extras.domain.model.OdmProject;
import com.nx036.dropshipping.extras.domain.repository.OdmProjectRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * ODM/OEM use case (DROP-7). Operates on the {@link OdmProject} model and
 * delegates persistence to the domain port. Holds the logic that used to live in
 * {@code PlatformExtrasService}: deriving the SLA from the project kind on intake,
 * the owner-scoped and admin listings and the status transition.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OdmProjectUseCaseImpl implements OdmProjectUseCase {

    private final OdmProjectRepository odmProjectRepository;

    @Override
    @Transactional
    public OdmProject create(UUID userId, OdmProject model) {
        int sla = switch (model.getKind()) {
            case "ODM_PAID" -> 7;
            case "OEM" -> 30;
            case "CUSTOM_PACKAGING" -> 14;
            default -> 21; // ODM_FREE
        };
        model.setUserId(userId);
        model.setSlaDays(sla);
        model.setStatus("INTAKE");
        OdmProject saved = odmProjectRepository.save(model);
        log.info("::> [ODM] Project created id={}", saved.getId());
        return saved;
    }

    @Override
    @Transactional(readOnly = true)
    public List<OdmProject> myProjects(UUID userId) {
        return odmProjectRepository.findByUserId(userId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<OdmProject> adminList(String status) {
        return (status == null || status.isBlank())
                ? odmProjectRepository.findAll()
                : odmProjectRepository.findByStatus(status);
    }

    @Override
    @Transactional
    public OdmProject setStatus(UUID id, String status) {
        OdmProject existing = odmProjectRepository.getById(id);
        if (Objects.isNull(existing)) {
            throw new NotFoundException(ExtrasErrorCode.ODM_PROJECT_NOT_FOUND);
        }
        if (status != null) {
            existing.setStatus(status);
        }
        OdmProject saved = odmProjectRepository.update(existing);
        log.info("::> [ODM] Project status updated id={}", id);
        return saved;
    }

    @Override
    @Transactional(readOnly = true)
    public OdmProject getById(UUID userId, UUID id) {
        return requireOwned(userId, id);
    }

    /**
     * Proyecto del usuario o 404, sin anotación transaccional: lo usan las escrituras de esta misma
     * clase. Llamando a {@link #getById(UUID, UUID)} con {@code this} la autoinvocación no pasa por el
     * proxy y su {@code @Transactional} nunca llegaba a aplicarse; la transacción la abre el método
     * público de entrada.
     */
    private OdmProject requireOwned(UUID userId, UUID id) {
        OdmProject p = odmProjectRepository.getById(id);
        if (Objects.isNull(p) || !userId.equals(p.getUserId())) {
            throw new NotFoundException(ExtrasErrorCode.ODM_PROJECT_NOT_FOUND);
        }
        return p;
    }

    @Override
    @Transactional
    public OdmProject update(UUID userId, UUID id, OdmProject changes) {
        OdmProject p = requireOwned(userId, id);
        if (changes.getTitle() != null && !changes.getTitle().isBlank()) {
            p.setTitle(changes.getTitle());
        }
        if (changes.getBrief() != null) {
            p.setBrief(changes.getBrief());
        }
        if (changes.getBudgetUsdCents() != null) {
            p.setBudgetUsdCents(changes.getBudgetUsdCents());
        }
        return odmProjectRepository.update(p);
    }

    @Override
    @Transactional
    public void delete(UUID userId, UUID id) {
        requireOwned(userId, id);
        odmProjectRepository.delete(id);
        log.info("::> [ODM] Project deleted id={}", id);
    }
}
