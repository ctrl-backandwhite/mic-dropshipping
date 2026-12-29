package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.common.api.exception.BusinessException;
import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.shipping.application.service.OrderDeclaredValue.Entry;
import com.nx036.dropshipping.shipping.application.service.ParcelSplitter.Bin;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/**
 * Reparte el pedido para que ningún bulto llegue, con lo que se le añade al declarar, al tope del transportista.
 *
 * <p>El transportista rechaza un paquete cuyo valor DECLARADO alcanza su tope (UE: el menor de 150 EUR y 155 USD; México:
 * 300 USD), y ese valor incluye el porte y los derechos cobrados ({@link OrderDeclaredValue}). Si algún bulto llega, se
 * vuelve a repartir TODO el pedido con un límite de mercancía por bulto, y se baja ese límite hasta que caben (29-dic-2026).
 * Antes se sacaba cada unidad sobrante a un bulto propio, y salían hasta siete de más, cada uno con su porte y su arancel.
 *
 * <p>El porte y el arancel dependen de cuántos bultos salen, y los bultos, de cuánto porte y arancel llevan. El checkout itera
 * bajando el límite, que nunca vuelve a subir ({@code CheckoutTotalsService}), y guarda en el pedido el límite con el que
 * cobró: la emisión de guías reparte con ESE límite y obtiene exactamente los mismos bultos.
 */
@Slf4j
public final class SplitByDeclaredCap {

    private SplitByDeclaredCap() {
    }

    /**
     * Los bultos y el límite de mercancía por bulto con el que salen; {@code maxValueCents} 0 = ningún límite, basta con el
     * reparto por peso.
     */
    public record Allocation(List<Bin> bins, int maxValueCents) {
    }

    /**
     * @param split               cómo se reparten las unidades, ya netas de descuento
     * @param maxValueCents       límite del que se parte: el que ya hizo falta antes, o 0
     * @param capCents            tope por bulto en céntimos USD (se rechaza a partir de él); {@code <= 0} = sin tope
     * @param chargedFreightCents porte total cobrado
     * @param chargedDutyCents    arancel total cobrado
     * @return el reparto con ese límite o con uno menor. Un artículo que él solo llega al tope sale en su propio bulto: no se
     *         puede partir y lo tiene que rechazar quien cobra ({@link #reaches})
     */
    public static Allocation applies(ValueLimitedSplit split, int maxValueCents, int capCents, int chargedFreightCents,
            int chargedDutyCents) {
        List<Bin> bins = split.withMaxValue(maxValueCents);
        int limit = maxValueCents;
        // Por encima del máximo de bultos el pedido ya se rechaza al cotizar: repartirlo otra vez solo gastaría tiempo.
        if (capCents <= 0 || bins.size() > FulfillmentRouter.MAX_PARCELS_PER_ORDER) {
            return new Allocation(bins, limit);
        }
        long goods = bins.stream().mapToLong(Bin::valueCents).sum();
        long units = bins.stream().mapToLong(b -> b.units().size()).sum();
        int rounds = 0;
        int fits = largestGoodsThatFit(bins, capCents, chargedFreightCents, chargedDutyCents);
        while (fits != NOTHING_TO_SPLIT) {
            // Primero el tope mismo: el porte y el arancel de un solo bulto grande se reparten entre los que salgan, y
            // reservarlos enteros para cada uno sacaba un bulto de más. Con un céntimo de límite cada artículo viaja solo:
            // es el reparto más fino y el bucle acaba ahí como mucho.
            limit = limit == 0 && largestGoods(bins) >= capCents ? capCents - 1 : Math.max(1, fits);
            // Se comprueba ANTES de repartir: miles de unidades en miles de bultos solo gastarían tiempo.
            if (Math.min(units, goods / limit) > FulfillmentRouter.MAX_PARCELS_PER_ORDER || ++rounds > MAX_ROUNDS) {
                throw new BusinessException(ErrorCode.SHIPPING_NOT_AVAILABLE);
            }
            bins = split.withMaxValue(limit);
            if (bins.size() > FulfillmentRouter.MAX_PARCELS_PER_ORDER) {
                // FALLA CERRADO: no se devuelve un reparto que el transportista rechazaría.
                throw new BusinessException(ErrorCode.SHIPPING_NOT_AVAILABLE);
            }
            fits = largestGoodsThatFit(bins, capCents, chargedFreightCents, chargedDutyCents);
        }
        if (limit != maxValueCents) {
            log.debug("Reparto por valor declarado: {} bulto(s) con {} céntimos de mercancía como mucho", bins.size(),
                    limit);
        }
        return new Allocation(bins, limit);
    }

    /** ¿Algún bulto, aunque lleve un solo artículo, llega declarado al tope? */
    public static boolean reaches(List<Bin> bins, int capCents, int chargedFreightCents, int chargedDutyCents) {
        return capCents > 0 && declared(bins, chargedFreightCents, chargedDutyCents).stream()
                .anyMatch(p -> p.valueCents() >= capCents);
    }

    private static final int NOTHING_TO_SPLIT = -1;
    /** Vueltas de sobra: 30.000 carritos simulados no pasaron de una decena. */
    private static final int MAX_ROUNDS = 50;

    /**
     * Cuánta mercancía cabe en los bultos que llegan al tope, descontado lo que se les añade. Es siempre menos de la que
     * llevan, así que cada vuelta baja el límite. {@link #NOTHING_TO_SPLIT} si ninguno con varios artículos llega.
     */
    private static int largestGoodsThatFit(List<Bin> bins, int cap, int freight, int duty) {
        List<OrderDeclaredValue.Parcel> declared = declared(bins, freight, duty);
        int fits = NOTHING_TO_SPLIT;
        for (int b = 0; b < bins.size(); b++) {
            Bin bin = bins.get(b);
            long value = declared.get(b).valueCents();
            if (hasSeveralPaidUnits(bin) && value >= cap) {
                long added = value - bin.valueCents();
                fits = Math.max(fits, (int) Math.max(0, cap - 1 - added));
            }
        }
        return fits;
    }

    private static int largestGoods(List<Bin> bins) {
        return bins.stream().mapToInt(Bin::valueCents).max().orElse(0);
    }

    /** Separar lo que no vale nada (un regalo) no baja el valor del bulto. */
    private static boolean hasSeveralPaidUnits(Bin bin) {
        return bin.units().stream().filter(u -> u.valueCents() > 0).limit(2).count() > 1;
    }

    private static List<OrderDeclaredValue.Parcel> declared(List<Bin> bins, int freight, int duty) {
        List<List<OrderDeclaredValue.Unit>> units = bins.stream()
                .map(bin -> bin.units().stream()
                        .map(u -> new OrderDeclaredValue.Unit(u.weightGrams(), u.valueCents(), u.key())).toList())
                .toList();
        return OrderDeclaredValue.allocate(new Entry(units, null, 0, freight, duty, true));
    }
}
