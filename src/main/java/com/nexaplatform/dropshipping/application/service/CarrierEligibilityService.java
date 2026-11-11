package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

/**
 * Qué línea del transportista puede llevar qué mercancía.
 *
 * <p>No todas las líneas admiten de todo. La {@code FZZXR} de YunExpress —y su variante para Amazon— es
 * la línea de ropa: <b>solo textil, y en bolsa</b>. Ofrecerla para algo que no lo es acaba en una guía
 * rechazada en el almacén de origen con el pedido ya cobrado, y en un cliente esperando un paquete que
 * no se ha movido. El error simétrico cuesta lo mismo: si un pedido no puede ir por esa línea y no se le
 * ofrece ninguna otra, no hay venta. De ahí que exista el segundo transportista.
 *
 * <p><b>Qué admite esa línea</b> (decisión del dueño, 18-ago-2026, ampliada el 16-oct-2026): se decide
 * por la partida arancelaria. Capítulos 61 (prendas de punto), 62 (prendas excepto punto), 64 (calzado)
 * y 65 (sombrerería). Se usa el arancel y no la categoría del catálogo por tres razones: ya es
 * obligatorio en cada ficha —un producto sin él ni siquiera se puede activar—, es exactamente el
 * criterio que aplica el transportista al despachar, y no añade un dato más que se pueda quedar
 * desactualizado.
 *
 * <p><b>Por qué entró el calzado.</b> Faltaba, y costaba dinero en cada par: un pedido de zapatillas se
 * iba por {@code THPHR} porque esta línea lo rechazaba, y para el mismo bulto —936 g, 32x22x12— el
 * transportista cotiza 96,14 RMB por {@code THPHR} contra 82,58 por {@code FZZXR}. Son 1,81 EUR de más
 * por envío, medidos contra el OMS el 16-oct-2026, sobre 3.497 referencias del catálogo. El contrato
 * nombra el calzado entre lo que la línea acepta —{@code 织物面料/人造革鞋类}, calzado de tejido y de
 * piel sintética— y la cotización lo confirma; el capítulo entra entero por decisión del dueño.
 *
 * <p><b>El pedido manda sobre el producto.</b> La restricción se evalúa sobre TODAS las líneas del
 * pedido, no producto a producto: en cuanto una cae fuera de los capítulos admitidos, la bolsa entera
 * deja de poder ir por esa línea y el transportista rechaza la guía completa.
 */
@Service
public class CarrierEligibilityService {

    /**
     * Capítulos del arancel que la línea de ropa acepta.
     *
     * <p>En un enum y no en un {@code Map} o una lista suelta: son constantes de negocio con nombre, y
     * quien lea {@code PRENDAS_DE_PUNTO} entiende por qué está ahí sin ir a buscar la tabla del arancel.
     */
    public enum CapituloAdmitido {

        /** 61 — prendas y complementos de vestir, de punto. */
        PRENDAS_DE_PUNTO("61"),
        /** 62 — prendas y complementos de vestir, excepto los de punto. */
        PRENDAS_EXCEPTO_PUNTO("62"),
        /** 64 — calzado. Entra entero, cuero natural incluido (decisión del dueño, 16-oct-2026). */
        CALZADO("64"),
        /** 65 — sombrerería y sus partes. */
        SOMBRERERIA("65");

        private final String codigo;

        CapituloAdmitido(String codigo) {
            this.codigo = codigo;
        }

        /** ¿Esta partida ya normalizada pertenece al capítulo? */
        boolean cubre(String partidaNormalizada) {
            return partidaNormalizada.startsWith(codigo);
        }
    }

    /**
     * Líneas con restricción de mercancía.
     *
     * <p>Solo están aquí las que la tienen. Lo que no aparece admite carga general, y por eso la lista
     * es corta y no una tabla de todo el catálogo de canales.
     */
    private enum CanalRestringido {

        /** Línea de ropa de YunExpress: textil en bolsa, prohibida la caja de cartón. */
        LINEA_DE_ROPA("YUNEXPRESS", "FZZXR");

        private final String transportista;
        private final String prefijo;

        CanalRestringido(String transportista, String prefijo) {
            this.transportista = transportista;
            this.prefijo = prefijo;
        }

        /**
         * ¿Este código de canal es esta línea, de este transportista?
         *
         * <p>Se compara por prefijo porque la misma línea se publica con sufijos —{@code FZZXR-AMZ} es
         * la de ropa para Amazon— y todas arrastran la misma restricción. Comparar por igualdad exacta
         * dejaría pasar las variantes, que es justo el descuido que cuesta una guía rechazada.
         *
         * <p><b>Y se compara también el transportista</b>, desde que hay dos: un prefijo no identifica a
         * nadie por sí solo. Hoy ningún canal de 4PX podría colarse —sus códigos son de dos caracteres y
         * no caben en un prefijo de cinco—, pero la restricción es de una línea concreta de un
         * transportista concreto, y dejarla escrita como «cualquier canal que empiece por FZZXR» es
         * pedir que algún día aplique donde no toca. Un transportista vacío equivale al histórico, que
         * era el único.
         */
        boolean esteEs(String carrier, String canal) {
            boolean mismoTransportista = carrier == null || carrier.isBlank()
                    || transportista.equalsIgnoreCase(carrier.trim());
            return mismoTransportista && canal.toUpperCase(Locale.ROOT).startsWith(prefijo);
        }
    }

    /** Longitud mínima para poder leer el capítulo: las dos primeras cifras del arancel. */
    private static final int CIFRAS_DEL_CAPITULO = 2;

    /**
     * ¿Puede este pedido salir por el canal indicado?
     *
     * <p>Un canal sin restricción admite cualquier mercancía; la comprobación cara solo se hace para los
     * que la tienen.
     */
    public boolean admiteCanal(String carrier, String canal, List<ProductEntity> productos) {
        if (canal == null || canal.isBlank()) {
            return false;
        }
        if (!CanalRestringido.LINEA_DE_ROPA.esteEs(carrier, canal)) {
            return true;
        }
        return admiteLaLineaDeRopa(productos);
    }

    /**
     * ¿Admite la línea de ropa TODO lo que va en el pedido?
     *
     * <p>Un pedido sin líneas devuelve {@code false} a propósito: sin saber qué se envía no se puede
     * afirmar que la línea lo acepte, y equivocarse aquí se paga con la guía rechazada.
     */
    public boolean admiteLaLineaDeRopa(List<ProductEntity> productos) {
        if (productos == null || productos.isEmpty()) {
            return false;
        }
        for (ProductEntity producto : productos) {
            if (!loAdmite(producto)) {
                return false;
            }
        }
        return true;
    }

    private boolean loAdmite(ProductEntity producto) {
        String partida = normalizar(producto == null ? null : producto.getHsCode());
        if (partida.length() < CIFRAS_DEL_CAPITULO) {
            // Sin partida utilizable no se decide a favor: es la opción que no rompe ningún pedido.
            return false;
        }
        for (CapituloAdmitido capitulo : CapituloAdmitido.values()) {
            if (capitulo.cubre(partida)) {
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
