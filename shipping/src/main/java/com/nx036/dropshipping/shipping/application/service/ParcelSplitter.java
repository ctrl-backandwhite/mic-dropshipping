package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.shipping.application.port.ShippingCarrier.ParcelSpec;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reparte las líneas de un pedido en los bultos necesarios para que cada uno quepa en el canal del
 * transportista.
 *
 * <p>Cada producto logístico impone un peso y un valor declarado máximos —el canal BPA contratado rechaza
 * más de 2 kg o más de 155 $— así que un carrito grande no viaja en un solo paquete. Este repartidor decide
 * cuántos bultos hacen falta y qué unidades van en cada uno; después, cada bulto se da de alta como una
 * guía independiente.
 *
 * <p>Aquí solo cuentan los límites que se le pasan. Partir además por VALOR lo decide quien llama: el tope declarado del
 * transportista ({@link SplitByDeclaredCap}) y, en los destinos con {@code OverThresholdPolicy.SPLIT}, la franquicia. Lo
 * segundo lo decidió el titular para la UE el 29-dic-2026, informado de que la aduana puede sumar los envíos divididos a
 * propósito; volver a {@code BLOCK} en {@code country_customs_rule} lo deshace.
 *
 * <p>El algoritmo es un empaquetado <i>first-fit</i> sobre las unidades ordenadas de más pesada a menos:
 * es el que menos bultos genera de los simples, y menos bultos es menos coste de envío. Una unidad que
 * por sí sola excede el límite viaja igualmente sola —no se puede partir un artículo—, y se registra
 * para que se vea que ese producto no encaja en el canal contratado.
 */
@Slf4j
public final class ParcelSplitter {

    private ParcelSplitter() {
    }

    /**
     * Una unidad suelta a colocar: de qué línea viene, cuánto pesa y cuánto declara.
     *
     * @param grupo el PAQUETE DE ENTRADA al almacén al que pertenece (hoy, el proveedor). El almacén sabe
     *              dividir un paquete en varias guías o juntar varios paquetes enteros en una, pero no
     *              mezclar un trozo de un paquete con otro: el reparto lo respeta. Nulo = sin grupo.
     * @param key la línea de declaración (partida + descripción + origen): cada clave distinta dentro de
     *              un bulto paga su derecho en la UE, así que el reparto procura juntar las iguales.
     */
    public record Unit(int lineIndex, int weightGrams, int valueCents, int lengthMm, int widthMm, int heightMm,
            boolean withBattery, String group, String key) {

        /** Unidad sin grupo ni clave: la de los llamantes que solo reparten por peso, valor y unidades. */
        public Unit(int lineIndex, int weightGrams, int valueCents, int lengthMm, int widthMm, int heightMm,
                boolean withBattery) {
            this(lineIndex, weightGrams, valueCents, lengthMm, widthMm, heightMm, withBattery, null, null);
        }
    }

    /** Un bulto ya formado: sus unidades y el {@link ParcelSpec} con el que se cotiza y se despacha. */
    public record Bin(List<Unit> units, ParcelSpec spec, int valueCents) {

        /** Cuántas unidades de una línea del pedido caen en este bulto. */
        public int quantityOfLine(int lineIndex) {
            return (int) units.stream().filter(u -> u.lineIndex() == lineIndex).count();
        }
    }

