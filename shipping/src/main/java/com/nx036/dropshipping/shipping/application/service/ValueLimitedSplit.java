package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Bin;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Limits;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Unit;

import java.util.List;

/**
 * El reparto en bultos de unas unidades concretas, que se puede repetir con otro límite de valor por bulto. Los demás
 * límites (peso, unidades, proveedor y clase) son siempre los del canal.
 */
@FunctionalInterface
public interface ValueLimitedSplit {

    /** @param maxValueCents mercancía máxima por bulto; {@code <= 0} = sin más límite que los del canal */
    List<Bin> withMaxValue(int maxValueCents);

    /** El reparto que solo mira los límites físicos del canal. */
    default List<Bin> byWeight() {
        return withMaxValue(0);
    }

    /** Todo por un canal. */
    static ValueLimitedSplit of(List<Unit> units, Limits limits) {
        return maxValue -> ParcelSplitter.split(units, limits.withMaxValue(maxValue));
    }

    /** Cada clase de mercancía por su canal ({@link SplitByClass}). */
    static ValueLimitedSplit byClass(List<Unit> units, Limits general, Limits battery) {
        return maxValue -> SplitByClass.allocate(units, general.withMaxValue(maxValue), battery.withMaxValue(maxValue));
    }
}
