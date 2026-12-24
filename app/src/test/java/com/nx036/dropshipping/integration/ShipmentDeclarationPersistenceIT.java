package com.nx036.dropshipping.integration;

import com.nx036.dropshipping.config.PersistenceITBase;
import com.nx036.dropshipping.identity.infrastructure.persistence.entity.AddressEntity;
import com.nx036.dropshipping.orders.domain.enums.OrderStatus;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.CustomerOrderEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.entity.OrderShipmentEntity;
import com.nx036.dropshipping.orders.infrastructure.persistence.repository.OrderShipmentRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La declaración que se le transmite al transportista sobrevive al viaje de ida y vuelta a Postgres.
 *
 * <p>Es una columna {@code jsonb} nueva (v139) mapeada con {@code @JdbcTypeCode(SqlTypes.JSON)}: un
 * nombre de columna equivocado o un contenido que Hibernate no sepa escribir no se ve en un test
 * unitario con el repositorio simulado — se vería en producción, al despachar un pedido de verdad.
 * Aquí se escribe y se relee contra el motor real.
 *
 * <p>Se fija también el caso del envío SIN declaración (los anteriores a v139): la columna admite nulos
 * a propósito y el alta del bulto no puede depender de ella.
 */
@Tag("orders")
@Tag("fulfillment")
class ShipmentDeclarationPersistenceIT extends PersistenceITBase {

    @Autowired
    OrderShipmentRepository shipments;

    @Autowired
    TestEntityManager em;

    /**
     * Un pedido mínimo al que colgar el bulto. {@code order_shipment.order_id} tiene clave ajena a
     * {@code customer_order}, así que no vale un identificador inventado.
     */
    private UUID placeOrder(String orderNumber) {
        AddressEntity address = em.persist(AddressEntity.builder().fullName("Ana López").line1("Calle Mayor 1")
                .city("Zaragoza").postalCode("50001").country("ES").createdAt(Instant.now()).build());
        CustomerOrderEntity order = em.persist(CustomerOrderEntity.builder().orderNumber(orderNumber).source("PLATFORM")
                .shippingAddress(address).status(OrderStatus.FORWARDED).subtotalCents(1200).shippingCents(0).taxCents(0)
                .customsDutyCents(0).totalCents(1200).discountCents(0).currency("USD").placedAt(Instant.now()).build());
        em.flush();
        return order.getId();
    }

    private static OrderShipmentEntity parcel(UUID orderId, String waybill, Map<String, Object> declaration) {
        return OrderShipmentEntity.builder().orderId(orderId).sequenceNo(1).carrier("Standard Shipping")
                .productCode("BPA").waybillNumber(waybill).trackingNumber(waybill).status("FORWARDED").weightGrams(500)
                .declaredValueCents(1200).declaration(declaration).createdAt(Instant.now()).build();
    }

    /** Lo que se le declara al transportista: a quién va el paquete y qué lleva. */
    private static Map<String, Object> declaration() {
        Map<String, Object> receptor = new LinkedHashMap<>();
        receptor.put("firstName", "Ana");
        receptor.put("lastName", "López");
        receptor.put("countryCode", "ES");
        receptor.put("city", "Zaragoza");
        receptor.put("postalCode", "50001");
        receptor.put("addressLines", List.of("Calle Mayor 1"));
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("nameEn", "Cotton T-shirt");
        line.put("nameLocal", "棉T恤");
        line.put("hsCode", "610910");
        line.put("quantity", 2);
        // Identificadores de producto de la UE (desde el 1-nov-2026): sin migración, viajan dentro del jsonb.
        line.put("mpid", "NX036-1000019252366-6115376535433,NX036-1000019252366-6115376535434");
        line.put("nspid", "1688-1000019252366-7654321");
        line.put("spid", "4006381333931");
        line.put("salesUrl", "https://nx036.com/catalog/reloj-1000019252366");
        Map<String, Object> declaration = new LinkedHashMap<>();
        declaration.put("receiver", receptor);
        declaration.put("lines", List.of(line));
        return declaration;
    }

    @Test
    void theDeclarationIsStoredAndReadBackExactlyAsTransmitted() {
        shipments.saveAndFlush(parcel(placeOrder("NX-DECL-1"), "WB-DECL-1", declaration()));
        em.clear(); // sin vaciar la sesión se leería el objeto en memoria, no lo que hay en la columna

        Optional<OrderShipmentEntity> reread = shipments.findByWaybillNumber("WB-DECL-1");

        assertThat(reread).isPresent();
        Map<String, Object> archived = reread.get().getDeclaration();
        assertThat(archived).isNotNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> receptor = (Map<String, Object>) archived.get("receiver");
        assertThat(receptor).containsEntry("city", "Zaragoza").containsEntry("countryCode", "ES");
        assertThat(receptor.get("addressLines")).isEqualTo(List.of("Calle Mayor 1"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = (List<Map<String, Object>>) archived.get("lines");
        // Los ideogramas del CName tienen que llegar intactos: es el campo por el que el transportista
        // rechaza la guía si viene mal.
        assertThat(lines).singleElement().satisfies(l -> {
            assertThat(l).containsEntry("hsCode", "610910").containsEntry("nameLocal", "棉T恤");
            assertThat(l).containsEntry("quantity", 2);
            // Si la aduana retiene el paquete, esta copia es lo que hay que poder mirar: qué PID salieron.
            assertThat(l).containsEntry("mpid", "NX036-1000019252366-6115376535433,NX036-1000019252366-6115376535434")
                    .containsEntry("nspid", "1688-1000019252366-7654321").containsEntry("spid", "4006381333931")
                    .containsEntry("salesUrl", "https://nx036.com/catalog/reloj-1000019252366");
        });
    }

    @Test
    void aShipmentWithoutDeclarationIsStoredAnywayAndReadBackEmpty() {
        shipments.saveAndFlush(parcel(placeOrder("NX-DECL-2"), "WB-DECL-2", null));
        em.clear();

        Optional<OrderShipmentEntity> reread = shipments.findByWaybillNumber("WB-DECL-2");

        assertThat(reread).isPresent();
        assertThat(reread.get().getDeclaration()).isNull();
    }
}
