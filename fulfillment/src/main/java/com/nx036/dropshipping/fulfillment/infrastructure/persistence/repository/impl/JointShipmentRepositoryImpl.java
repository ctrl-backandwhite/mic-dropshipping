package com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.fulfillment.domain.enums.JointShipmentStatus;
import com.nx036.dropshipping.fulfillment.domain.enums.SupplierPurchaseStatus;
import com.nx036.dropshipping.fulfillment.domain.model.JointShipment;
import com.nx036.dropshipping.fulfillment.domain.repository.JointShipmentRepository;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.JointShipmentEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.JointShipmentOrderEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.entity.SupplierPurchaseEntity;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.JointShipmentJpaRepository;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.JointShipmentOrderJpaRepository;
import com.nx036.dropshipping.fulfillment.infrastructure.persistence.repository.SupplierPurchaseRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Las uniones de pedidos sobre las tablas {@code joint_shipment} y {@code joint_shipment_order}. */
@Component
@RequiredArgsConstructor
public class JointShipmentRepositoryImpl implements JointShipmentRepository {

    private final JointShipmentJpaRepository joints;
    private final JointShipmentOrderJpaRepository members;
    private final SupplierPurchaseRepository purchases;
    private final EntityManager entityManager;

    @Override
    public JointShipment create(JointShipment joint) {
        Instant now = Instant.now();
        JointShipmentEntity saved = joints.saveAndFlush(JointShipmentEntity.builder().hostOrderId(joint.hostOrderId())
                .status(joint.status()).channelCode(joint.channelCode()).deadlineAt(joint.deadlineAt())
                .weightGrams(joint.weightGrams()).declaredValueCents(joint.declaredValueCents())
                .separateCostCents(joint.separateCostCents()).jointCostCents(joint.jointCostCents()).createdAt(now)
                .updatedAt(now).build());
        List<JointShipmentOrderEntity> rows = new ArrayList<>();
        for (UUID orderId : joint.orderIds()) {
            rows.add(new JointShipmentOrderEntity(saved.getId(), orderId, rows.size() + 1, true));
        }
        // Con flush: el choque con el índice único tiene que saltar aquí, donde quien llama lo espera.
        members.saveAllAndFlush(rows);
        return joint.withId(saved.getId());
    }

    @Override
    public void update(JointShipment joint) {
        JointShipmentEntity e = joints.findById(joint.id()).orElseThrow();
        e.setStatus(joint.status());
        e.setDeadlineAt(joint.deadlineAt());
        e.setDissolveReason(joint.dissolveReason());
        e.setUpdatedAt(Instant.now());
        joints.save(e);
        if (joint.status() == JointShipmentStatus.DISSOLVED) {
            List<JointShipmentOrderEntity> rows = members.findByJointShipmentIdOrderByPositionAsc(joint.id());
            rows.forEach(m -> m.setActive(false));
            members.saveAll(rows);
        }
    }

    @Override
    public Optional<JointShipment> activeOf(UUID orderId) {
        return members.findByOrderIdAndActiveTrue(orderId).map(JointShipmentOrderEntity::getJointShipmentId)
                .flatMap(joints::findById).map(this::toDomain);
    }

    @Override
    public Optional<JointShipment> rereadActiveOf(UUID orderId) {
        return members.findByOrderIdAndActiveTrue(orderId).map(JointShipmentOrderEntity::getJointShipmentId)
                .flatMap(joints::findById).map(e -> {
                    entityManager.refresh(e);
                    return toDomain(e);
                });
    }

    @Override
    public List<JointShipment> activeOf(Collection<UUID> orderIds) {
        if (orderIds.isEmpty()) {
            return List.of();
        }
        Set<UUID> ids = members.findByOrderIdInAndActiveTrue(orderIds).stream()
                .map(JointShipmentOrderEntity::getJointShipmentId).collect(Collectors.toSet());
        return joints.findAllById(ids).stream().map(this::toDomain).toList();
    }

    @Override
    public List<JointShipment> withStatus(JointShipmentStatus status) {
        return joints.findByStatus(status).stream().map(this::toDomain).toList();
    }

    @Override
    public List<UUID> candidatesOfTheBuyersOf(Collection<UUID> orderIds, String carrier) {
        return orderIds.isEmpty() ? List.of() : joints.candidatesOfTheBuyersOf(orderIds, carrier);
    }

    @Override
    public Goods goodsOf(UUID orderId) {
        List<SupplierPurchaseEntity> live = purchases.findByOrderId(orderId).stream()
                .filter(p -> p.getStatus() != SupplierPurchaseStatus.CANCELLED).toList();
        boolean allOnTheMove = !live.isEmpty()
                && live.stream().noneMatch(p -> p.getStatus() == SupplierPurchaseStatus.PENDING
                        || p.getStatus() == SupplierPurchaseStatus.PURCHASED);
        Instant since = allOnTheMove
                ? live.stream().map(JointShipmentRepositoryImpl::onTheMoveSince).max(Instant::compareTo).orElse(null)
                : null;
        return new Goods(live.size(), allOnTheMove, since);
    }

    /** Una compra marcada directamente como recibida no guardó cuándo salió: cuenta desde que llegó. */
    private static Instant onTheMoveSince(SupplierPurchaseEntity p) {
        if (p.getShippedAt() != null) {
            return p.getShippedAt();
        }
        return p.getReceivedAt() != null ? p.getReceivedAt() : p.getCreatedAt();
    }

    private JointShipment toDomain(JointShipmentEntity e) {
        List<UUID> orderIds = members.findByJointShipmentIdOrderByPositionAsc(e.getId()).stream()
                .map(JointShipmentOrderEntity::getOrderId).toList();
        return new JointShipment(e.getId(), e.getHostOrderId(), orderIds, e.getStatus(), e.getChannelCode(),
                e.getDeadlineAt(), e.getWeightGrams(), e.getDeclaredValueCents(), e.getSeparateCostCents(),
                e.getJointCostCents(), e.getDissolveReason());
    }
}
