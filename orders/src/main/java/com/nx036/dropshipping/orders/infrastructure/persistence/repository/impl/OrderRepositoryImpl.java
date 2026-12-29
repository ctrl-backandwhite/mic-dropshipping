package com.nx036.dropshipping.orders.infrastructure.persistence.repository.impl;

import com.nx036.dropshipping.catalog.domain.enums.CatalogErrorCode;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductVariantEntity;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductVariantRepository;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.api.exception.NotFoundException;
import com.nx036.dropshipping.identity.domain.enums.IdentityErrorCode;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.AddressEntity;
import com.nx036.dropshipping.identity.infrastructure.persistence.repository.AddressRepository;
import com.nx036.dropshipping.orders.domain.enums.OrderErrorCode;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.domain.enums.PaymentStatus;
import com.nx036.dropshipping.orders.domain.model.Order;
import com.nx036.dropshipping.orders.domain.model.OrderItem;
import com.nx036.dropshipping.orders.domain.repository.OrderRepository;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.CustomerOrderEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderItemEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShippingGroupEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.mapper.OrderEntityMapper;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderJpaRepositoryAdapter;
import com.nx036.dropshipping.shipping.domain.model.OrderShippingGroup;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Infrastructure adapter implementing the {@link OrderRepository} domain port on
 * top of Spring Data JPA. Owns the persistence-only concerns the domain model
 * abstracts away:
 * <ul>
 *   <li>resolving / creating the shipping &amp; billing {@code AddressEntity} from
 *       the flattened address ids (existing) or the flat snapshot fields (new), and</li>
 *   <li>rebuilding the {@code items} collection, resolving each line's managed
 *       product / variant relations from the flattened ids.</li>
 * </ul>
 * The legacy Spring Data {@code AddressRepository}/{@code ProductRepository}/
 * {@code ProductVariantRepository} are reused as collaborators.
 */
@Repository
@RequiredArgsConstructor
public class OrderRepositoryImpl implements OrderRepository {

    private final OrderEntityMapper orderEntityMapper;
    private final OrderJpaRepositoryAdapter orderJpaRepositoryAdapter;
    private final AddressRepository addressRepository;
    private final ProductRepository productRepository;
    private final ProductVariantRepository variantRepository;
    private final EntityManager entityManager;

    @Override
    public Order save(Order model) {
        CustomerOrderEntity entity = resolveEntity(model);
        applyModel(entity, model);
        CustomerOrderEntity saved = orderJpaRepositoryAdapter.save(entity);
        return orderEntityMapper.toDomain(saved);
    }

    @Override
    public List<Order> findAll() {
        return orderJpaRepositoryAdapter.findAll().stream().map(orderEntityMapper::toDomain).toList();
    }

    @Override
    public Order update(Order model) {
        return this.save(model);
    }

    @Override
    public Order getById(UUID id) {
        return orderJpaRepositoryAdapter.findById(id).map(orderEntityMapper::toDomain).orElse(null);
    }

    @Override
    public Optional<Order> findById(UUID id) {
        return orderJpaRepositoryAdapter.findById(id).map(orderEntityMapper::toDomain);
    }

    @Override
    public Optional<Order> findByIdForUpdate(UUID id) {
        return orderJpaRepositoryAdapter.findByIdForUpdate(id).map(entity -> {
            // Como en el pago: si la transacción ya tenía cargada una copia sin cerrojo, Hibernate la devolvería
            // tal cual. Con la fila ya bloqueada se relee para ver lo que confirmó la otra transacción.
            entityManager.refresh(entity);
            return orderEntityMapper.toDomain(entity);
        });
    }

    @Override
    public Optional<Order> findByOrderNumber(String orderNumber) {
        return orderJpaRepositoryAdapter.findByOrderNumber(orderNumber).map(orderEntityMapper::toDomain);
    }

    @Override
    public Optional<Order> findByTrackingNumber(String trackingNumber) {
        return orderJpaRepositoryAdapter.findByTrackingNumber(trackingNumber).map(orderEntityMapper::toDomain);
    }

