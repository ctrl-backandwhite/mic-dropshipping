package com.nx036.dropshipping.shipping.application.service;

import com.nx036.dropshipping.catalog.infrastructure.persistence.entity.ProductEntity;
import com.nx036.dropshipping.shipping.application.port.ShippingCarrier;
import com.nx036.dropshipping.shipping.domain.enums.LineType;
import com.nx036.dropshipping.shipping.domain.enums.NoShippingReason;
import com.nx036.dropshipping.shipping.domain.model.ShippingOption;
import com.nx036.dropshipping.shipping.domain.model.ShippingQuote;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Una sola lista de formas de envío, preguntando a todos los transportistas que puedan llevar el pedido.
 *
 * <p>Hasta el 18-ago-2026 solo había YunExpress y bastaba con inyectarlo donde hiciera falta. Con dos
 * transportistas la pregunta deja de ser «cuánto cuesta» y pasa a ser «quién puede llevarlo y por
 * cuánto», que no es lo mismo y no se puede resolver en el sitio donde se cotiza.
 *
 * <p>El cliente ve <b>todas las opciones mezcladas y ordenadas por precio</b>, sin saber de quién es
 * cada una (decisión del dueño). Lo que este enrutador aporta no es fundir dos listas, sino los cuatro
 * casos en que fundirlas sale mal:
 *
 * <ol>
 *   <li><b>Mercancía que una línea no admite.</b> La de ropa de YunExpress es solo textil: ofrecerla
 *       para una taza acaba en guía rechazada en el almacén con el pedido ya cobrado.</li>
 *   <li><b>Un transportista caído.</b> Si su fallo se propaga, se pierde la venta por un problema ajeno
 *       que además tenía alternativa. Cada uno se pregunta por separado y su fallo solo le quita a él.</li>
 *   <li><b>La misma línea dos veces.</b> Dos transportistas pueden ofrecer la misma línea (uno la
 *       revende del otro): enseñarla dos veces, a precios distintos, parece un fallo de la tienda
 *       cuando en realidad es el mismo camión.</li>
 *   <li><b>Un destino que uno no cubre.</b> Preguntárselo igualmente es gastar una llamada de una API
 *       con límite de peticiones en el camino del checkout.</li>
 * </ol>
 */
@Slf4j
@Service
public class FulfillmentRouter {

    /** Tope de bultos por pedido que se cotizan: 200 son 400 kg, muy por encima de un pedido de la tienda. */
    static final int MAX_PARCELS_PER_ORDER = 200;

    private final List<ShippingCarrier> carriers;
    private final CarrierEligibilityService eligibility;
    /** Cuántas formas de envío se le llegan a ofrecer al cliente. Cero o menos = todas. */
    private final int maxOptions;

    public FulfillmentRouter(List<ShippingCarrier> carriers, CarrierEligibilityService eligibility,
            @Value("${nexadrop.fulfillment.max-shipping-options:5}") int maxOptions) {
        this.carriers = carriers;
        this.eligibility = eligibility;
        this.maxOptions = maxOptions;
    }

    /**
     * ¿Llega ALGÚN transportista a ese país?
     *
     * <p>Vive aquí y no en quien pregunta porque esta clase es la que tiene la lista de transportistas.
     * Antes la respondía un {@code ShippingCarrier} suelto inyectado en el caso de uso del pedido,
     * que Spring resolvía al {@code @Primary}: con eso, una dirección a un destino que solo cubre el
     * segundo transportista se rechazaba en el checkout con «No realizamos envíos a este destino»,
     * aunque sí los realizáramos. Y no daba ningún error: simplemente se perdía la venta.
     */
    public boolean anyReaches(String country) {
        return carriers.stream().anyMatch(t -> t.isSupported(country));
    }

    /** Lo que factura por ese bulto el canal de un transportista, en gramos; sin transportista conocido, lo que pesa. */
    public int billableWeight(String carrier, String channel, String country, ShippingCarrier.ParcelSpec parcel) {
        return carriers.stream().filter(t -> t.name().equalsIgnoreCase(carrier)).findFirst()
                .map(t -> t.billableWeight(parcel, channel, country)).orElse(parcel.weightGrams());
    }

