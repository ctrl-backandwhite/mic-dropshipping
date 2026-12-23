package com.nexaplatform.dropshipping.integration;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * «Mis pedidos» no puede costar una ronda de consultas por pedido.
 *
 * <p>Cada pedido traía por separado su dirección, sus líneas, el producto y la variante de cada línea, sus grupos de envío
 * y su cobro: con 21 pedidos la pantalla tardaba 0,9 s más que el perfil (PRE, 23-dic-2026), y crecía con cada compra.
 */
class MisPedidosNoConsultaPorPedidoIT extends OrderLifecycleSupport {

    @Autowired
    private EntityManagerFactory fabrica;

    private Statistics estadisticas;

    @BeforeEach
    void enciendeElContador() {
        estadisticas = fabrica.unwrap(SessionFactory.class).getStatistics();
        estadisticas.setStatisticsEnabled(true);
    }

    @AfterEach
    void apagaElContador() {
        estadisticas.setStatisticsEnabled(false);
    }

    @Test
    void conSieteComprasCuestaLoMismoQueConUna() {
        UUID comprador = crearCompradorConSaldo();
        compra(comprador, sembrarEscenarioDeCompra());
        consultasDeMisPedidos(comprador, 1); // la primera calienta lo que se guarda en memoria
        long conUna = consultasDeMisPedidos(comprador, 1);

        for (int i = 0; i < 6; i++) {
            compra(comprador, crearProductoActivo());
        }

        // El margen es para una tarea de fondo que coincida; por pedido serían al menos seis consultas más.
        assertThat(consultasDeMisPedidos(comprador, 7)).isLessThanOrEqualTo(conUna + 3);
    }

    private void compra(UUID comprador, UUID producto) {
        pedidoPagadoConVariante(comprador, producto, variantePrincipal(producto), 1);
    }

    private long consultasDeMisPedidos(UUID comprador, int esperados) {
        estadisticas.clear();
        client.get().uri("/api/me/orders?page=0&size=10").header("Authorization", bearer(tokenDe(comprador, "USER")))
                .exchange().expectStatus().isOk().expectBody().jsonPath("$.items.length()").isEqualTo(esperados);
        return estadisticas.getPrepareStatementCount();
    }
}
