package com.nx036.dropshipping.shipping.application.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Qué valor se le declara al transportista, bulto a bulto y línea a línea (19-dic-2026).
 *
 * <p><b>Por qué no basta con declarar la mercancía.</b> YunExpress liquida el IVA de la UE (prepago V1) y el
 * 33,5 % de México SOLO sobre el valor declarado, mientras que al comprador se le cobra el impuesto sobre
 * lo que paga de verdad: mercancía neta de descuento + porte cobrado + derechos cobrados (5 EUR por partida
 * y bulto en la UE). Comprobado en el OMS el 19-dic-2026 con el pedido NX-1796735158-7081 (botas a España):
 * subtotal 7,95 $, envío 21,42 $, y YunExpress cobró el 21 % de 7,95 $ en lugar del de 29,37 $. La
 * diferencia la ponía el comercio.
 *
 * <p><b>La regla (decisión del titular, art. 78 de la Directiva del IVA).</b> El valor declarado es lo que
 * paga el comprador SIN el propio impuesto, repartido por bulto y por partida arancelaria:
 *
 * <ul>
 *   <li><b>Mercancía:</b> el descuento del pedido se prorratea entre las unidades por su valor; cada bulto
 *       lleva la mercancía neta de sus unidades.</li>
 *   <li><b>Derechos:</b> el arancel cobrado se reparte a partes iguales entre TODAS las partidas de todos
 *       los bultos (una partida = una clave dentro de un bulto), y cada partida lo suma a SU línea: es lo
 *       que la aduana liquida línea a línea.</li>
 *   <li><b>Porte:</b> el porte cobrado se reparte entre bultos en proporción a la tarifa de cada uno (la
 *       misma tabla con la que se cotizó) y, a falta de tarifa, por peso; dentro del bulto, entre sus
 *       líneas por su mercancía.</li>
 *   <li><b>Unitario:</b> total de la línea / unidades, REDONDEADO HACIA ARRIBA al céntimo. Nunca se declara
 *       menos de lo cobrado; el exceso es, como mucho, un céntimo por unidad.</li>
 * </ul>
 *
 * <p>Solo se añaden porte y derechos donde el transportista cobra sobre lo declarado ({@code conAnadidos}:
 * UE con V1 y México). En el resto se declara la mercancía neta de descuento.
 *
 * <p>Es una función pura: no lee base de datos ni configuración, y por eso la usan igual la emisión de guías
 * y el reparto del checkout. Todo en céntimos enteros y con el método del resto mayor, para que la suma de
 * las partes sea exactamente el total repartido.
 */
public final class OrderDeclaredValue {

    private OrderDeclaredValue() {
    }

    /**
     * Una unidad física dentro de un bulto.
     *
     * @param clave la línea de declaración (partida + descripción + origen), la misma que cuenta los derechos
     */
    public record Unit(int weightGrams, int valorCents, String clave) {
    }

    /**
     * Todo lo que hace falta para repartir.
     *
     * @param bultos            las unidades de cada bulto
     * @param tarifasCents      la tarifa de cada bulto, en el mismo orden; nulo, de otro tamaño o con algún
     *                          valor no positivo = se reparte el porte por peso
     * @param descuentoCents    descuento del pedido (cupón o referido), a prorratear entre las unidades
     * @param porteCobradoCents lo que se cobró de porte
     * @param arancelCobradoCents lo que se cobró de derechos y tasa de gestión
     * @param conAnadidos       si el transportista cobra sobre lo declarado (UE con V1, México)
     */
    public record Entry(List<List<Unit>> parcels, List<Integer> ratesCents, int discountCents, int chargedFreightCents,
            int chargedDutyCents, boolean withAdditions) {
    }

    /** Una línea de declaración de un bulto: cuántas unidades, cuánto vale en total y a cuánto sale cada una. */
    public record Linea(String clave, int quantity, long totalCents, long unitCents) {

        /** Lo que se declara de verdad: el unitario redondeado hacia arriba por las unidades. */
        public long declaredCents() {
            return unitCents * quantity;
        }
    }

    /** El reparto de un bulto. */
    public record Parcel(List<Linea> lineas) {

        /** Valor declarado del bulto: la suma de lo que declara cada línea. */
        public long valorCents() {
            return lineas.stream().mapToLong(Linea::declaredCents).sum();
        }

        /** La línea de esa clave, o {@code null} si el bulto no la lleva. */
        public Linea de(String clave) {
            return lineas.stream().filter(l -> l.clave().equals(clave)).findFirst().orElse(null);
        }
    }

