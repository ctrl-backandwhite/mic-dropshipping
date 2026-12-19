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
}