    /**
     * Los países a los que llega CUALQUIER transportista, sin repetir y ordenados por nombre.
     *
     * <p>Se deduplica por código ISO porque los dos pueden servir el mismo país, y el aviso de cobertura
     * del escaparate enseña países, no transportistas: quién lo lleva se decide al cotizar.
     */
    public List<ShippingCarrier.SupportedCountry> coveredCountries() {
        Map<String, ShippingCarrier.SupportedCountry> byCountry = new LinkedHashMap<>();
        for (ShippingCarrier t : carriers) {
            for (ShippingCarrier.SupportedCountry c : t.supportedCountries()) {
                if (c.countryCode() != null && !c.countryCode().isBlank()) {
                    byCountry.putIfAbsent(c.countryCode().trim().toUpperCase(Locale.ROOT), c);
                }
            }
        }
        return byCountry.values().stream().sorted(Comparator.comparing(ShippingCarrier.SupportedCountry::countryName,
                Comparator.nullsLast(String::compareToIgnoreCase))).toList();
    }

    /**
     * Lo que se le puede ofrecer al cliente para este pedido y este destino.
     *
     * <p>La cotización devuelta conserva la cabecera del transportista más barato —importe, plazo y
     * zona— porque es lo que el resto del checkout ya usaba cuando solo había uno; lo nuevo son las
     * {@code options}, que es de donde el cliente elige.
     */
    public ShippingQuote quote(String country, ShippingCarrier.ParcelSpec parcel, List<ProductEntity> products) {
        if (!eligibility.withoutTariffLine(products).isEmpty()) {
            // Ni se pregunta a los transportistas: sin partida arancelaria no hay declaración posible y
            // cualquier porte que se cotizase se cobraría para después fallar al emitir la guía.
            log.warn("Cesta con productos sin partida arancelaria: no se cotiza el envío a {}", country);
            return ShippingQuote.unsupported(country, NoShippingReason.PRODUCTO_SIN_PARTIDA);
        }
        List<ShippingOption> allOnes = new ArrayList<>();
        ShippingQuote header = null;
        for (ShippingCarrier carrier : carriers) {
            ShippingQuote itsOwn = quoteWith(carrier, country, parcel, products);
            if (itsOwn == null) {
                continue;
            }
            if (header == null || (itsOwn.amountUsdCents() > 0 && itsOwn.amountUsdCents() < header.amountUsdCents())) {
                header = itsOwn;
            }
            allOnes.addAll(itsOwn.options());
        }
        if (parcel == null || !parcel.withBattery()) {
            allOnes = withoutBatteryLinesIfAlternative(allOnes);
        }
        List<ShippingOption> offerable = cheapest(sort(withoutRepeatedLines(allOnes)));
        if (header == null) {
            return new ShippingQuote(false, country, 0, null, null, 0, 0, null, offerable,
                    NoShippingReason.SIN_CANAL_ADMISIBLE);
        }
        return new ShippingQuote(header.supported(), country, header.amountUsdCents(), header.carrier(),
                header.serviceName(), header.etaMinDays(), header.etaMaxDays(), header.zone(), offerable);
    }

