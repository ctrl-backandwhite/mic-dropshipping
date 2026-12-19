package com.nexaplatform.dropshipping.application.service;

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
public final class ValorDeclaradoDelPedido {

    private ValorDeclaradoDelPedido() {
    }

    /**
     * Una unidad física dentro de un bulto.
     *
     * @param clave la línea de declaración (partida + descripción + origen), la misma que cuenta los derechos
     */
    public record Unidad(int pesoGramos, int valorCents, String clave) {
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
    public record Entrada(List<List<Unidad>> bultos, List<Integer> tarifasCents, int descuentoCents,
            int porteCobradoCents, int arancelCobradoCents, boolean conAnadidos) {
    }

    /** Una línea de declaración de un bulto: cuántas unidades, cuánto vale en total y a cuánto sale cada una. */
    public record Linea(String clave, int cantidad, long totalCents, long unitarioCents) {

        /** Lo que se declara de verdad: el unitario redondeado hacia arriba por las unidades. */
        public long declaradoCents() {
            return unitarioCents * cantidad;
        }
    }

    /** El reparto de un bulto. */
    public record Bulto(List<Linea> lineas) {

        /** Valor declarado del bulto: la suma de lo que declara cada línea. */
        public long valorCents() {
            return lineas.stream().mapToLong(Linea::declaradoCents).sum();
        }

        /** La línea de esa clave, o {@code null} si el bulto no la lleva. */
        public Linea de(String clave) {
            return lineas.stream().filter(l -> l.clave().equals(clave)).findFirst().orElse(null);
        }
    }

    /** Porte y arancel realmente cobrados. */
    public record Cobrados(int porteCents, int arancelCents) {
    }

    /**
     * Los dos conceptos cobrados de un pedido. Los pedidos nuevos los traen guardados; en uno anterior a la
     * v210 se derivan: el arancel es el menor entre los derechos guardados y el envío cobrado (la subvención
     * pudo llevarse parte) y el porte es el resto del envío.
     */
    public static Cobrados cobrados(Integer porteGuardado, Integer arancelGuardado, int shippingCents,
            int customsDutyCents) {
        if (porteGuardado != null && arancelGuardado != null) {
            return new Cobrados(Math.max(0, porteGuardado), Math.max(0, arancelGuardado));
        }
        int envio = Math.max(0, shippingCents);
        int arancel = Math.min(Math.max(0, customsDutyCents), envio);
        return new Cobrados(envio - arancel, arancel);
    }

    /** Reparte el valor declarado del pedido entre sus bultos y líneas. */
    public static List<Bulto> reparte(Entrada entrada) {
        List<List<Unidad>> bultos = entrada.bultos();
        if (bultos == null || bultos.isEmpty()) {
            return List.of();
        }
        long[][] neto = mercanciaNeta(bultos, entrada.descuentoCents());

        // Claves de cada bulto por orden de aparición, con la mercancía neta y las unidades de cada una.
        List<Map<String, long[]>> porBulto = new ArrayList<>();
        for (int b = 0; b < bultos.size(); b++) {
            Map<String, long[]> claves = new LinkedHashMap<>();
            for (int i = 0; i < bultos.get(b).size(); i++) {
                long[] acumulado = claves.computeIfAbsent(bultos.get(b).get(i).clave(), k -> new long[2]);
                acumulado[0] += neto[b][i];
                acumulado[1]++;
            }
            porBulto.add(claves);
        }

        long[][] derechos = new long[bultos.size()][];
        long[] porte = new long[bultos.size()];
        for (int b = 0; b < bultos.size(); b++) {
            derechos[b] = new long[porBulto.get(b).size()];
        }
        if (entrada.conAnadidos()) {
            repartePartes(entrada.arancelCobradoCents(), porBulto, derechos);
            long[] pesos = pesosDelPorte(bultos, entrada.tarifasCents());
            porte = reparteProporcional(Math.max(0, entrada.porteCobradoCents()), pesos);
        }

        List<Bulto> out = new ArrayList<>();
        for (int b = 0; b < bultos.size(); b++) {
            Map<String, long[]> claves = porBulto.get(b);
            long[] mercancia = claves.values().stream().mapToLong(v -> v[0]).toArray();
            long[] porteDeLineas = reparteProporcional(porte[b], mercancia);
            List<Linea> lineas = new ArrayList<>();
            int n = 0;
            for (Map.Entry<String, long[]> e : claves.entrySet()) {
                long total = e.getValue()[0] + derechos[b][n] + porteDeLineas[n];
                int cantidad = (int) e.getValue()[1];
                lineas.add(new Linea(e.getKey(), cantidad, total, techo(total, cantidad)));
                n++;
            }
            out.add(new Bulto(List.copyOf(lineas)));
        }
        return out;
    }

