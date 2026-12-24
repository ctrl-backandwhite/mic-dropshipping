package com.nx036.dropshipping.customs.api.controller;

import com.nx036.dropshipping.common.api.exception.ArgumentException;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.customs.api.AdminDeclarationGroupApi;
import com.nx036.dropshipping.customs.api.dto.in.AdminDeclarationGroupUpdateDtoIn;
import com.nx036.dropshipping.customs.api.dto.out.AdminDeclarationGroupDtoOut;
import com.nx036.dropshipping.customs.application.service.CustomsDeclarationGroupSync;
import com.nx036.dropshipping.customs.domain.enums.CustomsErrorCode;
import com.nx036.dropshipping.customs.infrastructure.persistence.entity.CustomsDeclarationGroupEntity;
import com.nx036.dropshipping.customs.infrastructure.persistence.repository.CustomsDeclarationGroupRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * El panel donde se firman las descripciones con las que se declara ante 27 aduanas.
 *
 * <p>Aprobar aquí no es marcar una casilla: es decidir que todos los productos de una terna viajarán con
 * el mismo texto y que la aduana los contará como <b>una sola línea</b> de 3 EUR en vez de una por
 * producto. De ahí las tres reglas que implementa este controlador:
 *
 * <ol>
 *   <li><b>Queda constancia de quién firma.</b> Cuando una aduana discrepe del texto habrá a quién
 *       preguntar.</li>
 *   <li><b>Editar el texto desaprueba el grupo.</b> Cambiar la descripción es cambiar lo que se declara,
 *       así que vuelve a necesitar firma. Mientras tanto, cada producto es su propia línea: se cobra de
 *       más, nunca de menos.</li>
 *   <li><b>No se firma un texto en blanco.</b> Un {@code EName} vacío no es una descripción; el
 *       transportista rechazaría la guía y, si la aceptara, se estaría declarando «nada» para toda una
 *       terna del catálogo.</li>
 * </ol>
 *
 * <p>Retirar la aprobación es el freno de mano: devuelve esa terna al comportamiento de siempre sin
 * borrar el texto y sin tocar los pedidos ya emitidos, que cuentan por su snapshot.
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/declaration-groups")
@RequiredArgsConstructor
public class AdminDeclarationGroupController implements AdminDeclarationGroupApi {

    private final CustomsDeclarationGroupRepository groupRepository;
    private final CustomsDeclarationGroupSync sync;

    @Override
    public ResponseEntity<List<AdminDeclarationGroupDtoOut>> list() {
        return ResponseEntity.ok(groupRepository.findAllByOrderByProductCountDesc().stream()
                .map(AdminDeclarationGroupController::vista).toList());
    }

    @Override
    public ResponseEntity<AdminDeclarationGroupDtoOut> update(UUID id, AdminDeclarationGroupUpdateDtoIn body) {
        CustomsDeclarationGroupEntity group = search(id);
        group.setEname(body.ename().trim());
        group.setCname(body.cname() == null ? "" : body.cname().trim());
        // Cambiar el texto es cambiar lo que se declara: la firma anterior ya no ampara esto.
        group.setApprovedAt(null);
        group.setApprovedBy(null);
        group.setUpdatedAt(Instant.now());
        return ResponseEntity.ok(vista(groupRepository.save(group)));
    }

    @Override
    public ResponseEntity<AdminDeclarationGroupDtoOut> approve(UUID id, Authentication auth) {
        CustomsDeclarationGroupEntity group = search(id);
        if (group.getEname() == null || group.getEname().isBlank()) {
            throw new ArgumentException(CustomsErrorCode.DECLARATION_GROUP_WITHOUT_ENGLISH);
        }
        // Firmar un grupo cuya descripción sigue siendo el relleno de su partida —«Goods of HS heading
        // 611212»— SÍ se permite: es lo que se hace en producción, y quien firma es quien responde de
        // lo que se declara. La vista lo marca como «sin redactar» para que se vea lo que se está
        // firmando, pero no lo impide: el freno estaría decidiendo por quien tiene la responsabilidad.
        group.setApprovedAt(Instant.now());
        group.setApprovedBy(auth != null ? auth.getName() : "admin");
        group.setUpdatedAt(Instant.now());
        log.info("Grupo de declaración {} ({}) aprobado por {}", group.getHs6(), id, group.getApprovedBy());
        return ResponseEntity.ok(vista(groupRepository.save(group)));
    }

    @Override
    public ResponseEntity<AdminDeclarationGroupDtoOut> unapprove(UUID id) {
        CustomsDeclarationGroupEntity group = search(id);
        group.setApprovedAt(null);
        group.setApprovedBy(null);
        group.setUpdatedAt(Instant.now());
        log.info("Grupo de declaración {} ({}) sin aprobación: vuelve a una línea por producto", group.getHs6(), id);
        return ResponseEntity.ok(vista(groupRepository.save(group)));
    }

    @Override
    public ResponseEntity<Map<String, Integer>> sync() {
        return ResponseEntity.ok(Map.of("created", this.sync.sync()));
    }

    private CustomsDeclarationGroupEntity search(UUID id) {
        return groupRepository.findById(id)
                .orElseThrow(() -> new NotFoundException(CustomsErrorCode.DECLARATION_GROUP_NOT_FOUND));
    }

    private static AdminDeclarationGroupDtoOut vista(CustomsDeclarationGroupEntity g) {
        return new AdminDeclarationGroupDtoOut(g.getId(), g.getHs6(), g.getMaterial(), g.getUsageCode(), g.getEname(),
                g.getCname(), g.getProductCount(), g.getApprovedAt() != null, g.getApprovedAt(), g.getApprovedBy(),
                CustomsDeclarationGroupSync.isUnwrittenPlaceholder(g));
    }
}
