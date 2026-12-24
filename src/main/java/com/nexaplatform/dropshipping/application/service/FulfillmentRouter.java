package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.enums.MotivoSinEnvio;
import com.nexaplatform.dropshipping.domain.enums.TipoDeLinea;
import com.nexaplatform.dropshipping.domain.model.ShippingOption;
import com.nexaplatform.dropshipping.domain.model.ShippingQuote;
import com.nexaplatform.dropshipping.infrastructure.integration.fulfillment.FulfillmentProvider;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.ProductEntity;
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
    static final int MAX_BULTOS_POR_PEDIDO = 200;

    private final List<FulfillmentProvider> transportistas;
    private final CarrierEligibilityService elegibilidad;
    /** Cuántas formas de envío se le llegan a ofrecer al cliente. Cero o menos = todas. */
    private final int maxOpciones;

    public FulfillmentRouter(List<FulfillmentProvider> transportistas, CarrierEligibilityService elegibilidad,
            @Value("${nexadrop.fulfillment.max-shipping-options:5}") int maxOpciones) {
        this.transportistas = transportistas;
        this.elegibilidad = elegibilidad;
        this.maxOpciones = maxOpciones;
    }

    /**
     * ¿Llega ALGÚN transportista a ese país?
     *
     * <p>Vive aquí y no en quien pregunta porque esta clase es la que tiene la lista de transportistas.
     * Antes la respondía un {@code FulfillmentProvider} suelto inyectado en el caso de uso del pedido,
     * que Spring resolvía al {@code @Primary}: con eso, una dirección a un destino que solo cubre el
     * segundo transportista se rechazaba en el checkout con «No realizamos envíos a este destino»,
     * aunque sí los realizáramos. Y no daba ningún error: simplemente se perdía la venta.
     */
    public boolean algunoLlegaA(String pais) {
        return transportistas.stream().anyMatch(t -> t.isSupported(pais));
    }

    /** Lo que factura por ese bulto el canal de un transportista, en gramos; sin transportista conocido, lo que pesa. */
    public int pesoFacturable(String carrier, String canal, String pais, FulfillmentProvider.ParcelSpec bulto) {
        return transportistas.stream().filter(t -> t.nombre().equalsIgnoreCase(carrier)).findFirst()
                .map(t -> t.pesoFacturable(bulto, canal, pais)).orElse(bulto.weightGrams());
    }

    /**
     * Los países a los que llega CUALQUIER transportista, sin repetir y ordenados por nombre.
     *
     * <p>Se deduplica por código ISO porque los dos pueden servir el mismo país, y el aviso de cobertura
     * del escaparate enseña países, no transportistas: quién lo lleva se decide al cotizar.
     */
    public List<FulfillmentProvider.SupportedCountry> paisesCubiertos() {
        Map<String, FulfillmentProvider.SupportedCountry> porPais = new LinkedHashMap<>();
        for (FulfillmentProvider t : transportistas) {
            for (FulfillmentProvider.SupportedCountry c : t.supportedCountries()) {
                if (c.countryCode() != null && !c.countryCode().isBlank()) {
                    porPais.putIfAbsent(c.countryCode().trim().toUpperCase(Locale.ROOT), c);
                }
            }
        }
        return porPais.values().stream().sorted(Comparator.comparing(FulfillmentProvider.SupportedCountry::countryName,
                Comparator.nullsLast(String::compareToIgnoreCase))).toList();
    }

    /**
     * Lo que se le puede ofrecer al cliente para este pedido y este destino.
     *
     * <p>La cotización devuelta conserva la cabecera del transportista más barato —importe, plazo y
     * zona— porque es lo que el resto del checkout ya usaba cuando solo había uno; lo nuevo son las
     * {@code options}, que es de donde el cliente elige.
     */
    public ShippingQuote cotizar(String pais, FulfillmentProvider.ParcelSpec bulto, List<ProductEntity> productos) {
        if (!elegibilidad.sinPartida(productos).isEmpty()) {
            // Ni se pregunta a los transportistas: sin partida arancelaria no hay declaración posible y
            // cualquier porte que se cotizase se cobraría para después fallar al emitir la guía.
            log.warn("Cesta con productos sin partida arancelaria: no se cotiza el envío a {}", pais);
            return ShippingQuote.unsupported(pais, MotivoSinEnvio.PRODUCTO_SIN_PARTIDA);
        }
        List<ShippingOption> todas = new ArrayList<>();
        ShippingQuote cabecera = null;
        for (FulfillmentProvider transportista : transportistas) {
            ShippingQuote suya = cotizarCon(transportista, pais, bulto, productos);
            if (suya == null) {
                continue;
            }
            if (cabecera == null || (suya.amountUsdCents() > 0 && suya.amountUsdCents() < cabecera.amountUsdCents())) {
                cabecera = suya;
            }
            todas.addAll(suya.options());
        }
        if (bulto == null || !bulto.withBattery()) {
            todas = sinLineasDeBateriaSiHayOtra(todas);
        }
        List<ShippingOption> ofrecibles = lasMasBaratas(ordenar(sinLineasRepetidas(todas)));
        if (cabecera == null) {
            return new ShippingQuote(false, pais, 0, null, null, 0, 0, null, ofrecibles,
                    MotivoSinEnvio.SIN_CANAL_ADMISIBLE);
        }
        return new ShippingQuote(cabecera.supported(), pais, cabecera.amountUsdCents(), cabecera.carrier(),
                cabecera.serviceName(), cabecera.etaMinDays(), cabecera.etaMaxDays(), cabecera.zone(), ofrecibles);
    }

    /**
     * Lo que se le puede ofrecer al cliente para un pedido de VARIOS bultos (13-dic-2026).
     *
     * <p>Cada bulto es una guía y paga su tarifa, registro incluido: cada transportista cotiza cada bulto y
     * se suman, canal a canal. Un canal solo se ofrece si cotiza TODOS los bultos, y su plazo es el del bulto
     * más lento. Con un solo bulto es exactamente la cotización de siempre.
     */
    public ShippingQuote cotizarBultos(String pais, List<FulfillmentProvider.ParcelSpec> bultos,
            List<ProductEntity> productos) {
        if (bultos == null || bultos.size() <= 1) {
            return cotizar(pais, bultos == null || bultos.isEmpty() ? null : bultos.get(0), productos);
        }
        if (!elegibilidad.sinPartida(productos).isEmpty()) {
            log.warn("Cesta con productos sin partida arancelaria: no se cotiza el envío a {}", pais);
            return ShippingQuote.unsupported(pais, MotivoSinEnvio.PRODUCTO_SIN_PARTIDA);
        }
        if (bultos.size() > MAX_BULTOS_POR_PEDIDO) {
            // 200 bultos son 400 kg: no es un pedido de la tienda, y cotizarlo serían cientos de consultas.
            log.warn("Pedido de {} bultos a {}: por encima del tope, no se cotiza", bultos.size(), pais);
            return ShippingQuote.unsupported(pais, MotivoSinEnvio.SIN_CANAL_ADMISIBLE);
        }
        boolean conBateria = bultos.stream().anyMatch(b -> b != null && b.withBattery());
        List<ShippingOption> todas = new ArrayList<>();
        ShippingQuote cabecera = null;
        for (FulfillmentProvider transportista : transportistas) {
            ShippingQuote suma = sumaPorBultos(transportista, pais, bultos, productos);
            if (suma == null) {
                continue;
            }
            if (cabecera == null || suma.amountUsdCents() < cabecera.amountUsdCents()) {
                cabecera = suma;
            }
            todas.addAll(suma.options());
        }
        if (!conBateria) {
            todas = sinLineasDeBateriaSiHayOtra(todas);
        }
        List<ShippingOption> ofrecibles = lasMasBaratas(ordenar(sinLineasRepetidas(todas)));
        if (cabecera == null || ofrecibles.isEmpty()) {
            return new ShippingQuote(false, pais, 0, null, null, 0, 0, null, ofrecibles,
                    MotivoSinEnvio.SIN_CANAL_ADMISIBLE);
        }
        ShippingOption masBarata = ofrecibles.get(0);
        return new ShippingQuote(true, pais, masBarata.amountUsdCents(), cabecera.carrier(), cabecera.serviceName(),
                masBarata.etaMinDays(), masBarata.etaMaxDays(), cabecera.zone(), ofrecibles);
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
     *       barata de ESE mismo transportista ({@link ShippingOption#mixta}). Mismo transportista porque el
     *       régimen fiscal y el IVA prepagado son del transportista: mezclar dos no tendría un régimen único.</li>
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
    public ShippingQuote cotizarMixto(String pais, List<FulfillmentProvider.ParcelSpec> juntos,
            ParcelAggregator.PorClase porClase, List<ProductEntity> productos) {
        if (!elegibilidad.sinPartida(productos).isEmpty()) {
            log.warn("Cesta con productos sin partida arancelaria: no se cotiza el envío a {}", pais);
            return ShippingQuote.unsupported(pais, MotivoSinEnvio.PRODUCTO_SIN_PARTIDA);
        }
        int totalBultos = porClase.todos().size();
        if (totalBultos > MAX_BULTOS_POR_PEDIDO || juntos != null && juntos.size() > MAX_BULTOS_POR_PEDIDO) {
            log.warn("Pedido de {} bultos a {}: por encima del tope, no se cotiza", totalBultos, pais);
            return ShippingQuote.unsupported(pais, MotivoSinEnvio.SIN_CANAL_ADMISIBLE);
        }
        List<ProductEntity> generales = productos.stream().filter(p -> !ParcelAggregator.hasBattery(p)).toList();
        List<ProductEntity> conBateria = productos.stream().filter(ParcelAggregator::hasBattery).toList();

        Respuesta delJunto = juntos == null || juntos.isEmpty()
                ? new Respuesta(List.of(), null)
                : opcionesDe(pais, juntos, productos);
        Respuesta deGenerales = opcionesDe(pais, porClase.generales(), generales);
        Respuesta deBateria = opcionesDe(pais, porClase.baterias(), conBateria);
        // La clase general se trata como una cesta sin batería: fuera las líneas con batería si hay otra.
        List<ShippingOption> lasGenerales = sinLineasDeBateriaSiHayOtra(deGenerales.opciones());

        java.util.Set<String> divisibles = new java.util.HashSet<>();
        for (FulfillmentProvider t : transportistas) {
            if (t.admiteEnvioDividido()) {
                divisibles.add(t.nombre().toUpperCase(Locale.ROOT));
            }
        }
        List<ShippingOption> mixtas = combinar(lasGenerales.stream()
                .filter(o -> o.carrier() != null && divisibles.contains(o.carrier().toUpperCase(Locale.ROOT))).toList(),
                deBateria.opciones());
        List<ShippingOption> comunes = delJunto.opciones();
        List<ShippingOption> candidatas = ordenar(concat(sinLineasRepetidas(comunes), sinLineasRepetidas(mixtas)));
        List<ShippingOption> ofrecibles = conUnaDeCadaFamilia(lasMasBaratas(candidatas), candidatas);
        if (ofrecibles.isEmpty()) {
            return new ShippingQuote(false, pais, 0, null, null, 0, 0, null, ofrecibles,
                    MotivoSinEnvio.SIN_CANAL_ADMISIBLE);
        }
        ShippingOption masBarata = ofrecibles.get(0);
        String zona = delJunto.zona() != null
                ? delJunto.zona()
                : deGenerales.zona() != null ? deGenerales.zona() : deBateria.zona();
        return new ShippingQuote(true, pais, masBarata.amountUsdCents(), masBarata.carrier(), masBarata.name(),
                masBarata.etaMinDays(), masBarata.etaMaxDays(), zona, ofrecibles);
    }

    /** Las opciones de todos los transportistas para esos bultos, y la zona que declara alguno. */
    private record Respuesta(List<ShippingOption> opciones, String zona) {
    }

    private Respuesta opcionesDe(String pais, List<FulfillmentProvider.ParcelSpec> bultos,
            List<ProductEntity> productos) {
        List<ShippingOption> todas = new ArrayList<>();
        String zona = null;
        if (bultos != null && !bultos.isEmpty()) {
            for (FulfillmentProvider transportista : transportistas) {
                ShippingQuote suma = sumaPorBultos(transportista, pais, bultos, productos);
                if (suma != null) {
                    todas.addAll(suma.options());
                    zona = zona == null ? suma.zone() : zona;
                }
            }
        }
        return new Respuesta(todas, zona);
    }

    /**
     * Cada línea general con la opción con batería más barata de su MISMO transportista. Si es la misma línea
     * en las dos clases no se combina: esa opción ya existe como envío junto.
     */
    private static List<ShippingOption> combinar(List<ShippingOption> generales, List<ShippingOption> baterias) {
        List<ShippingOption> mixtas = new ArrayList<>();
        for (ShippingOption general : generales) {
            baterias.stream()
                    .filter(b -> b.carrier() != null && b.carrier().equalsIgnoreCase(general.carrier())
                            && !b.code().equalsIgnoreCase(general.code()))
                    .min(Comparator.comparingInt(ShippingOption::amountUsdCents)
                            .thenComparingInt(ShippingOption::etaMaxDays).thenComparingInt(ShippingOption::etaMinDays))
                    .ifPresent(bateria -> mixtas.add(ShippingOption.mixta(general, bateria)));
        }
        return mixtas;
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
    private static List<ShippingOption> conUnaDeCadaFamilia(List<ShippingOption> recortadas,
            List<ShippingOption> candidatas) {
        List<ShippingOption> out = new ArrayList<>(recortadas);
        for (boolean mixta : new boolean[]{true, false}) {
            boolean hay = out.stream().anyMatch(o -> o.esMixta() == mixta);
            ShippingOption falta = candidatas.stream().filter(o -> o.esMixta() == mixta).findFirst().orElse(null);
            if (hay || falta == null) {
                continue;
            }
            for (int i = out.size() - 1; i >= 0; i--) {
                boolean deLaOtra = out.get(i).esMixta() != mixta;
                if (deLaOtra && out.stream().filter(o -> o.esMixta() != mixta).count() > 1) {
                    out.set(i, falta);
                    return ordenar(out);
                }
            }
        }
        return out;
    }

    /**
     * Las opciones de UN transportista para varios bultos: la suma canal a canal de lo que cotiza cada uno,
     * solo con los canales que cotizan todos. {@code null} si no puede llevar alguno de los bultos.
     */
    private ShippingQuote sumaPorBultos(FulfillmentProvider transportista, String pais,
            List<FulfillmentProvider.ParcelSpec> bultos, List<ProductEntity> productos) {
        // Los bultos IGUALES se cotizan una sola vez y se multiplican: un pedido de muchos kilos son muchos
        // bultos de 2 kg idénticos, y preguntar por cada uno sería repetir la misma consulta.
        java.util.Map<FulfillmentProvider.ParcelSpec, Integer> distintos = new java.util.LinkedHashMap<>();
        for (FulfillmentProvider.ParcelSpec bulto : bultos) {
            distintos.merge(bulto, 1, Integer::sum);
        }
        java.util.Map<String, ShippingOption> acumulado = null;
        ShippingQuote primera = null;
        for (java.util.Map.Entry<FulfillmentProvider.ParcelSpec, Integer> e : distintos.entrySet()) {
            ShippingQuote suya = cotizarCon(transportista, pais, e.getKey(), productos);
            if (suya == null) {
                return null;
            }
            if (primera == null) {
                primera = suya;
            }
            java.util.Map<String, ShippingOption> deEste = new java.util.LinkedHashMap<>();
            for (ShippingOption o : suya.options()) {
                deEste.putIfAbsent(o.code(),
                        new ShippingOption(o.code(), o.name(), Math.multiplyExact(o.amountUsdCents(), e.getValue()),
                                o.etaMinDays(), o.etaMaxDays(), o.carrier(), o.lineType()));
            }
            if (acumulado == null) {
                acumulado = deEste;
                continue;
            }
            java.util.Map<String, ShippingOption> siguiente = new java.util.LinkedHashMap<>();
            for (ShippingOption previa : acumulado.values()) {
                ShippingOption otra = deEste.get(previa.code());
                if (otra != null) {
                    siguiente.put(previa.code(), new ShippingOption(previa.code(), previa.name(),
                            Math.addExact(previa.amountUsdCents(), otra.amountUsdCents()),
                            Math.max(previa.etaMinDays(), otra.etaMinDays()),
                            Math.max(previa.etaMaxDays(), otra.etaMaxDays()), previa.carrier(), previa.lineType()));
                }
            }
            acumulado = siguiente;
        }
        if (acumulado == null || acumulado.isEmpty()) {
            return null;
        }
        List<ShippingOption> opciones = new ArrayList<>(acumulado.values());
        ShippingOption barata = opciones.stream().min(java.util.Comparator.comparingInt(ShippingOption::amountUsdCents))
                .orElseThrow();
        return new ShippingQuote(true, pais, barata.amountUsdCents(), primera.carrier(), primera.serviceName(),
                barata.etaMinDays(), barata.etaMaxDays(), primera.zone(), opciones);
    }

    /**
     * Le pregunta a un transportista, quitando de su respuesta las líneas que no admiten la mercancía.
     *
     * <p>Devuelve {@code null} si no puede o no debe usarse, y <b>nunca propaga su fallo</b>: perder las
     * opciones de un transportista es una molestia; perder también las del otro es perder la venta.
     */
    private ShippingQuote cotizarCon(FulfillmentProvider transportista, String pais,
            FulfillmentProvider.ParcelSpec bulto, List<ProductEntity> productos) {
        try {
            if (!transportista.isSupported(pais)) {
                return null;
            }
            ShippingQuote suya = transportista.quote(pais, bulto);
            if (suya == null || !suya.supported()) {
                return null;
            }
            if (suya.options().isEmpty()) {
                // Cotización de reserva por tabla de zonas: da un precio pero ningún canal. Antes se
                // saltaba el filtro de mercancía y llegaba al checkout como si fuese contratable; con
                // ella nacía un pedido sin canal que al despachar caía en el transportista por defecto,
                // sin mirar qué llevaba. Sin canal por el que despachar no hay nada que vender.
                log.warn("{} solo cotiza a {} por su tabla de zonas, sin ningún canal: no se ofrece",
                        transportista.nombre(), pais);
                return null;
            }
            List<ShippingOption> admitidas = new ArrayList<>();
            for (ShippingOption opcion : suya.options()) {
                if (elegibilidad.admiteCanal(transportista.nombre(), opcion.code(), productos,
                        bulto != null && bulto.withBattery())) {
                    // Se sella aquí: el transportista construye sus opciones sin saber con qué nombre
                    // se le conoce dentro de la plataforma, y sin ese sello no se sabría a quién pedirle
                    // la guía cuando el cliente elija.
                    admitidas.add(opcion.con(transportista.nombre())
                            .conLinea(elegibilidad.tipoDeLinea(transportista.nombre(), opcion.code())));
                }
            }
            if (admitidas.isEmpty()) {
                // Ofrecía líneas y ninguna admite ESTA mercancía: este transportista no puede llevarla.
                // Devolver su cotización sin opciones dejaba viva su cabecera —importe y plazo—, y el
                // checkout cobraba ese porte sin ningún canal por el que despachar después.
                return null;
            }
            return new ShippingQuote(suya.supported(), suya.countryCode(), suya.amountUsdCents(), suya.carrier(),
                    suya.serviceName(), suya.etaMinDays(), suya.etaMaxDays(), suya.zone(), admitidas);
        } catch (RuntimeException e) {
            log.warn("El transportista {} no pudo cotizar a {}: {}", transportista.nombre(), pais, e.getMessage());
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
    private static List<ShippingOption> sinLineasDeBateriaSiHayOtra(List<ShippingOption> opciones) {
        List<ShippingOption> sinBateria = opciones.stream()
                .filter(opcion -> opcion.lineType() != TipoDeLinea.CON_BATERIA).toList();
        return sinBateria.isEmpty() ? opciones : new ArrayList<>(sinBateria);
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
    private static List<ShippingOption> sinLineasRepetidas(List<ShippingOption> opciones) {
        LinkedHashMap<String, ShippingOption> porPlazo = new LinkedHashMap<>();
        for (ShippingOption opcion : opciones) {
            String clave = opcion.etaMinDays() + "-" + opcion.etaMaxDays();
            ShippingOption anterior = porPlazo.get(clave);
            if (anterior == null || opcion.amountUsdCents() < anterior.amountUsdCents()) {
                porPlazo.put(clave, opcion);
            }
        }
        return new ArrayList<>(porPlazo.values());
    }

    /**
     * De más barata a más cara y, a igual precio, la que llega antes.
     *
     * <p>El desempate por plazo no es un adorno: sin él, dos opciones al mismo precio salen en el orden
     * en que respondieron los transportistas, que cambia entre peticiones, y el cliente ve la lista
     * bailar al recargar.
     */
    private static List<ShippingOption> ordenar(List<ShippingOption> opciones) {
        List<ShippingOption> ordenadas = new ArrayList<>(opciones);
        ordenadas.sort(Comparator.comparingInt(ShippingOption::amountUsdCents)
                .thenComparingInt(ShippingOption::etaMaxDays).thenComparingInt(ShippingOption::etaMinDays));
        return ordenadas;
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
    private List<ShippingOption> lasMasBaratas(List<ShippingOption> ordenadas) {
        if (maxOpciones <= 0 || ordenadas.size() <= maxOpciones) {
            return ordenadas;
        }
        return new ArrayList<>(ordenadas.subList(0, maxOpciones));
    }
}