    /**
     * Las unidades con su valor NETO: el precio de cada una menos la parte que le toca del descuento TOTAL del pedido
     * (cupón o referido más el descuento por la compra), por el mismo resto mayor que usa la declaración
     * ({@link #mercanciaNeta}).
     *
     * <p>Es el ayudante único de lo que hay que medir en neto: el umbral de 150 EUR por bulto del derecho fijo, el tope de
     * valor del contrato del transportista y el tope de valor declarado se miden sobre lo que el comprador PAGA por la
     * mercancía, no sobre el precio de lista (decisión del titular, 19-dic-2026). Con él, {@code Unit.valueCents},
     * {@code Bin.valueCents} y {@code DutyParcel.valueCents} son netos en todas partes y nadie vuelve a restar el
     * descuento: quien reciba estas unidades pasa descuento 0 a lo que descuenta por su cuenta.
     *
     * <p>El descuento nunca pasa de la mercancía (el valor no queda negativo). Sin descuento devuelve la misma lista.
     */
    public static List<ParcelSplitter.Unit> unidadesNetas(List<ParcelSplitter.Unit> unidades, int descuentoCents) {
        if (unidades == null || unidades.isEmpty() || descuentoCents <= 0) {
            return unidades;
        }
        long[] valores = unidades.stream().mapToLong(u -> Math.max(0, u.valueCents())).toArray();
        long total = Arrays.stream(valores).sum();
        long[] descuentos = reparteProporcional(Math.min(descuentoCents, total), valores);
        List<ParcelSplitter.Unit> netas = new ArrayList<>(unidades.size());
        for (int i = 0; i < valores.length; i++) {
            ParcelSplitter.Unit u = unidades.get(i);
            netas.add(new ParcelSplitter.Unit(u.lineIndex(), u.weightGrams(), (int) (valores[i] - descuentos[i]),
                    u.lengthMm(), u.widthMm(), u.heightMm(), u.withBattery(), u.grupo(), u.clave()));
        }
        return netas;
    }

    /** Valor neto de cada unidad: su valor menos la parte del descuento que le toca, por resto mayor. */
    private static long[][] mercanciaNeta(List<List<Unidad>> bultos, int descuentoCents) {
        int unidades = bultos.stream().mapToInt(List::size).sum();
        long[] valores = new long[unidades];
        int k = 0;
        for (List<Unidad> bulto : bultos) {
            for (Unidad u : bulto) {
                valores[k++] = Math.max(0, u.valorCents());
            }
        }
        long total = Arrays.stream(valores).sum();
        long[] descuentos = reparteProporcional(Math.min(Math.max(0, descuentoCents), total), valores);
        long[][] neto = new long[bultos.size()][];
        k = 0;
        for (int b = 0; b < bultos.size(); b++) {
            neto[b] = new long[bultos.get(b).size()];
            for (int i = 0; i < neto[b].length; i++, k++) {
                neto[b][i] = valores[k] - descuentos[k];
            }
        }
        return neto;
    }

    /** Los derechos, a partes iguales entre todas las partidas (una por clave y bulto). */
    private static void repartePartes(int arancelCents, List<Map<String, long[]>> porBulto, long[][] derechos) {
        int partidas = porBulto.stream().mapToInt(Map::size).sum();
        if (partidas == 0 || arancelCents <= 0) {
            return;
        }
        long base = arancelCents / partidas;
        long resto = arancelCents % partidas;
        int visto = 0;
        for (int b = 0; b < derechos.length; b++) {
            for (int n = 0; n < derechos[b].length; n++, visto++) {
                derechos[b][n] = base + (visto < resto ? 1 : 0);
            }
        }
    }

    /** Pesos con los que se reparte el porte: las tarifas si están todas, y si no el peso de cada bulto. */
    private static long[] pesosDelPorte(List<List<Unidad>> bultos, List<Integer> tarifas) {
        boolean hayTarifas = tarifas != null && tarifas.size() == bultos.size()
                && tarifas.stream().allMatch(t -> t != null && t > 0);
        long[] pesos = new long[bultos.size()];
        for (int b = 0; b < pesos.length; b++) {
            pesos[b] = hayTarifas ? tarifas.get(b) : bultos.get(b).stream().mapToLong(Unidad::pesoGramos).sum();
        }
        return pesos;
    }

    /**
     * Reparte {@code total} céntimos en proporción a {@code pesos} por el método del resto mayor: cada parte
     * recibe su suelo y los céntimos que sobran van a las de mayor fracción (a igualdad, las primeras).
     * Sin pesos útiles (todos cero) reparte a partes iguales.
     */
    static long[] reparteProporcional(long total, long[] pesos) {
        long[] partes = new long[pesos.length];
        if (pesos.length == 0 || total <= 0) {
            return partes;
        }
        long[] base = Arrays.stream(pesos).map(p -> Math.max(0, p)).toArray();
        long suma = Arrays.stream(base).sum();
        if (suma == 0) {
            Arrays.fill(base, 1);
            suma = base.length;
        }
        long repartido = 0;
        long[] fraccion = new long[base.length];
        for (int i = 0; i < base.length; i++) {
            partes[i] = Math.multiplyExact(total, base[i]) / suma;
            fraccion[i] = Math.multiplyExact(total, base[i]) % suma;
            repartido += partes[i];
        }
        long sobran = total - repartido;
        Integer[] orden = new Integer[base.length];
        Arrays.setAll(orden, i -> i);
        Arrays.sort(orden, Comparator.comparingLong((Integer i) -> fraccion[i]).reversed());
        for (int j = 0; j < sobran; j++) {
            partes[orden[j]]++;
        }
        return partes;
    }

    /** División entera redondeada hacia arriba; cero unidades = cero. */
    private static long techo(long total, int cantidad) {
        return cantidad <= 0 ? 0 : Math.ceilDiv(total, (long) cantidad);
    }
}
