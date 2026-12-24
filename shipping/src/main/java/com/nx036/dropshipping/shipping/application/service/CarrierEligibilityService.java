package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.shipping.application.service.CarrierContractService.ChannelRule;
import com.nx036.dropshipping.shipping.domain.enums.LineType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * ¿Puede este pedido salir por esta línea? Lo decide el contrato del transportista.
 *
 * <p><b>Qué se rompía.</b> La única restricción conocida era un enum con un caso, la línea de ropa de
 * YunExpress. Al entrar 4PX, sus siete canales se ofrecían para cualquier mercancía — y tres son líneas
 * de ropa («只接收普通服装类产品»), y ninguno acepta batería («不接收任何带电包裹»). Lo mismo le pasaba a
 * YunExpress con la batería: sus líneas 普货 se ofrecían para productos que la llevan. Ofrecer una línea
 * que el transportista va a rechazar no falla al cotizar ni al cobrar: falla en su almacén, con el
 * pedido pagado.
 *
 * <p>Las reglas son ahora DATO ({@code carrier_channel_rule}, v186), por transportista y canal. Añadir
 * una línea restringida es sembrar una fila, no tocar esta clase.
 *
 * <p>Se decide por la <b>partida arancelaria</b>, no por la categoría del catálogo: el transportista
 * mira lo que se declara en aduana.
 */
@Service
@RequiredArgsConstructor
public class CarrierEligibilityService {

    /** Longitud mínima para poder leer el capítulo: las dos primeras cifras del arancel. */
    private static final int CHAPTER_DIGITS = 2;

    private final CarrierContractService contract;

    /**
     * ¿Puede este pedido salir por el canal indicado?
     *
     * @param conBateria algún producto del bulto lleva batería ({@code ParcelSpec.withBattery()})
     */
    public boolean acceptsChannel(String carrier, String channel, List<ProductEntity> products, boolean withBattery) {
        if (channel == null || channel.isBlank()) {
            return false;
        }
        ChannelRule rule = contract.ruleOf(carrier, channel);
        if (!rule.knownOne()) {
            // Un canal del que el contrato no dice nada no se ofrece ni se emite: lo que no se sabe, no pasa.
            return false;
        }
        if (!withoutTariffLine(products).isEmpty()) {
            // Sin partida no se puede declarar en aduana, así que ningún canal —tampoco los de mercancía
            // general— puede llevarlo. Antes solo se miraba en las líneas restringidas, y el pedido se
            // cobraba para fallar después en la declaración.
            return false;
        }
        if (withBattery && !rule.acceptsBattery()) {
            return false;
        }
        if (rule.isGeneralGoods()) {
            return true;
        }
        return everythingFitsIn(rule, products);
    }

    /**
     * Qué clase de línea es este canal, para enseñárselo al comprador y al panel. Sale de la MISMA regla
     * que decide la admisibilidad: así lo que se rotula y lo que se permite no pueden contradecirse.
     */
    public LineType lineType(String carrier, String channel) {
        return contract.ruleOf(carrier, channel).kind();
    }

    /**
     * Los productos a los que les falta una partida arancelaria utilizable.
     *
     * <p>Vive aquí, junto a quien decide la admisibilidad, para que cotizar, crear el pedido y emitir la
     * guía lean la partida con el mismo criterio —y para que el comprador pueda saber que es esto lo que
     * lo bloquea, y no una línea concreta—.
     */
    public List<ProductEntity> withoutTariffLine(List<ProductEntity> products) {
        if (products == null) {
            return List.of();
        }
        return products.stream().filter(p -> normalize(p == null ? null : p.getHsCode()).length() < CHAPTER_DIGITS)
                .toList();
    }

    /**
     * ¿Admite la línea TODO lo que va en el pedido? Manda el producto más restrictivo: basta uno fuera
     * para que la bolsa entera tenga que irse por otro canal.
     *
     * <p>Un pedido sin líneas devuelve {@code false} a propósito: sin saber qué se envía no se puede
     * afirmar que la línea lo acepte, y equivocarse aquí se paga con la guía rechazada.
     */
    private static boolean everythingFitsIn(ChannelRule rule, List<ProductEntity> products) {
        if (products == null || products.isEmpty()) {
            return false;
        }
        for (ProductEntity product : products) {
            if (!accepts(rule, product)) {
                return false;
            }
        }
        return true;
    }

    private static boolean accepts(ChannelRule rule, ProductEntity product) {
        String tariffLine = normalize(product == null ? null : product.getHsCode());
        if (tariffLine.length() < CHAPTER_DIGITS) {
            // Sin partida utilizable no se decide a favor: es la opción que no rompe ningún pedido.
            return false;
        }
        for (String prefix : rule.allowedPrefixes()) {
            if (tariffLine.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Deja la partida en cifras.
     *
     * <p>En el catálogo conviven {@code 610910}, {@code 6109.10} y {@code 61 09 10}: es el mismo arancel
     * escrito de tres maneras, y comparar el texto tal cual daría por no-textil a dos de los tres.
     */
    private static String normalize(String hsCode) {
        if (hsCode == null) {
            return "";
        }
        return hsCode.replaceAll("[^0-9]", "");
    }
}