    /**
     * Límites del canal. Un valor {@code <= 0} significa "sin límite", que es el comportamiento cuando no
     * se ha configurado nada: entonces todo viaja en un solo bulto, como antes.
     *
     * @param volumetricDivisor divisor del peso volumétrico (mm³ por gramo). {@code 0} = el volumen no limita.
     * @param maxBillableGrams  peso FACTURABLE máximo del bulto (el mayor del real y del volumétrico): hasta dónde
     *                          tarifa el transportista en ese destino. {@code 0} = el mismo que el peso real.
     */
    public record Limits(int maxWeightGrams, int maxValueCents, int maxUnitsPerParcel, boolean respectsGroup,
            int volumetricDivisor, int maxBillableGrams) {

        /** Sin volumétrico: solo cuenta el peso real. */
        public Limits(int maxWeightGrams, int maxValueCents, int maxUnitsPerParcel, boolean respectsGroup) {
            this(maxWeightGrams, maxValueCents, maxUnitsPerParcel, respectsGroup, 0, 0);
        }

        /** Con la restricción del almacén: no se mezcla un trozo de un paquete de entrada con otro. */
        public Limits(int maxWeightGrams, int maxValueCents, int maxUnitsPerParcel) {
            this(maxWeightGrams, maxValueCents, maxUnitsPerParcel, true, 0, 0);
        }

        /** Los mismos límites contando el volumen con ese divisor, sin pasar del peso máximo (0 = sin volumétrico). */
        public Limits withDivisor(int divisor) {
            return withVolume(divisor, 0);
        }

        /** Los mismos límites contando el volumen con ese divisor hasta ese peso facturable (0 = el peso máximo). */
        public Limits withVolume(int divisor, int maxBillable) {
            return new Limits(maxWeightGrams, maxValueCents, maxUnitsPerParcel, respectsGroup, Math.max(0, divisor),
                    Math.max(0, maxBillable));
        }

        /** El peso facturable máximo, que nunca es menor que el real. */
        int maxBillable() {
            return Math.max(maxWeightGrams, maxBillableGrams);
        }

        /** Los mismos límites con ese valor por bulto, si es más estricto que el que ya hay; {@code <= 0} = sin cambios. */
        public Limits withMaxValue(int cents) {
            if (cents <= 0 || maxValueCents > 0 && maxValueCents <= cents) {
                return this;
            }
            return new Limits(maxWeightGrams, cents, maxUnitsPerParcel, respectsGroup, volumetricDivisor,
                    maxBillableGrams);
        }

        public boolean unlimited() {
            return maxWeightGrams <= 0 && maxValueCents <= 0 && maxUnitsPerParcel <= 0;
        }
    }

    /**
     * Reparte las unidades en bultos que respeten los límites. Devuelve siempre al menos un bulto (aunque
     * el pedido esté vacío) para que el flujo de creación de envío no tenga que tratar el caso especial.
     *
     * <p>Con {@link Limits#respectsGroup()} (lo normal), cada grupo —el paquete de entrada al almacén— que no
     * cabe en un bulto se divide en bultos SOLO suyos, y los grupos que caben se juntan ENTEROS. Es lo que el
     * almacén de YunExpress sabe hacer hoy: un paquete → varias guías, o varios paquetes → una guía.
     *
     * <p>Entre dos repartos válidos gana el de menos bultos (cada uno paga su registro) y, a igualdad, el de
     * menos líneas de declaración (cada partida distinta dentro de un bulto paga su derecho en la UE).
     */
    public static List<Bin> split(List<Unit> units, Limits limits) {
        if (units.isEmpty()) {
            return List.of(new Bin(List.of(), ParcelSpec.ofWeight(1), 0));
        }
        if (limits.unlimited()) {
            return List.of(toBin(new ArrayList<>(units)));
        }
        Map<String, List<Unit>> groups = new LinkedHashMap<>();
        for (Unit u : units) {
            groups.computeIfAbsent(u.group() == null ? "" : u.group(), k -> new ArrayList<>()).add(u);
        }
        List<List<Unit>> bins = new ArrayList<>();
        if (!limits.respectsGroup() || groups.size() == 1) {
            bins.addAll(bestSplit(units, limits));
        } else {
            List<List<Unit>> integers = new ArrayList<>();
            for (List<Unit> group : groups.values()) {
                if (fitsWhole(List.of(), group, limits)) {
                    integers.add(group);
                } else {
                    bins.addAll(bestSplit(group, limits));
                }
            }
            bins.addAll(mergeGroups(integers, limits));
        }
        return bins.stream().map(ParcelSplitter::toBin).toList();
    }

    /** El mejor de dos repartos por peso: el de siempre y el que junta las partidas iguales. */
    private static List<List<Unit>> bestSplit(List<Unit> units, Limits limits) {
        List<List<Unit>> byWeight = firstThatFits(units, limits, false);
        List<List<Unit>> byTariffLine = firstThatFits(units, limits, true);
        if (byTariffLine.size() != byWeight.size()) {
            return byTariffLine.size() < byWeight.size() ? byTariffLine : byWeight;
        }
        return lines(byTariffLine) < lines(byWeight) ? byTariffLine : byWeight;
    }