    /** Porte y arancel realmente cobrados. */
    public record ChargedAmounts(int porteCents, int dutyCents) {
    }

    /**
     * Los dos conceptos cobrados de un pedido. Los pedidos nuevos los traen guardados; en uno anterior a la
     * v210 se derivan: el arancel es el menor entre los derechos guardados y el envío cobrado (la subvención
     * pudo llevarse parte) y el porte es el resto del envío.
     */
    public static ChargedAmounts charged(Integer storedFreight, Integer storedDuty, int shippingCents,
            int customsDutyCents) {
        if (storedFreight != null && storedDuty != null) {
            return new ChargedAmounts(Math.max(0, storedFreight), Math.max(0, storedDuty));
        }
        int envio = Math.max(0, shippingCents);
        int duty = Math.min(Math.max(0, customsDutyCents), envio);
        return new ChargedAmounts(envio - duty, duty);
    }

    /** Reparte el valor declarado del pedido entre sus bultos y líneas. */
    public static List<Parcel> reparte(Entry input) {
        List<List<Unit>> parcels = input.parcels();
        if (parcels == null || parcels.isEmpty()) {
            return List.of();
        }
        long[][] net = netGoods(parcels, input.discountCents());

        // Claves de cada bulto por orden de aparición, con la mercancía neta y las unidades de cada una.
        List<Map<String, long[]>> byParcel = new ArrayList<>();
        for (int b = 0; b < parcels.size(); b++) {
            Map<String, long[]> keys = new LinkedHashMap<>();
            for (int i = 0; i < parcels.get(b).size(); i++) {
                long[] accumulated = keys.computeIfAbsent(parcels.get(b).get(i).clave(), k -> new long[2]);
                accumulated[0] += net[b][i];
                accumulated[1]++;
            }
            byParcel.add(keys);
        }

        long[][] duties = new long[parcels.size()][];
        long[] porte = new long[parcels.size()];
        for (int b = 0; b < parcels.size(); b++) {
            duties[b] = new long[byParcel.get(b).size()];
        }
        if (input.withAdditions()) {
            splitParts(input.chargedDutyCents(), byParcel, duties);
            long[] pesos = freightWeights(parcels, input.ratesCents());
            porte = splitProportionally(Math.max(0, input.chargedFreightCents()), pesos);
        }

        List<Parcel> out = new ArrayList<>();
        for (int b = 0; b < parcels.size(); b++) {
            Map<String, long[]> keys = byParcel.get(b);
            long[] mercancia = keys.values().stream().mapToLong(v -> v[0]).toArray();
            long[] porteDeLineas = splitProportionally(porte[b], mercancia);
            List<Linea> lineas = new ArrayList<>();
            int n = 0;
            for (Map.Entry<String, long[]> e : keys.entrySet()) {
                long total = e.getValue()[0] + duties[b][n] + porteDeLineas[n];
                int quantity = (int) e.getValue()[1];
                lineas.add(new Linea(e.getKey(), quantity, total, ceiling(total, quantity)));
                n++;
            }
            out.add(new Parcel(List.copyOf(lineas)));
        }
        return out;
    }

    /**
     * Las unidades con su valor NETO: el precio de cada una menos la parte que le toca del descuento TOTAL del pedido
     * (cupón o referido más el descuento por la compra), por el mismo resto mayor que usa la declaración
     * ({@link #netGoods}).
     *
     * <p>Es el ayudante único de lo que hay que medir en neto: el umbral de 150 EUR por bulto del derecho fijo, el tope de
     * valor del contrato del transportista y el tope de valor declarado se miden sobre lo que el comprador PAGA por la
     * mercancía, no sobre el precio de lista (decisión del titular, 19-dic-2026). Con él, {@code Unit.valueCents},
     * {@code Bin.valueCents} y {@code DutyParcel.valueCents} son netos en todas partes y nadie vuelve a restar el
     * descuento: quien reciba estas unidades pasa descuento 0 a lo que descuenta por su cuenta.
     *
     * <p>El descuento nunca pasa de la mercancía (el valor no queda negativo). Sin descuento devuelve la misma lista.
     */
    public static List<ParcelSplitter.Unit> netUnits(List<ParcelSplitter.Unit> unidades, int discountCents) {
        if (unidades == null || unidades.isEmpty() || discountCents <= 0) {
            return unidades;
        }
        long[] values = unidades.stream().mapToLong(u -> Math.max(0, u.valueCents())).toArray();
        long total = Arrays.stream(values).sum();
        long[] discounts = splitProportionally(Math.min(discountCents, total), values);
        List<ParcelSplitter.Unit> netUnits = new ArrayList<>(unidades.size());
        for (int i = 0; i < values.length; i++) {
            ParcelSplitter.Unit u = unidades.get(i);
            netUnits.add(new ParcelSplitter.Unit(u.lineIndex(), u.weightGrams(), (int) (values[i] - discounts[i]),
                    u.lengthMm(), u.widthMm(), u.heightMm(), u.withBattery(), u.group(), u.clave()));
        }
        return netUnits;
    }