    /**
     * Lo que se le puede ofrecer al cliente para un pedido de VARIOS bultos (13-dic-2026).
     *
     * <p>Cada bulto es una guía y paga su tarifa, registro incluido: cada transportista cotiza cada bulto y
     * se suman, canal a canal. Un canal solo se ofrece si cotiza TODOS los bultos, y su plazo es el del bulto
     * más lento. Con un solo bulto es exactamente la cotización de siempre.
     */
    public ShippingQuote quoteAllParcels(String country, List<ShippingCarrier.ParcelSpec> parcels,
            List<ProductEntity> products) {
        if (parcels == null || parcels.size() <= 1) {
            return quote(country, parcels == null || parcels.isEmpty() ? null : parcels.get(0), products);
        }
        if (!eligibility.withoutTariffLine(products).isEmpty()) {
            log.warn("Cesta con productos sin partida arancelaria: no se cotiza el envío a {}", country);
            return ShippingQuote.unsupported(country, NoShippingReason.PRODUCTO_SIN_PARTIDA);
        }
        if (parcels.size() > MAX_PARCELS_PER_ORDER) {
            // 200 bultos son 400 kg: no es un pedido de la tienda, y cotizarlo serían cientos de consultas.
            log.warn("Pedido de {} bultos a {}: por encima del tope, no se cotiza", parcels.size(), country);
            return ShippingQuote.unsupported(country, NoShippingReason.SIN_CANAL_ADMISIBLE);
        }
        boolean withBattery = parcels.stream().anyMatch(b -> b != null && b.withBattery());
        List<ShippingOption> allOnes = new ArrayList<>();
        ShippingQuote header = null;
        for (ShippingCarrier carrier : carriers) {
            ShippingQuote sum = sumByParcels(carrier, country, parcels, products);
            if (sum == null) {
                continue;
            }
            if (header == null || sum.amountUsdCents() < header.amountUsdCents()) {
                header = sum;
            }
            allOnes.addAll(sum.options());
        }
        if (!withBattery) {
            allOnes = withoutBatteryLinesIfAlternative(allOnes);
        }
        List<ShippingOption> offerable = cheapest(sort(withoutRepeatedLines(allOnes)));
        if (header == null || offerable.isEmpty()) {
            return new ShippingQuote(false, country, 0, null, null, 0, 0, null, offerable,
                    NoShippingReason.SIN_CANAL_ADMISIBLE);
        }
        ShippingOption cheapest = offerable.get(0);
        return new ShippingQuote(true, country, cheapest.amountUsdCents(), header.carrier(), header.serviceName(),
                cheapest.etaMinDays(), cheapest.etaMaxDays(), header.zone(), offerable);
    }

