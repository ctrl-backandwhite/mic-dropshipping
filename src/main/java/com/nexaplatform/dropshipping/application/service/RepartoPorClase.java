package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Bin;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Limits;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Unit;
import com.nexaplatform.dropshipping.domain.enums.ClaseDeBulto;

import java.util.ArrayList;
import java.util.List;

/**
 * Reparte las unidades de un pedido en bultos SIN mezclar mercancía general con mercancía con batería.
 *
 * <p><b>Para qué.</b> Una línea de carga general es más barata por kilo que una con batería (74 ¥/kg frente a
 * 99 ¥/kg a España), pero no admite la batería. Un carrito con bolsos y relojes con pila solo tenía la línea
 * con batería para TODO. Si los relojes van en sus propios bultos, los bolsos viajan por la línea barata y
 * cada clase por la suya: es el plan «dividido» del pedido.
 *
 * <p>Es una función pura: se usa EXACTAMENTE igual en la cotización, la aduana y la emisión de guías, porque
 * el derecho fijo de la UE se cobra por partida y bulto y los tres tienen que contar los mismos bultos.
 *
 * <p><b>Orden fijo: primero los bultos generales y luego los de batería</b> (y dentro de cada clase, el que
 * da {@link ParcelSplitter#split}). Con las mismas unidades el resultado es siempre el mismo, y eso hace estable
 * el {@code sequenceNo} de cada guía entre reintentos: un reintento tras un fallo a mitad no puede desplazar
 * el número de bulto y duplicar una guía ya pagada.
 */
public final class RepartoPorClase {

    private RepartoPorClase() {
    }

    /** ¿El carrito mezcla las dos clases? Solo entonces tiene sentido un plan dividido. */
    public static boolean hayMezcla(List<Unit> unidades) {
        boolean general = false;
        boolean bateria = false;
        for (Unit u : unidades) {
            general |= !u.withBattery();
            bateria |= u.withBattery();
        }
        return general && bateria;
    }

    /**
     * Los bultos del pedido repartidos por clase: cada clase con SUS límites (el peso máximo y el divisor
     * volumétrico son del canal que la lleva). Sin unidades devuelve un solo bulto vacío, como
     * {@link ParcelSplitter#split}.
     */
    public static List<Bin> reparte(List<Unit> unidades, Limits limitesGeneral, Limits limitesBateria) {
        if (unidades.isEmpty()) {
            return ParcelSplitter.split(unidades, limitesGeneral);
        }
        List<Unit> generales = new ArrayList<>();
        List<Unit> conBateria = new ArrayList<>();
        for (Unit u : unidades) {
            (u.withBattery() ? conBateria : generales).add(u);
        }
        List<Bin> bultos = new ArrayList<>();
        if (!generales.isEmpty()) {
            bultos.addAll(ParcelSplitter.split(generales, limitesGeneral));
        }
        if (!conBateria.isEmpty()) {
            bultos.addAll(ParcelSplitter.split(conBateria, limitesBateria));
        }
        return bultos;
    }

    /** La clase de un bulto: con batería si lleva alguna unidad que la tenga. */
    public static ClaseDeBulto claseDe(Bin bulto) {
        return claseDe(bulto.spec().withBattery());
    }

    /** La clase de un bulto según lleve o no batería. */
    public static ClaseDeBulto claseDe(boolean conBateria) {
        return conBateria ? ClaseDeBulto.BATERIA : ClaseDeBulto.GENERAL;
    }

    /**
     * ¿Dejaría este reparto por clase algún pedido de almacén {@code mixto}? Es decir, ¿hay un conjunto de bultos y
     * proveedores ligados con al menos dos paquetes de entrada (proveedores) y al menos dos guías (bultos)? El almacén
     * solo hace «un paquete → varias guías» o «varios paquetes → una guía», nunca «varios → varios».
     *
     * <p>Pasa cuando un proveedor cruza las dos clases (bolso + reloj) y otro aporta solo mercancía general: los dos
     * bolsos comparten bulto, el reloj va aparte, y el proveedor que cruza liga los dos bultos. Decisión del titular
     * (19-dic-2026): en ese caso NO se ofrece la opción dividida, solo el envío junto.
     *
     * <p>Reutiliza {@link GruposDeSalida#agrupa} —la misma regla que forma los pedidos de almacén— con un paquete de
     * entrada por proveedor ({@code Unit.grupo}). Las unidades sin proveedor no cuentan.
     */
    public static boolean dejaPedidoMixto(List<Unit> unidades, Limits limitesGeneral, Limits limitesBateria) {
        java.util.Map<String, java.util.UUID> idDeProveedor = new java.util.LinkedHashMap<>();
        for (Unit u : unidades) {
            if (u.grupo() != null) {
                idDeProveedor.computeIfAbsent(u.grupo(), g -> java.util.UUID.randomUUID());
            }
        }
        if (idDeProveedor.size() < 2) {
            return false;
        }
        List<com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity> compras = new ArrayList<>();
        java.util.Map<java.util.UUID, java.util.UUID> compraDeLinea = new java.util.HashMap<>();
        for (java.util.UUID id : idDeProveedor.values()) {
            // Un paquete de entrada por proveedor; su «línea» es él mismo.
            compras.add(com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity.builder()
                    .id(id).build());
            compraDeLinea.put(id, id);
        }
        List<GruposDeSalida.Bulto> bultos = new ArrayList<>();
        int numero = 1;
        for (Bin bin : reparte(unidades, limitesGeneral, limitesBateria)) {
            java.util.Map<java.util.UUID, Integer> porProveedor = new java.util.HashMap<>();
            for (Unit u : bin.units()) {
                if (u.grupo() != null) {
                    porProveedor.merge(idDeProveedor.get(u.grupo()), 1, Integer::sum);
                }
            }
            bultos.add(new GruposDeSalida.Bulto(numero, "B" + numero, porProveedor));
            numero++;
        }
        return GruposDeSalida.agrupa(compras, compraDeLinea, bultos).stream().anyMatch(GruposDeSalida.Grupo::mixto);
    }
}
