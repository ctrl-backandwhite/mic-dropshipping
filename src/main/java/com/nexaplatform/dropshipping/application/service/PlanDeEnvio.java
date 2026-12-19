package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.enums.ClaseDeBulto;
import com.nexaplatform.dropshipping.domain.model.OrderShippingGroup;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;

import java.util.List;

/**
 * El plan de envío DIVIDIDO de un pedido: qué canal lleva cada clase de bultos.
 *
 * <p>Nace de una opción {@link ShippingOption#esMixta() mixta} al cotizar y se guarda en el pedido como sus
 * {@link OrderShippingGroup grupos}; la aduana y la emisión de guías lo leen de ahí. Un pedido que viaja junto no
 * tiene plan ({@code null} en quien lo lleva): no hay nada que dividir.
 *
 * @param carrier        el transportista común a las dos líneas (el régimen fiscal es suyo)
 * @param canalGeneral   línea de los bultos sin batería
 * @param canalBateria   línea de los bultos con batería
 */
public record PlanDeEnvio(String carrier, String canalGeneral, String canalBateria) {

    /** El plan de una opción mixta; {@code null} si la opción es una línea normal (envío junto). */
    public static PlanDeEnvio de(ShippingOption opcion) {
        if (opcion == null || !opcion.esMixta()) {
            return null;
        }
        return new PlanDeEnvio(opcion.carrier(), opcion.componentes().get(0).code(),
                opcion.componentes().get(1).code());
    }

    /** El plan guardado en un pedido; {@code null} si no tiene los dos grupos (envío junto, o pedido anterior). */
    public static PlanDeEnvio de(List<OrderShippingGroup> grupos) {
        if (grupos == null || grupos.size() != 2) {
            return null;
        }
        OrderShippingGroup general = deClase(grupos, ClaseDeBulto.GENERAL);
        OrderShippingGroup bateria = deClase(grupos, ClaseDeBulto.BATERIA);
        if (general == null || bateria == null) {
            return null;
        }
        return new PlanDeEnvio(general.carrier(), general.channelCode(), bateria.channelCode());
    }

    private static OrderShippingGroup deClase(List<OrderShippingGroup> grupos, ClaseDeBulto clase) {
        return grupos.stream().filter(g -> g.clase() == clase).findFirst().orElse(null);
    }

    /** El canal de una clase de bultos. */
    public String canalDe(ClaseDeBulto clase) {
        return clase == ClaseDeBulto.BATERIA ? canalBateria : canalGeneral;
    }
}
