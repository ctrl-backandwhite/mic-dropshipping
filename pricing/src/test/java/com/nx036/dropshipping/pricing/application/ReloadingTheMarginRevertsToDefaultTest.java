package com.nx036.dropshipping.pricing.application;

import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryGroupMemberRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.CategoryRepository;
import com.nx036.dropshipping.catalog.infrastructure.persistence.repository.ProductGroupMemberRepository;
import com.nx036.dropshipping.pricing.application.service.MarginService;
import com.nx036.dropshipping.pricing.infrastructure.cache.CrossReplicaPriceInvalidation;
import com.nx036.dropshipping.pricing.infrastructure.persistence.entity.MoqMarginSettingEntity;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.MoqMarginSettingRepository;
import com.nx036.dropshipping.pricing.infrastructure.persistence.repository.PriceRuleRepository;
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
class ReloadingTheMarginRevertsToDefaultTest {

    private static final short FILA_UNICA = 1;

    private final PriceRuleRepository rules = mock(PriceRuleRepository.class);
    private final MoqMarginSettingRepository moq = mock(MoqMarginSettingRepository.class);

    private MarginService service() {
        when(rules.findByActiveTrueOrderByPositionAsc()).thenReturn(List.of());
        return new MarginService(rules, mock(ProductGroupMemberRepository.class),
                mock(CategoryGroupMemberRepository.class), moq, mock(CrossReplicaPriceInvalidation.class),
                mock(CategoryRepository.class));
    }

    private MoqMarginSettingEntity setting(boolean active, String percentage) {
        MoqMarginSettingEntity e = new MoqMarginSettingEntity();
        e.setId(FILA_UNICA);
        e.setEnabled(active);
        e.setFactorPercent(new BigDecimal(percentage));
        return e;
    }

    @Test
    @DisplayName("sin fila en la base, el ajuste MOQ es el de por defecto: activo al 50%")
    void withoutRowTheDefaultValueIsUsed() {
        when(moq.findById(FILA_UNICA)).thenReturn(Optional.empty());
        MarginService service = service();

        service.warm();

        assertThat(service.getMoqMargin().enabled()).isTrue();
        assertThat(service.getMoqMargin().factorPercent()).isEqualByComparingTo("50");
    }

    @Test
    @DisplayName("con fila, manda la fila")
    void withARowTheRowWins() {
        when(moq.findById(FILA_UNICA)).thenReturn(Optional.of(setting(false, "100")));
        MarginService service = service();

        service.warm();

        assertThat(service.getMoqMargin().enabled()).isFalse();
        assertThat(service.getMoqMargin().factorPercent()).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("si la fila DESAPARECE, se vuelve al valor por defecto — no se queda el anterior")
    void ifTheRowDisappearsItRevertsToTheDefaultValue() {
        // ESTE es el caso que rompía la batería: primero hay fila y se cachea; después el TRUNCATE se la
        // lleva; al recargar, con `ifPresent` a secas los valores viejos se quedaban pegados.
        when(moq.findById(FILA_UNICA)).thenReturn(Optional.of(setting(false, "100")));
        MarginService service = service();
        service.warm();
        assertThat(service.getMoqMargin().factorPercent()).isEqualByComparingTo("100");

        when(moq.findById(FILA_UNICA)).thenReturn(Optional.empty());
        service.invalidateCache();

        assertThat(service.getMoqMargin().enabled()).as("tiene que volver al valor por defecto").isTrue();
        assertThat(service.getMoqMargin().factorPercent()).as("un dato ausente no es un dato viejo")
                .isEqualByComparingTo("50");
    }
}
