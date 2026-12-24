package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Bin;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Limits;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Unit;
import com.nx036.dropshipping.shipping.domain.enums.ParcelClass;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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
public final class SplitByClass {

    private SplitByClass() {
    }

    /** ¿El carrito mezcla las dos clases? Solo entonces tiene sentido un plan dividido. */
    public static boolean hasMix(List<Unit> unidades) {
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
        List<Unit> withBattery = new ArrayList<>();
        for (Unit u : unidades) {
            (u.withBattery() ? withBattery : generales).add(u);
        }
        List<Bin> parcels = new ArrayList<>();
        if (!generales.isEmpty()) {
            parcels.addAll(ParcelSplitter.split(generales, limitesGeneral));
        }
        if (!withBattery.isEmpty()) {
            parcels.addAll(ParcelSplitter.split(withBattery, limitesBateria));
        }
        return parcels;
    }

    /** La clase de un bulto: con batería si lleva alguna unidad que la tenga. */
    public static ParcelClass classOf(Bin parcel) {
        return classOf(parcel.spec().withBattery());
    }

    /** La clase de un bulto según lleve o no batería. */
    public static ParcelClass classOf(boolean withBattery) {
        return withBattery ? ParcelClass.BATERIA : ParcelClass.GENERAL;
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
     * <p>Es la misma regla con la que se forman los pedidos de almacén ({@link DisjointSets}), con un paquete de entrada por
     * proveedor ({@code Unit.group}). Las unidades sin proveedor no cuentan.
     */
    public static boolean leaveOrderMixed(List<Unit> unidades, Limits limitesGeneral, Limits limitesBateria) {
        Map<String, Integer> suppliers = new LinkedHashMap<>();
        unidades.stream().map(Unit::group).filter(Objects::nonNull)
                .forEach(g -> suppliers.putIfAbsent(g, suppliers.size()));
        if (suppliers.size() < 2) {
            return false;
        }
        List<Bin> parcels = reparte(unidades, limitesGeneral, limitesBateria);
        DisjointSets links = new DisjointSets(suppliers.size() + parcels.size());
        for (int b = 0; b < parcels.size(); b++) {
            for (Unit u : parcels.get(b).units()) {
                if (u.group() != null) {
                    links.join(suppliers.size() + b, suppliers.get(u.group()));
                }
            }
        }
        // Por cada conjunto ligado: cuántos proveedores y cuántos bultos.
        Map<Integer, int[]> linked = new HashMap<>();
        for (int node = 0; node < suppliers.size() + parcels.size(); node++) {
            linked.computeIfAbsent(links.root(node), r -> new int[2])[node < suppliers.size() ? 0 : 1]++;
        }
        return linked.values().stream().anyMatch(c -> c[0] > 1 && c[1] > 1);
    }
}