    /** Valor neto de cada unidad: su valor menos la parte del descuento que le toca, por resto mayor. */
    private static long[][] netGoods(List<List<Unit>> parcels, int discountCents) {
        int unidades = parcels.stream().mapToInt(List::size).sum();
        long[] values = new long[unidades];
        int k = 0;
        for (List<Unit> parcel : parcels) {
            for (Unit u : parcel) {
                values[k++] = Math.max(0, u.valorCents());
            }
        }
        long total = Arrays.stream(values).sum();
        long[] discounts = splitProportionally(Math.min(Math.max(0, discountCents), total), values);
        long[][] net = new long[parcels.size()][];
        k = 0;
        for (int b = 0; b < parcels.size(); b++) {
            net[b] = new long[parcels.get(b).size()];
            for (int i = 0; i < net[b].length; i++, k++) {
                net[b][i] = values[k] - discounts[k];
            }
        }
        return net;
    }

    /** Los derechos, a partes iguales entre todas las partidas (una por clave y bulto). */
    private static void splitParts(int dutyCents, List<Map<String, long[]>> byParcel, long[][] duties) {
        int tariffLines = byParcel.stream().mapToInt(Map::size).sum();
        if (tariffLines == 0 || dutyCents <= 0) {
            return;
        }
        long base = dutyCents / tariffLines;
        long rest = dutyCents % tariffLines;
        int seen = 0;
        for (int b = 0; b < duties.length; b++) {
            for (int n = 0; n < duties[b].length; n++, seen++) {
                duties[b][n] = base + (seen < rest ? 1 : 0);
            }
        }
    }

    /** Pesos con los que se reparte el porte: las tarifas si están todas, y si no el peso de cada bulto. */
    private static long[] freightWeights(List<List<Unit>> parcels, List<Integer> rates) {
        boolean hasRates = rates != null && rates.size() == parcels.size()
                && rates.stream().allMatch(t -> t != null && t > 0);
        long[] pesos = new long[parcels.size()];
        for (int b = 0; b < pesos.length; b++) {
            pesos[b] = hasRates ? rates.get(b) : parcels.get(b).stream().mapToLong(Unit::weightGrams).sum();
        }
        return pesos;
    }

    /**
     * Reparte {@code total} céntimos en proporción a {@code pesos} por el método del resto mayor: cada parte
     * recibe su suelo y los céntimos que sobran van a las de mayor fracción (a igualdad, las primeras).
     * Sin pesos útiles (todos cero) reparte a partes iguales.
     */
    public static long[] splitProportionally(long total, long[] pesos) {
        long[] parts = new long[pesos.length];
        if (pesos.length == 0 || total <= 0) {
            return parts;
        }
        long[] base = Arrays.stream(pesos).map(p -> Math.max(0, p)).toArray();
        long sum = Arrays.stream(base).sum();
        if (sum == 0) {
            Arrays.fill(base, 1);
            sum = base.length;
        }
        long repartido = 0;
        long[] fraccion = new long[base.length];
        for (int i = 0; i < base.length; i++) {
            parts[i] = Math.multiplyExact(total, base[i]) / sum;
            fraccion[i] = Math.multiplyExact(total, base[i]) % sum;
            repartido += parts[i];
        }
        long sobran = total - repartido;
        Integer[] order = new Integer[base.length];
        Arrays.setAll(order, i -> i);
        Arrays.sort(order, Comparator.comparingLong((Integer i) -> fraccion[i]).reversed());
        for (int j = 0; j < sobran; j++) {
            parts[order[j]]++;
        }
        return parts;
    }

    /** División entera redondeada hacia arriba; cero unidades = cero. */
    private static long ceiling(long total, int quantity) {
        return quantity <= 0 ? 0 : Math.ceilDiv(total, (long) quantity);
    }
}