    /**
     * First-fit decreciente por peso. Con {@code afinidad}, entre los bultos donde cabe se prefiere uno que
     * ya lleve la misma partida; sin ella, el primero donde quepa.
     */
    private static List<List<Unit>> firstThatFits(List<Unit> units, Limits limits, boolean affinity) {
        List<Unit> ordered = affinity ? byTariffLineBlocks(units) : new ArrayList<>(units);
        if (!affinity) {
            ordered.sort(Comparator.comparingInt(Unit::weightGrams).reversed());
        }
        List<List<Unit>> bins = new ArrayList<>();
        for (Unit unit : ordered) {
            List<Unit> target = null;
            for (List<Unit> bin : bins) {
                if (fits(bin, unit, limits) && (target == null
                        || affinity && !sharesTariffLine(target, unit) && sharesTariffLine(bin, unit))) {
                    target = bin;
                    if (!affinity || sharesTariffLine(bin, unit)) {
                        break;
                    }
                }
            }
            if (target == null) {
                target = new ArrayList<>();
                bins.add(target);
                if (tooHeavyAlone(unit, limits)) {
                    // No se puede partir un artículo: viaja solo aunque no cumpla. Que quede constancia,
                    // porque significa que ese producto no encaja en el canal contratado.
                    log.warn("::> [FULFILLMENT] Unidad de la línea {} excede por sí sola el peso del canal (peso={} g)",
                            unit.lineIndex(), unit.weightGrams());
                }
            }
            target.add(unit);
        }
        return bins;
    }

    /**
     * Las unidades agrupadas por partida —los bloques más pesados primero, y dentro de cada bloque de más
     * pesada a menos—: así una partida llena su bulto antes de que otra se cuele en él.
     */
    private static List<Unit> byTariffLineBlocks(List<Unit> units) {
        Map<String, List<Unit>> blocks = new LinkedHashMap<>();
        for (Unit u : units) {
            blocks.computeIfAbsent(u.key() == null ? "" : u.key(), k -> new ArrayList<>()).add(u);
        }
        List<List<Unit>> sorted = new ArrayList<>(blocks.values());
        sorted.sort(Comparator.comparingInt((List<Unit> b) -> sum(b, Unit::weightGrams)).reversed());
        List<Unit> out = new ArrayList<>(units.size());
        for (List<Unit> block : sorted) {
            List<Unit> copy = new ArrayList<>(block);
            copy.sort(Comparator.comparingInt(Unit::weightGrams).reversed());
            out.addAll(copy);
        }
        return out;
    }

    /**
     * Junta grupos ENTEROS en bultos, de más pesado a menos; entre los bultos donde cabe un grupo se prefiere
     * el que ya comparte alguna partida con él.
     */
    private static List<List<Unit>> mergeGroups(List<List<Unit>> groups, Limits limits) {
        List<List<Unit>> sorted = new ArrayList<>(groups);
        sorted.sort(Comparator.comparingInt((List<Unit> g) -> sum(g, Unit::weightGrams)).reversed());
        List<List<Unit>> bins = new ArrayList<>();
        for (List<Unit> group : sorted) {
            List<Unit> target = null;
            for (List<Unit> bin : bins) {
                if (fitsWhole(bin, group, limits)) {
                    if (group.stream().anyMatch(u -> sharesTariffLine(bin, u))) {
                        target = bin;
                        break;
                    }
                    if (target == null) {
                        target = bin;
                    }
                }
            }
            if (target == null) {
                target = new ArrayList<>();
                bins.add(target);
            }
            target.addAll(group);
        }
        return bins;
    }

    /** ¿Cabe el grupo entero en el bulto sin pasarse de ningún límite? */
    private static boolean fitsWhole(List<Unit> bin, List<Unit> group, Limits limits) {
        if (limits.maxUnitsPerParcel() > 0 && bin.size() + group.size() > limits.maxUnitsPerParcel()) {
            return false;
        }
        if (!admitsWeight(bin, group, limits)) {
            return false;
        }
        return limits.maxValueCents() <= 0
                || sum(bin, Unit::valueCents) + sum(group, Unit::valueCents) <= limits.maxValueCents();
    }