    @Override
    public List<Order> findByPartnerAppId(UUID partnerAppId) {
        return orderJpaRepositoryAdapter.findByPartnerAppId(partnerAppId).stream().map(orderEntityMapper::toDomain)
                .toList();
    }

    @Override
    public List<Order> findByUserId(UUID userId) {
        return orderJpaRepositoryAdapter.findByUserId(userId).stream().map(orderEntityMapper::toDomain).toList();
    }

    @Override
    public Page<Order> findFailedFulfillments(Pageable pageable) {
        return orderJpaRepositoryAdapter
                .findByFulfillmentFailedAtIsNotNullAndTrackingNumberIsNullOrderByFulfillmentFailedAtDesc(pageable)
                .map(orderEntityMapper::toDomain);
    }

    @Override
    public List<UUID> findIdsByStatusIn(Collection<OrderStatus> statuses) {
        return orderJpaRepositoryAdapter.findIdsByStatusIn(statuses);
    }

    @Override
    public List<UUID> findIdsByUserIdAndStatusIn(UUID userId, Collection<OrderStatus> statuses) {
        return orderJpaRepositoryAdapter.findIdsByUserIdAndStatusIn(userId, statuses);
    }

    @Override
    public List<UUID> findIdsByStatusInAndCreatedAtBefore(Collection<OrderStatus> statuses, Instant limit, int max) {
        return orderJpaRepositoryAdapter.findIdsByStatusInAndCreatedAtBefore(statuses, limit, PageRequest.of(0, max));
    }

    @Override
    public List<UUID> findIdsWithMoneyMoved(Collection<UUID> orderIds) {
        if (orderIds.isEmpty()) {
            return List.of();
        }
        return orderJpaRepositoryAdapter.findIdsWithMoneyMoved(orderIds,
                List.of(PaymentStatus.SUCCEEDED, PaymentStatus.REFUNDED));
    }

    @Override
    public void delete(UUID id) {
        orderJpaRepositoryAdapter.deleteById(id);
    }

    @Override
    public boolean existsById(UUID id) {
        return orderJpaRepositoryAdapter.existsById(id);
    }

    /** Loads the managed entity for an existing id, or starts a fresh one for inserts. */
    private CustomerOrderEntity resolveEntity(Order model) {
        if (model.getId() != null) {
            return orderJpaRepositoryAdapter.findById(model.getId())
                    .orElseThrow(() -> new NotFoundException(OrderErrorCode.ORDER_NOT_FOUND));
        }
        return new CustomerOrderEntity();
    }

    /** Applies the mutable model fields onto the entity, resolving managed relations. */
    private void applyModel(CustomerOrderEntity entity, Order model) {
        // Campos escalares (incluido el tracking de Cainiao) vía MapStruct; las relaciones gestionadas
        // (direcciones, items) se resuelven abajo porque requieren lookups de repositorio.
        orderEntityMapper.updateEntity(entity, model);

        // Resolve / create the shipping & billing addresses only when the entity
        // does not already carry them (insert path); updates keep the managed ones.
        if (entity.getShippingAddress() == null) {
            entity.setShippingAddress(resolveShipping(model));
        }
        if (entity.getBillingAddress() == null) {
            entity.setBillingAddress(resolveBilling(model));
        }

        // Rebuild the item collection only when the model carries lines (insert path).
        // Status-only updates carry no items and must not wipe the existing ones.
        if (model.getItems() != null && !model.getItems().isEmpty() && entity.getItems().isEmpty()) {
            for (OrderItem itemModel : model.getItems()) {
                entity.getItems().add(buildItem(entity, itemModel));
            }
        }
        // El plan de envío dividido se guarda al crear el pedido y no cambia después.
        if (model.getShippingGroups() != null && !model.getShippingGroups().isEmpty()
                && entity.getShippingGroups().isEmpty()) {
            for (OrderShippingGroup group : model.getShippingGroups()) {
                entity.getShippingGroups()
                        .add(OrderShippingGroupEntity.builder().order(entity).itemClass(group.itemClass())
                                .carrier(group.carrier()).channelCode(group.channelCode())
                                .channelName(group.channelName()).amountCents(group.amountCents()).build());
            }
        }
    }

