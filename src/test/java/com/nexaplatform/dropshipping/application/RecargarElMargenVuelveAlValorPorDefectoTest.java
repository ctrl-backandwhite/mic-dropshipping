package com.nexaplatform.dropshipping.application;

import com.nexaplatform.dropshipping.application.service.MarginService;
import com.nexaplatform.dropshipping.infrastructure.cache.InvalidacionDePreciosEntreReplicas;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.MoqMarginSettingEntity;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryGroupMemberRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.CategoryRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.MoqMarginSettingRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.PriceRuleRepository;
import com.nexaplatform.dropshipping.infrastructure.persistence.repository.ProductGroupMemberRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Recargar el ajuste MOQ con la fila AUSENTE tiene que volver al valor por defecto, no conservar el
 * anterior.
 *
 * <p>QUÉ SE ROMPÍA. {@code MarginService.refresh()} leía la fila única del ajuste MOQ con un
 * {@code ifPresent} a secas. Si la fila no estaba, los campos se quedaban con lo que hubiera cargado
 * la vez anterior — para siempre, porque nada los devolvía a su valor inicial. «Recargar» pasaba a
 * significar «conservar lo de antes», y desde fuera no hay forma de distinguir un dato ausente de
 * uno viejo.
 *
 * <p>CÓMO SE VIO, que es lo que cuesta. Tres pruebas de integración del catálogo —orden por precio,
 * filtro por precio y el barajado con semilla— fallaban SOLO en el circuito y pasaban siempre en
 * local. No eran intermitentes: fallaban cuatro vueltas seguidas. Lo que delató la causa fue imprimir
 * los precios en los dos sitios: no era un orden distinto, eran PRECIOS distintos —4,21 frente a
 * 2,55 para el mismo producto— con exactamente las mismas filas en la base, los mismos tipos de
 * cambio, el mismo país y cero reglas de margen. Un factor del margen a la mitad frente al margen
 * entero explica esa diferencia.
 *
 * <p>El {@code TRUNCATE} de la batería se lleva la fila del ajuste; esta caché no se enteraba y
 * seguía aplicando lo que hubiera dejado otra clase de prueba. Por eso el resultado dependía del
 * orden de ejecución, que no es el mismo en una máquina que en otra.
 *
 * <p>En producción la fila existe y hoy no cambia nada. Pero si alguien la borra, el servicio
 * seguiría aplicando el valor viejo hasta el siguiente reinicio, sin que nada lo delate.
 */
class RecargarElMargenVuelveAlValorPorDefectoTest {

    private static final short FILA_UNICA = 1;

    private final PriceRuleRepository reglas = mock(PriceRuleRepository.class);
    private final MoqMarginSettingRepository moq = mock(MoqMarginSettingRepository.class);

    private MarginService servicio() {
        when(reglas.findByActiveTrueOrderByPositionAsc()).thenReturn(List.of());
        return new MarginService(reglas, mock(ProductGroupMemberRepository.class),
                mock(CategoryGroupMemberRepository.class), moq, mock(InvalidacionDePreciosEntreReplicas.class),
                mock(CategoryRepository.class));
    }

    private MoqMarginSettingEntity ajuste(boolean activo, String porcentaje) {
        MoqMarginSettingEntity e = new MoqMarginSettingEntity();
        e.setId(FILA_UNICA);
        e.setEnabled(activo);
        e.setFactorPercent(new BigDecimal(porcentaje));
        return e;
    }

    @Test
    @DisplayName("sin fila en la base, el ajuste MOQ es el de por defecto: activo al 50%")
    void sinFilaSeUsaElValorPorDefecto() {
        when(moq.findById(FILA_UNICA)).thenReturn(Optional.empty());
        MarginService servicio = servicio();

        servicio.warm();

        assertThat(servicio.getMoqMargin().enabled()).isTrue();
        assertThat(servicio.getMoqMargin().factorPercent()).isEqualByComparingTo("50");
    }

    @Test
    @DisplayName("con fila, manda la fila")
    void conFilaMandaLaFila() {
        when(moq.findById(FILA_UNICA)).thenReturn(Optional.of(ajuste(false, "100")));
        MarginService servicio = servicio();

        servicio.warm();

        assertThat(servicio.getMoqMargin().enabled()).isFalse();
        assertThat(servicio.getMoqMargin().factorPercent()).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("si la fila DESAPARECE, se vuelve al valor por defecto — no se queda el anterior")
    void siLaFilaDesapareceSeVuelveAlValorPorDefecto() {
        // ESTE es el caso que rompía la batería: primero hay fila y se cachea; después el TRUNCATE se la
        // lleva; al recargar, con `ifPresent` a secas los valores viejos se quedaban pegados.
        when(moq.findById(FILA_UNICA)).thenReturn(Optional.of(ajuste(false, "100")));
        MarginService servicio = servicio();
        servicio.warm();
        assertThat(servicio.getMoqMargin().factorPercent()).isEqualByComparingTo("100");

        when(moq.findById(FILA_UNICA)).thenReturn(Optional.empty());
        servicio.invalidateCache();

        assertThat(servicio.getMoqMargin().enabled()).as("tiene que volver al valor por defecto").isTrue();
        assertThat(servicio.getMoqMargin().factorPercent()).as("un dato ausente no es un dato viejo")
                .isEqualByComparingTo("50");
    }
}