    private static boolean sharesTariffLine(List<Unit> bin, Unit unit) {
        return unit.key() != null && bin.stream().anyMatch(u -> unit.key().equals(u.key()));
    }

    /** Líneas de declaración del reparto: partidas distintas sumadas bulto a bulto. */
    private static int lines(List<List<Unit>> bins) {
        return bins.stream().mapToInt(b -> (int) b.stream().map(u -> u.key() == null ? "" : u.key()).distinct().count())
                .sum();
    }

    /** ¿Cabe la unidad en el bulto sin pasarse de ningún límite? */
    private static boolean fits(List<Unit> bin, Unit unit, Limits limits) {
        if (limits.maxUnitsPerParcel() > 0 && bin.size() + 1 > limits.maxUnitsPerParcel()) {
            return false;
        }
        if (!admitsWeight(bin, List.of(unit), limits)) {
            return false;
        }
        return limits.maxValueCents() <= 0 || sum(bin, Unit::valueCents) + unit.valueCents() <= limits.maxValueCents();
    }

    /** ¿Caben juntas por peso real y por volumen? Los dos límites son distintos: 2 kg reales pueden facturar más. */
    private static boolean admitsWeight(List<Unit> bin, List<Unit> others, Limits limits) {
        if (limits.maxWeightGrams() <= 0) {
            return true;
        }
        long real = realWeight(bin) + realWeight(others);
        return real <= limits.maxWeightGrams()
                && volumetricWeight(bin, others, limits.volumetricDivisor()) <= limits.maxBillable();
    }

    /** ¿Se parte ese conjunto de unidades por peso o por volumen? */
    public static boolean exceedsWeight(List<Unit> units, Limits limits) {
        return !admitsWeight(units, List.of(), limits);
    }

    private static long realWeight(List<Unit> units) {
        long grams = 0;
        for (Unit unit : units) {
            grams += unit.weightGrams();
        }
        return grams;
    }

    /**
     * El peso que el transportista TARIFA para un bulto formado por esas unidades: el mayor entre el peso
     * real y el volumétrico, en gramos, con las medidas de {@link ParcelBox}. Con {@code divisor <= 0} no hay
     * volumétrico y devuelve el peso real.
     */
    public static int billableWeight(List<Unit> bin, List<Unit> others, int divisor) {
        return (int) Math.min(Integer.MAX_VALUE,
                Math.max(realWeight(bin) + realWeight(others), volumetricWeight(bin, others, divisor)));
    }

    private static long volumetricWeight(List<Unit> bin, List<Unit> others, int divisor) {
        if (divisor <= 0) {
            return 0;
        }
        ParcelBox box = new ParcelBox();
        for (Unit unit : bin) {
            box.add(unit);
        }
        for (Unit unit : others) {
            box.add(unit);
        }
        return box.volumetricGrams(divisor);
    }

    /** ¿La unidad se pasa ella sola? Entonces ningún reparto la va a acomodar. */
    private static boolean tooHeavyAlone(Unit unit, Limits limits) {
        return exceedsWeight(List.of(unit), limits);
    }

    private static int sum(List<Unit> bin, java.util.function.ToIntFunction<Unit> field) {
        return bin.stream().mapToInt(field).sum();
    }

    /**
     * Convierte las unidades de un bulto en su {@link ParcelSpec}: pesos y valores se suman, y las
     * medidas son las de {@link ParcelBox}.
     */
    private static Bin toBin(List<Unit> units) {
        return binOf(units);
    }

    /** Un bulto formado con exactamente esas unidades (lo usa el reparto por tope de valor declarado). */
    public static Bin binOf(List<Unit> units) {
        int weight = 0;
        int value = 0;
        boolean battery = false;
        ParcelBox box = new ParcelBox();
        for (Unit unit : units) {
            weight += unit.weightGrams();
            value += unit.valueCents();
            box.add(unit);
            battery |= unit.withBattery();
        }
        return new Bin(List.copyOf(units),
                new ParcelSpec(Math.max(1, weight), box.lengthMm(), box.widthMm(), box.heightMm(), battery), value);
    }
}
