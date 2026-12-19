package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider.ParcelSpec;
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
 * <p><b>El reparto es SOLO por límites físicos del canal.</b> Nunca se parte para que cada envío quede
 * por debajo del umbral de minimis del destino: eso es fraccionamiento artificial, está prohibido en la
 * UE —que agrega los envíos del mismo pedido al mismo destinatario— y expondría al comercio a sanción.
 * El umbral se sigue evaluando sobre el valor del pedido completo.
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
     * @param clave la línea de declaración (partida + descripción + origen): cada clave distinta dentro de
     *              un bulto paga su derecho en la UE, así que el reparto procura juntar las iguales.
     */
    public record Unit(int lineIndex, int weightGrams, int valueCents, int lengthMm, int widthMm, int heightMm,
            boolean withBattery, String grupo, String clave) {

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
     * @param volumetricDivisor divisor del peso volumétrico (mm³ por gramo: 8000 en las líneas de carga
     *                          general). Con él, el peso que se compara con {@code maxWeightGrams} es el
     *                          FACTURABLE del bulto —el mayor del real y del volumétrico—, que es el que
     *                          tarifa el transportista. {@code 0} = no se aplica, como antes de la v212.
     */
    public record Limits(int maxWeightGrams, int maxValueCents, int maxUnitsPerParcel, boolean respetaGrupo,
            int volumetricDivisor) {

        /** Sin volumétrico: el reparto de siempre, que solo mira el peso real. */
        public Limits(int maxWeightGrams, int maxValueCents, int maxUnitsPerParcel, boolean respetaGrupo) {
            this(maxWeightGrams, maxValueCents, maxUnitsPerParcel, respetaGrupo, 0);
        }

        /** Con la restricción del almacén: no se mezcla un trozo de un paquete de entrada con otro. */
        public Limits(int maxWeightGrams, int maxValueCents, int maxUnitsPerParcel) {
            this(maxWeightGrams, maxValueCents, maxUnitsPerParcel, true, 0);
        }

        /** Los mismos límites contando el peso volumétrico con ese divisor (0 = sin volumétrico). */
        public Limits conDivisor(int divisor) {
            return new Limits(maxWeightGrams, maxValueCents, maxUnitsPerParcel, respetaGrupo, Math.max(0, divisor));
        }

        public boolean unlimited() {
            return maxWeightGrams <= 0 && maxValueCents <= 0 && maxUnitsPerParcel <= 0;
        }
    }

    /**
     * Reparte las unidades en bultos que respeten los límites. Devuelve siempre al menos un bulto (aunque
     * el pedido esté vacío) para que el flujo de creación de envío no tenga que tratar el caso especial.
     *
     * <p>Con {@link Limits#respetaGrupo()} (lo normal), cada grupo —el paquete de entrada al almacén— que no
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
        Map<String, List<Unit>> grupos = new LinkedHashMap<>();
        for (Unit u : units) {
            grupos.computeIfAbsent(u.grupo() == null ? "" : u.grupo(), k -> new ArrayList<>()).add(u);
        }
        List<List<Unit>> bins = new ArrayList<>();
        if (!limits.respetaGrupo() || grupos.size() == 1) {
            bins.addAll(mejorReparto(units, limits));
        } else {
            List<List<Unit>> enteros = new ArrayList<>();
            for (List<Unit> grupo : grupos.values()) {
                if (cabeEntero(List.of(), grupo, limits)) {
                    enteros.add(grupo);
                } else {
                    bins.addAll(mejorReparto(grupo, limits));
                }
            }
            bins.addAll(juntaGrupos(enteros, limits));
        }
        return bins.stream().map(ParcelSplitter::toBin).toList();
    }

    /** El mejor de dos repartos por peso: el de siempre y el que junta las partidas iguales. */
    private static List<List<Unit>> mejorReparto(List<Unit> units, Limits limits) {
        List<List<Unit>> porPeso = primeroQueCabe(units, limits, false);
        List<List<Unit>> porPartida = primeroQueCabe(units, limits, true);
        if (porPartida.size() != porPeso.size()) {
            return porPartida.size() < porPeso.size() ? porPartida : porPeso;
        }
        return lineas(porPartida) < lineas(porPeso) ? porPartida : porPeso;
    }

    /**
     * First-fit decreciente por peso. Con {@code afinidad}, entre los bultos donde cabe se prefiere uno que
     * ya lleve la misma partida; sin ella, el primero donde quepa.
     */
    private static List<List<Unit>> primeroQueCabe(List<Unit> units, Limits limits, boolean afinidad) {
        List<Unit> ordered = afinidad ? porBloquesDePartida(units) : new ArrayList<>(units);
        if (!afinidad) {
            ordered.sort(Comparator.comparingInt(Unit::weightGrams).reversed());
        }
        List<List<Unit>> bins = new ArrayList<>();
        for (Unit unit : ordered) {
            List<Unit> target = null;
            for (List<Unit> bin : bins) {
                if (fits(bin, unit, limits) && (target == null
                        || afinidad && !compartePartida(target, unit) && compartePartida(bin, unit))) {
                    target = bin;
                    if (!afinidad || compartePartida(bin, unit)) {
                        break;
                    }
                }
            }
            if (target == null) {
                target = new ArrayList<>();
                bins.add(target);
                if (exceedsAlone(unit, limits)) {
                    // No se puede partir un artículo: viaja solo aunque no cumpla. Que quede constancia,
                    // porque significa que ese producto no encaja en el canal contratado.
                    log.warn(
                            "::> [FULFILLMENT] Unidad de la línea {} excede por sí sola los límites del canal "
                                    + "(peso={} g, valor={} céntimos)",
                            unit.lineIndex(), unit.weightGrams(), unit.valueCents());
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
    private static List<Unit> porBloquesDePartida(List<Unit> units) {
        Map<String, List<Unit>> bloques = new LinkedHashMap<>();
        for (Unit u : units) {
            bloques.computeIfAbsent(u.clave() == null ? "" : u.clave(), k -> new ArrayList<>()).add(u);
        }
        List<List<Unit>> ordenados = new ArrayList<>(bloques.values());
        ordenados.sort(Comparator.comparingInt((List<Unit> b) -> sum(b, Unit::weightGrams)).reversed());
        List<Unit> out = new ArrayList<>(units.size());
        for (List<Unit> bloque : ordenados) {
            List<Unit> copia = new ArrayList<>(bloque);
            copia.sort(Comparator.comparingInt(Unit::weightGrams).reversed());
            out.addAll(copia);
        }
        return out;
    }

    /**
     * Junta grupos ENTEROS en bultos, de más pesado a menos; entre los bultos donde cabe un grupo se prefiere
     * el que ya comparte alguna partida con él.
     */
    private static List<List<Unit>> juntaGrupos(List<List<Unit>> grupos, Limits limits) {
        List<List<Unit>> ordenados = new ArrayList<>(grupos);
        ordenados.sort(Comparator.comparingInt((List<Unit> g) -> sum(g, Unit::weightGrams)).reversed());
        List<List<Unit>> bins = new ArrayList<>();
        for (List<Unit> grupo : ordenados) {
            List<Unit> target = null;
            for (List<Unit> bin : bins) {
                if (cabeEntero(bin, grupo, limits)) {
                    if (grupo.stream().anyMatch(u -> compartePartida(bin, u))) {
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
            target.addAll(grupo);
        }
        return bins;
    }

    /** ¿Cabe el grupo entero en el bulto sin pasarse de ningún límite? */
    private static boolean cabeEntero(List<Unit> bin, List<Unit> grupo, Limits limits) {
        if (limits.maxUnitsPerParcel() > 0 && bin.size() + grupo.size() > limits.maxUnitsPerParcel()) {
            return false;
        }
        if (limits.maxWeightGrams() > 0
                && pesoFacturable(bin, grupo, limits.volumetricDivisor()) > limits.maxWeightGrams()) {
            return false;
        }
        return limits.maxValueCents() <= 0
                || sum(bin, Unit::valueCents) + sum(grupo, Unit::valueCents) <= limits.maxValueCents();
    }

    private static boolean compartePartida(List<Unit> bin, Unit unit) {
        return unit.clave() != null && bin.stream().anyMatch(u -> unit.clave().equals(u.clave()));
    }

    /** Líneas de declaración del reparto: partidas distintas sumadas bulto a bulto. */
    private static int lineas(List<List<Unit>> bins) {
        return bins.stream()
                .mapToInt(b -> (int) b.stream().map(u -> u.clave() == null ? "" : u.clave()).distinct().count()).sum();
    }

    /** ¿Cabe la unidad en el bulto sin pasarse de ningún límite? */
    private static boolean fits(List<Unit> bin, Unit unit, Limits limits) {
        if (limits.maxUnitsPerParcel() > 0 && bin.size() + 1 > limits.maxUnitsPerParcel()) {
            return false;
        }
        if (limits.maxWeightGrams() > 0
                && pesoFacturable(bin, List.of(unit), limits.volumetricDivisor()) > limits.maxWeightGrams()) {
            return false;
        }
        return limits.maxValueCents() <= 0 || sum(bin, Unit::valueCents) + unit.valueCents() <= limits.maxValueCents();
    }

    /**
     * El peso que el transportista TARIFA para un bulto formado por esas unidades: el mayor entre el peso
     * real y el volumétrico, en gramos.
     *
     * <p><b>Qué se rompía.</b> El reparto miraba solo el peso real, y el bulto se cotiza con las medidas
     * apiladas (mayor largo × mayor ancho × suma de alturas, como {@link #binDe}). Dos bolsos y un reloj
     * pesaban 810 g pero medían 280×200×300 mm: 2.100 g facturables a divisor 8000, por encima de los
     * 2.000 g hasta donde llega la tarifa guardada. No se partían y el pedido salía «sin canal
     * admisible». Con {@code divisor <= 0} no hay volumétrico y devuelve el peso real, como antes.
     */
    public static int pesoFacturable(List<Unit> bin, List<Unit> otras, int divisor) {
        long real = 0;
        long largo = 0;
        long ancho = 0;
        long alto = 0;
        for (List<Unit> parte : List.of(bin, otras)) {
            for (Unit u : parte) {
                real += u.weightGrams();
                if (u.lengthMm() > 0 && u.widthMm() > 0 && u.heightMm() > 0) {
                    largo = Math.max(largo, u.lengthMm());
                    ancho = Math.max(ancho, u.widthMm());
                    alto += u.heightMm();
                }
            }
        }
        long volumetrico = divisor > 0 ? Math.ceilDiv(largo * ancho * alto, divisor) : 0;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(real, volumetrico));
    }

    /** ¿La unidad se pasa de los límites ella sola? Entonces ningún reparto la va a acomodar. */
    private static boolean exceedsAlone(Unit unit, Limits limits) {
        return (limits.maxWeightGrams() > 0
                && pesoFacturable(List.of(), List.of(unit), limits.volumetricDivisor()) > limits.maxWeightGrams())
                || (limits.maxValueCents() > 0 && unit.valueCents() > limits.maxValueCents());
    }

    private static int sum(List<Unit> bin, java.util.function.ToIntFunction<Unit> field) {
        return bin.stream().mapToInt(field).sum();
    }

    /**
     * Convierte las unidades de un bulto en su {@link ParcelSpec}: pesos y valores se suman, y las
     * medidas se apilan igual que en {@link ParcelAggregator} —mayor largo, mayor ancho, alturas
     * sumadas—, que es la aproximación conservadora habitual para un paquete único.
     */
    private static Bin toBin(List<Unit> units) {
        return binDe(units);
    }

    /** Un bulto formado con exactamente esas unidades (lo usa el reparto por tope de valor declarado). */
    public static Bin binDe(List<Unit> units) {
        int weight = 0;
        int value = 0;
        int maxLength = 0;
        int maxWidth = 0;
        int totalHeight = 0;
        boolean battery = false;
        for (Unit unit : units) {
            weight += unit.weightGrams();
            value += unit.valueCents();
            if (unit.lengthMm() > 0 && unit.widthMm() > 0 && unit.heightMm() > 0) {
                maxLength = Math.max(maxLength, unit.lengthMm());
                maxWidth = Math.max(maxWidth, unit.widthMm());
                totalHeight += unit.heightMm();
            }
            battery |= unit.withBattery();
        }
        return new Bin(List.copyOf(units),
                new ParcelSpec(Math.max(1, weight), maxLength, maxWidth, totalHeight, battery), value);
    }
}