    /**
     * Las formas de envío de un carrito que MEZCLA mercancía con batería y sin ella (19-dic-2026).
     *
     * <p><b>Qué se rompía.</b> Un reloj con pila solo tiene la línea con batería, así que dos bolsos y dos relojes
     * iban TODOS por ella (99 ¥/kg en vez de 74) o, con el volumen apilado, no tenían ninguna línea. Decisión del
     * titular: los bultos de cada clase pueden ir por la línea que más barato admite SU mercancía, cada uno con su
     * guía.
     *
     * <p>Se ofrecen dos familias de opciones:
     * <ul>
     *   <li><b>Junto</b> (la de siempre): una línea común a todos los bultos, repartidos juntos.</li>
     *   <li><b>Dividido</b>: cada línea general G del transportista combinada con la opción con batería B más
     *       barata de ESE mismo transportista ({@link ShippingOption#mixedOption}). Mismo transportista porque el
     *       régimen fiscal y el IVA prepagado son del transportista: mezclar dos no tendría un régimen único. Solo si
     *       no salen más bultos que juntos, o si ninguna línea admite el pedido junto.</li>
     * </ul>
     *
     * <p>Las combinadas se construyen ANTES del recorte y se deduplican por plazo aparte de las comunes: si
     * compitieran en el mismo filtro, una combinada que prometiese el mismo plazo que una común borraba a la más
     * cara de las dos aunque sean cosas distintas (una guía o dos). Y el recorte por precio garantiza que
     * sobreviva al menos una de cada familia, porque la combinada más barata es justo la razón de este método.
     *
     * @param juntos     los bultos del reparto sin separar por clase; {@code null} o vacío = no ofrecer el junto
     * @param porClase   los bultos del reparto dividido
     * @param productos  todos los productos del carrito
     */
    public ShippingQuote quoteMixed(String country, List<ShippingCarrier.ParcelSpec> jointOnes,
            ParcelAggregator.ByClass byClass, List<ProductEntity> products) {
        if (!eligibility.withoutTariffLine(products).isEmpty()) {
            log.warn("Cesta con productos sin partida arancelaria: no se cotiza el envío a {}", country);
            return ShippingQuote.unsupported(country, NoShippingReason.PRODUCTO_SIN_PARTIDA);
        }
        int totalParcels = byClass.all().size();
        if (totalParcels > MAX_PARCELS_PER_ORDER || jointOnes != null && jointOnes.size() > MAX_PARCELS_PER_ORDER) {
            log.warn("Pedido de {} bultos a {}: por encima del tope, no se cotiza", totalParcels, country);
            return ShippingQuote.unsupported(country, NoShippingReason.SIN_CANAL_ADMISIBLE);
        }
        List<ProductEntity> generalParcels = products.stream().filter(p -> !ParcelAggregator.hasBattery(p)).toList();
        List<ProductEntity> withBattery = products.stream().filter(ParcelAggregator::hasBattery).toList();

        Reply ofJoint = jointOnes == null || jointOnes.isEmpty()
                ? new Reply(List.of(), null)
                : optionsOf(country, jointOnes, products);
        Reply ofGeneral = optionsOf(country, byClass.generalParcels(), generalParcels);
        Reply ofBattery = optionsOf(country, byClass.batteries(), withBattery);
        // La clase general se trata como una cesta sin batería: fuera las líneas con batería si hay otra.
        List<ShippingOption> generalOnes = withoutBatteryLinesIfAlternative(ofGeneral.options());

        java.util.Set<String> divisibleOnes = new java.util.HashSet<>();
        for (ShippingCarrier t : carriers) {
            if (t.allowsSplitShipment()) {
                divisibleOnes.add(t.name().toUpperCase(Locale.ROOT));
            }
        }
        List<ShippingOption> mixedOnes = combine(generalOnes.stream()
                .filter(o -> o.carrier() != null && divisibleOnes.contains(o.carrier().toUpperCase(Locale.ROOT)))
                .toList(), ofBattery.options());
        List<ShippingOption> shared = ofJoint.options();
        if (!shared.isEmpty() && totalParcels > jointOnes.size()) {
            // Decisión del titular (30-dic-2026): un pedido que cabe junto no se parte para usar una línea más barata.
            mixedOnes = List.of();
        }
        List<ShippingOption> candidates = sort(concat(withoutRepeatedLines(shared), withoutRepeatedLines(mixedOnes)));
        List<ShippingOption> offerable = withOneOfEachFamily(cheapest(candidates), candidates);
        if (offerable.isEmpty()) {
            return new ShippingQuote(false, country, 0, null, null, 0, 0, null, offerable,
                    NoShippingReason.SIN_CANAL_ADMISIBLE);
        }
        ShippingOption cheapest = offerable.get(0);
        String zone = ofJoint.zone() != null
                ? ofJoint.zone()
                : ofGeneral.zone() != null ? ofGeneral.zone() : ofBattery.zone();
        return new ShippingQuote(true, country, cheapest.amountUsdCents(), cheapest.carrier(), cheapest.name(),
                cheapest.etaMinDays(), cheapest.etaMaxDays(), zone, offerable);
    }

    /** Las opciones de todos los transportistas para esos bultos, y la zona que declara alguno. */
    private record Reply(List<ShippingOption> options, String zone) {
    }

    private Reply optionsOf(String country, List<ShippingCarrier.ParcelSpec> parcels, List<ProductEntity> products) {
        List<ShippingOption> allOnes = new ArrayList<>();
        String zone = null;
        if (parcels != null && !parcels.isEmpty()) {
            for (ShippingCarrier carrier : carriers) {
                ShippingQuote sum = sumByParcels(carrier, country, parcels, products);
                if (sum != null) {
                    allOnes.addAll(sum.options());
                    zone = zone == null ? sum.zone() : zone;
                }
            }
        }
        return new Reply(allOnes, zone);
    }

