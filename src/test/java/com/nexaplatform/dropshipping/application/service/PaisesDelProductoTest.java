package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.exception.ArgumentException;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaisesDelProductoTest {

    @Test
    void normalizaAMayusculasSinRepetidosYOrdenado() {
        assertThat(PaisesDelProducto.normaliza(List.of("es", "CN", "Es", " cn "))).containsExactly("CN", "ES");
    }

    @Test
    void nuloOVacioDanConjuntoVacio() {
        assertThat(PaisesDelProducto.normaliza(null)).isEmpty();
        assertThat(PaisesDelProducto.normaliza(List.of())).isEmpty();
    }

    @Test
    void ignoraLosElementosNulosOEnBlanco() {
        assertThat(PaisesDelProducto.normaliza(Arrays.asList("ES", null, "  "))).containsExactly("ES");
    }

    @Test
    void unCodigoQueNoEsIsoDa400ConMensajeClaro() {
        // Si un «XX» entrase, el desplegable del escaparate ofrecería un país que no existe y el filtro
        // devolvería siempre cero resultados.
        assertThatThrownBy(() -> PaisesDelProducto.normaliza(List.of("ES", "XX"))).isInstanceOf(ArgumentException.class)
                .hasMessageContaining("XX").hasMessageContaining("ISO");
    }

    @Test
    void rechazaCodigosDeTresLetrasYNombres() {
        assertThatThrownBy(() -> PaisesDelProducto.normaliza(List.of("ESP"))).isInstanceOf(ArgumentException.class);
        assertThatThrownBy(() -> PaisesDelProducto.normaliza(List.of("España"))).isInstanceOf(ArgumentException.class);
    }

    @Test
    void filtroUnSoloPaisSinDistinguirMayusculas() {
        assertThat(PaisesDelProducto.filtro("es")).isEqualTo("ES");
        assertThat(PaisesDelProducto.filtro(null)).isNull();
        assertThat(PaisesDelProducto.filtro("  ")).isNull();
    }

    @Test
    void filtroConCodigoDesconocidoNoFallaSoloNoCasaConNada() {
        assertThat(PaisesDelProducto.filtro("zz")).isEqualTo("ZZ");
    }
}