    /** Persists a fresh shipping address from the flat snapshot fields (mandatory). */
    private AddressEntity resolveShipping(Order model) {
        if (model.getShippingAddressId() != null) {
            return addressRepository.findById(model.getShippingAddressId())
                    .orElseThrow(() -> new NotFoundException(IdentityErrorCode.ADDRESS_NOT_FOUND));
        }
        return addressRepository.save(AddressEntity.builder().fullName(model.getShippingFullName())
                .phone(model.getShippingPhone()).email(model.getShippingEmail()).line1(model.getShippingLine1())
                .houseNumber(model.getShippingHouseNumber()).line2(model.getShippingLine2())
                .city(model.getShippingCity()).state(model.getShippingState()).postalCode(model.getShippingPostalCode())
                .country(model.getShippingCountry()).build());
    }

    /** Persists a fresh billing address from the flat snapshot fields (optional). */
    private AddressEntity resolveBilling(Order model) {
        if (model.getBillingAddressId() != null) {
            return addressRepository.findById(model.getBillingAddressId())
                    .orElseThrow(() -> new NotFoundException(IdentityErrorCode.ADDRESS_NOT_FOUND));
        }
        if (model.getBillingLine1() == null && model.getBillingFullName() == null) {
            return null;
        }
        return addressRepository.save(AddressEntity.builder().fullName(model.getBillingFullName())
                .phone(model.getBillingPhone()).email(model.getBillingEmail()).line1(model.getBillingLine1())
                .houseNumber(model.getBillingHouseNumber()).line2(model.getBillingLine2()).city(model.getBillingCity())
                .state(model.getBillingState()).postalCode(model.getBillingPostalCode())
                .country(model.getBillingCountry()).build());
    }

    /** Builds a managed order line, resolving the product / variant relations from ids. */
    private OrderItemEntity buildItem(CustomerOrderEntity order, OrderItem itemModel) {
        ProductEntity product = productRepository.findById(itemModel.getProductId())
                .orElseThrow(() -> new NotFoundException(CatalogErrorCode.PRODUCT_NOT_FOUND)
                        .because(String.valueOf(itemModel.getProductId())));
        ProductVariantEntity variant = itemModel.getVariantId() == null
                ? null
                // Carrito obsoleto (variante re-importada con otro ID): código específico + variantId en
                // detail para que el checkout identifique y quite la línea rota, no un 404 genérico.
                : variantRepository.findById(itemModel.getVariantId())
                        .orElseThrow(() -> new NotFoundException(ErrorCode.CART_ITEM_UNAVAILABLE)
                                .withDetail(List.of(itemModel.getVariantId().toString())));
        return OrderItemEntity.builder().order(order).product(product).variant(variant)
                .titleSnapshot(itemModel.getTitleSnapshot()).imageUrlSnapshot(itemModel.getImageUrlSnapshot())
                .skuSnapshot(itemModel.getSkuSnapshot()).unitPriceCents(itemModel.getUnitPriceCents())
                .uncoveredDutyCents(itemModel.getUncoveredDutyCents()).costCents(itemModel.getCostCents())
                .costCnyCents(itemModel.getCostCnyCents()).quantity(itemModel.getQuantity())
                .lineTotalCents(itemModel.getLineTotalCents())
                // Snapshot de la descripción declarada: si el grupo se aprueba DESPUÉS de cobrar, este
                // pedido tiene que seguir contando por lo que se declaró, no por cómo se agrupe hoy.
                .declaredDescription(itemModel.getDeclaredDescription())
                .declaredDescriptionZh(itemModel.getDeclaredDescriptionZh()).build();
    }
}