    /**
     * Cada línea general con la opción con batería más barata de su MISMO transportista. Si es la misma línea
     * en las dos clases no se combina: esa opción ya existe como envío junto.
     */
    private static List<ShippingOption> combine(List<ShippingOption> generalParcels, List<ShippingOption> batteries) {
        List<ShippingOption> mixedOnes = new ArrayList<>();
        for (ShippingOption general : generalParcels) {
            batteries.stream()
                    .filter(b -> b.carrier() != null && b.carrier().equalsIgnoreCase(general.carrier())
                            && !b.code().equalsIgnoreCase(general.code()))
                    .min(Comparator.comparingInt(ShippingOption::amountUsdCents)
                            .thenComparingInt(ShippingOption::etaMaxDays).thenComparingInt(ShippingOption::etaMinDays))
                    .ifPresent(battery -> mixedOnes.add(ShippingOption.mixedOption(general, battery)));
        }
        return mixedOnes;
    }

    private static List<ShippingOption> concat(List<ShippingOption> a, List<ShippingOption> b) {
        List<ShippingOption> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    /**
     * Tras recortar por precio, garantiza que quede al menos una opción combinada y una común si las hubo: se
     * cambia la última de la familia que tenga más de una por la más barata de la que falta.
     */
    private static List<ShippingOption> withOneOfEachFamily(List<ShippingOption> trimmedOnes,
            List<ShippingOption> candidates) {
        List<ShippingOption> out = new ArrayList<>(trimmedOnes);
        for (boolean mixed : new boolean[]{true, false}) {
            boolean available = out.stream().anyMatch(o -> o.isMixed() == mixed);
            ShippingOption missing = candidates.stream().filter(o -> o.isMixed() == mixed).findFirst().orElse(null);
            if (available || missing == null) {
                continue;
            }
            for (int i = out.size() - 1; i >= 0; i--) {
                boolean ofTheOther = out.get(i).isMixed() != mixed;
                if (ofTheOther && out.stream().filter(o -> o.isMixed() != mixed).count() > 1) {
                    out.set(i, missing);
                    return sort(out);
                }
            }
        }
        return out;
    }

    /**
     * Las opciones de UN transportista para varios bultos: la suma canal a canal de lo que cotiza cada uno,
     * solo con los canales que cotizan todos. {@code null} si no puede llevar alguno de los bultos.
     */
    private ShippingQuote sumByParcels(ShippingCarrier carrier, String country,
            List<ShippingCarrier.ParcelSpec> parcels, List<ProductEntity> products) {
        // Los bultos IGUALES se cotizan una sola vez y se multiplican: un pedido de muchos kilos son muchos
        // bultos de 2 kg idénticos, y preguntar por cada uno sería repetir la misma consulta.
        java.util.Map<ShippingCarrier.ParcelSpec, Integer> distinctOnes = new java.util.LinkedHashMap<>();
        for (ShippingCarrier.ParcelSpec parcel : parcels) {
            distinctOnes.merge(parcel, 1, Integer::sum);
        }
        java.util.Map<String, ShippingOption> accumulated = null;
        ShippingQuote first = null;
        for (java.util.Map.Entry<ShippingCarrier.ParcelSpec, Integer> e : distinctOnes.entrySet()) {
            ShippingQuote itsOwn = quoteWith(carrier, country, e.getKey(), products);
            if (itsOwn == null) {
                return null;
            }
            if (first == null) {
                first = itsOwn;
            }
            java.util.Map<String, ShippingOption> ofThisOne = new java.util.LinkedHashMap<>();
            for (ShippingOption o : itsOwn.options()) {
                ofThisOne.putIfAbsent(o.code(),
                        new ShippingOption(o.code(), o.name(), Math.multiplyExact(o.amountUsdCents(), e.getValue()),
                                o.etaMinDays(), o.etaMaxDays(), o.carrier(), o.lineType()));
            }
            if (accumulated == null) {
                accumulated = ofThisOne;
                continue;
            }
            java.util.Map<String, ShippingOption> next = new java.util.LinkedHashMap<>();
            for (ShippingOption previousOne : accumulated.values()) {
                ShippingOption other = ofThisOne.get(previousOne.code());
                if (other != null) {
                    next.put(previousOne.code(),
                            new ShippingOption(previousOne.code(), previousOne.name(),
                                    Math.addExact(previousOne.amountUsdCents(), other.amountUsdCents()),
                                    Math.max(previousOne.etaMinDays(), other.etaMinDays()),
                                    Math.max(previousOne.etaMaxDays(), other.etaMaxDays()), previousOne.carrier(),
                                    previousOne.lineType()));
                }
            }
            accumulated = next;
        }
        if (accumulated == null || accumulated.isEmpty()) {
            return null;
        }
        List<ShippingOption> options = new ArrayList<>(accumulated.values());
        ShippingOption cheap = options.stream().min(java.util.Comparator.comparingInt(ShippingOption::amountUsdCents))
                .orElseThrow();
        return new ShippingQuote(true, country, cheap.amountUsdCents(), first.carrier(), first.serviceName(),
                cheap.etaMinDays(), cheap.etaMaxDays(), first.zone(), options);
    }

    /**
     * Le pregunta a un transportista, quitando de su respuesta las líneas que no admiten la mercancía.
     *
     * <p>Devuelve {@code null} si no puede o no debe usarse, y <b>nunca propaga su fallo</b>: perder las
     * opciones de un transportista es una molestia; perder también las del otro es perder la venta.
     */
    private ShippingQuote quoteWith(ShippingCarrier carrier, String country, ShippingCarrier.ParcelSpec parcel,
            List<ProductEntity> products) {
        try {
            if (!carrier.isSupported(country)) {
                return null;
            }
            ShippingQuote itsOwn = carrier.quote(country, parcel);
            if (itsOwn == null || !itsOwn.supported()) {
                return null;
            }
            if (itsOwn.options().isEmpty()) {
                // Cotización de reserva por tabla de zonas: da un precio pero ningún canal. Antes se
                // saltaba el filtro de mercancía y llegaba al checkout como si fuese contratable; con
                // ella nacía un pedido sin canal que al despachar caía en el transportista por defecto,
                // sin mirar qué llevaba. Sin canal por el que despachar no hay nada que vender.
                log.warn("{} solo cotiza a {} por su tabla de zonas, sin ningún canal: no se ofrece", carrier.name(),
                        country);
                return null;
            }
            List<ShippingOption> accepted = new ArrayList<>();
            for (ShippingOption option : itsOwn.options()) {
                if (eligibility.acceptsChannel(carrier.name(), option.code(), products,
                        parcel != null && parcel.withBattery())) {
                    // Se sella aquí: el transportista construye sus opciones sin saber con qué nombre
                    // se le conoce dentro de la plataforma, y sin ese sello no se sabría a quién pedirle
                    // la guía cuando el cliente elija.
                    accepted.add(
                            option.with(carrier.name()).withLine(eligibility.lineType(carrier.name(), option.code())));
                }
            }
            if (accepted.isEmpty()) {
                // Ofrecía líneas y ninguna admite ESTA mercancía: este transportista no puede llevarla.
                // Devolver su cotización sin opciones dejaba viva su cabecera —importe y plazo—, y el
                // checkout cobraba ese porte sin ningún canal por el que despachar después.
                return null;
            }
            return new ShippingQuote(itsOwn.supported(), itsOwn.countryCode(), itsOwn.amountUsdCents(),
                    itsOwn.carrier(), itsOwn.serviceName(), itsOwn.etaMinDays(), itsOwn.etaMaxDays(), itsOwn.zone(),
                    accepted);
        } catch (RuntimeException e) {
            log.warn("El transportista {} no pudo cotizar a {}: {}", carrier.name(), country, e.getMessage());
            return null;
        }
    }

    /**
     * Para una cesta SIN batería, retira las líneas de batería siempre que quede otra que la lleve.
     *
     * <p>Decisión del titular (19-nov-2026). Una línea 带电 admite batería pero no la exige, así que es
     * admisible para cualquier mercancía y salía en el checkout de una camiseta rotulada «Mercancía con
     * batería»: más cara y desconcertante. <b>Solo se retira si hay alternativa</b>, de este
     * transportista o de otro: medido en PRE ese día, a Chile y a Malta es la única línea para mercancía
     * general, y quitarla sin más dejaba a los dos destinos sin envío.
     */
    private static List<ShippingOption> withoutBatteryLinesIfAlternative(List<ShippingOption> options) {
        List<ShippingOption> withoutBattery = options.stream()
                .filter(option -> option.lineType() != LineType.CON_BATERIA).toList();
        return withoutBattery.isEmpty() ? options : new ArrayList<>(withoutBattery);
    }

    /**
     * Deja una sola opción por PLAZO, la más barata.
     *
     * <p>Al cliente le da igual quién lleve el paquete: mira cuánto cuesta y cuándo llega. Si dos
     * opciones prometen exactamente lo mismo, la cara no le aporta nada — solo le obliga a elegir entre
     * dos cosas que para él son idénticas y deja la tienda con pinta de estar cobrando de más.
     *
     * <p><b>Y NO se compara por nombre, aunque sea tentador.</b> Se midió con tarifas reales el
     * 19-ago-2026: una opción revendida que menciona a YunExpress tarda 8-15 días, mientras que la
     * línea FZZXR contratada directamente tarda 5-8. Comparten el nombre y NO son el mismo servicio:
     * la revendida sale más barata porque es más lenta. Fundirlas por el nombre habría borrado la
     * opción rápida, que además es la más barata de su tramo.
     *
     * <p>Gana la barata venga de quien venga: la regla es el precio, no el transportista.
     */
    private static List<ShippingOption> withoutRepeatedLines(List<ShippingOption> options) {
        LinkedHashMap<String, ShippingOption> byDeadline = new LinkedHashMap<>();
        for (ShippingOption option : options) {
            String key = option.etaMinDays() + "-" + option.etaMaxDays();
            ShippingOption previous = byDeadline.get(key);
            if (previous == null || option.amountUsdCents() < previous.amountUsdCents()) {
                byDeadline.put(key, option);
            }
        }
        return new ArrayList<>(byDeadline.values());
    }

    /**
     * De más barata a más cara y, a igual precio, la que llega antes.
     *
     * <p>El desempate por plazo no es un adorno: sin él, dos opciones al mismo precio salen en el orden
     * en que respondieron los transportistas, que cambia entre peticiones, y el cliente ve la lista
     * bailar al recargar.
     */
    private static List<ShippingOption> sort(List<ShippingOption> options) {
        List<ShippingOption> sorted = new ArrayList<>(options);
        sorted.sort(Comparator.comparingInt(ShippingOption::amountUsdCents).thenComparingInt(ShippingOption::etaMaxDays)
                .thenComparingInt(ShippingOption::etaMinDays));
        return sorted;
    }

    /**
     * Se queda con el principio de la lista ya ordenada: las más baratas.
     *
     * <p>Un transportista puede devolver muchas formas de envío para un destino y otro añadir las suyas. Una lista así no
     * es más elección, es un catálogo en mitad del pago: el cliente que tenía que decidir entre dos
     * cosas acaba comparando quince y se va. Se le ofrece un abanico corto, y el criterio del corte es
     * el precio porque es lo que se le está pidiendo que compare.
     *
     * <p><b>Va después de ordenar, nunca antes.</b> Recortar la lista cruda dejaría fuera opciones
     * baratas solo porque su transportista contestó el segundo.
     *
     * <p>Un tope de cero o menos no recorta nada: es la vía de escape para depurar una cotización
     * completa sin tocar el código.
     */
    private List<ShippingOption> cheapest(List<ShippingOption> sorted) {
        if (maxOptions <= 0 || sorted.size() <= maxOptions) {
            return sorted;
        }
        return new ArrayList<>(sorted.subList(0, maxOptions));
    }
}
