package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.service.CarrierContractService.ReglaDeCanal;
import com.nexaplatform.dropshipping.domain.enums.TipoDeLinea;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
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
    private static final int CIFRAS_DEL_CAPITULO = 2;

    private final CarrierContractService contrato;

    /**
     * ¿Puede este pedido salir por el canal indicado?
     *
     * @param conBateria algún producto del bulto lleva batería ({@code ParcelSpec.withBattery()})
     */
    public boolean admiteCanal(String carrier, String canal, List<ProductEntity> productos, boolean conBateria) {
        if (canal == null || canal.isBlank()) {
            return false;
        }
        ReglaDeCanal regla = contrato.reglaDe(carrier, canal);
        if (!regla.conocida()) {
            // Un canal del que el contrato no dice nada no se ofrece ni se emite: lo que no se sabe, no pasa.
            return false;
        }
        if (!sinPartida(productos).isEmpty()) {
            // Sin partida no se puede declarar en aduana, así que ningún canal —tampoco los de mercancía
            // general— puede llevarlo. Antes solo se miraba en las líneas restringidas, y el pedido se
            // cobraba para fallar después en la declaración.
            return false;
        }
        if (conBateria && !regla.admiteBateria()) {
            return false;
        }
        if (regla.esMercanciaGeneral()) {
            return true;
        }
        return todoEntraEn(regla, productos);
    }

    /**
     * Qué clase de línea es este canal, para enseñárselo al comprador y al panel. Sale de la MISMA regla
     * que decide la admisibilidad: así lo que se rotula y lo que se permite no pueden contradecirse.
     */
    public TipoDeLinea tipoDeLinea(String carrier, String canal) {
        return contrato.reglaDe(carrier, canal).tipo();
    }

    /**
     * Los productos a los que les falta una partida arancelaria utilizable.
     *
     * <p>Vive aquí, junto a quien decide la admisibilidad, para que cotizar, crear el pedido y emitir la
     * guía lean la partida con el mismo criterio —y para que el comprador pueda saber que es esto lo que
     * lo bloquea, y no una línea concreta—.
     */
    public List<ProductEntity> sinPartida(List<ProductEntity> productos) {
        if (productos == null) {
            return List.of();
        }
        return productos.stream()
                .filter(p -> normalizar(p == null ? null : p.getHsCode()).length() < CIFRAS_DEL_CAPITULO).toList();
    }

    /**
     * ¿Admite la línea TODO lo que va en el pedido? Manda el producto más restrictivo: basta uno fuera
     * para que la bolsa entera tenga que irse por otro canal.
     *
     * <p>Un pedido sin líneas devuelve {@code false} a propósito: sin saber qué se envía no se puede
     * afirmar que la línea lo acepte, y equivocarse aquí se paga con la guía rechazada.
     */
    private static boolean todoEntraEn(ReglaDeCanal regla, List<ProductEntity> productos) {
        if (productos == null || productos.isEmpty()) {
            return false;
        }
        for (ProductEntity producto : productos) {
            if (!loAdmite(regla, producto)) {
                return false;
            }
        }
        return true;
    }

    private static boolean loAdmite(ReglaDeCanal regla, ProductEntity producto) {
        String partida = normalizar(producto == null ? null : producto.getHsCode());
        if (partida.length() < CIFRAS_DEL_CAPITULO) {
            // Sin partida utilizable no se decide a favor: es la opción que no rompe ningún pedido.
            return false;
        }
        for (String prefijo : regla.prefijosAdmitidos()) {
            if (partida.startsWith(prefijo)) {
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
    private static String normalizar(String hsCode) {
        if (hsCode == null) {
            return "";
        }
        return hsCode.replaceAll("[^0-9]", "");
    }
}
