package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.api.exception.BusinessException;
import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Bin;
import com.nexaplatform.dropshipping.application.service.ParcelSplitter.Unit;
import com.nexaplatform.dropshipping.application.service.ValorDeclaradoDelPedido.Entrada;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Parte los bultos que, con lo que se les añade al declarar, llegarían al tope del transportista
 * (19-dic-2026).
 *
 * <p>El transportista rechaza un paquete cuyo valor DECLARADO alcanza su tope (UE: el menor de 150 EUR y
 * 155 USD; México: 300 USD). Desde que el valor declarado incluye el porte y los derechos cobrados
 * ({@link ValorDeclaradoDelPedido}), un bulto con 140 $ de mercancía ya no cabe aunque la mercancía sí. Aquí
 * se PARTE: se pasan unidades a un bulto nuevo hasta que el valor declarado de cada uno queda por debajo. Nunca se
 * bloquea la compra. El bulto extra paga su porte y sus derechos, y el checkout los cobra porque cuenta con
 * este MISMO reparto que la emisión de guías.
 *
 * <p><b>La circularidad.</b> El valor declarado de un bulto depende del porte y de los derechos, y estos
 * dependen de cuántos bultos haya. Se resuelve así:
 * <ul>
 *   <li>Esta función es pura y recibe el porte y el arancel TOTALES ya cobrados. El porte se atribuye a cada
 *       bulto por su peso (la tarifa por bulto solo se conoce al cotizar) y los derechos por partidas.</li>
 *   <li>Parte SIEMPRE del reparto por peso, nunca de un reparto ya partido: así el resultado depende solo
 *       de (reparto por peso, totales) y es idéntico en el checkout y en la emisión.</li>
 *   <li>El checkout itera: reparte con los totales conocidos, vuelve a cotizar los bultos resultantes, y
 *       repite hasta que el número de bultos deja de crecer ({@link CheckoutTotalsService}). Como más
 *       bultos solo suben los totales y estos solo pueden partir más, la iteración es monótona y acaba. Los
 *       totales que se guardan en el pedido son los de la última vuelta, y con ellos la emisión reproduce
 *       exactamente el mismo reparto.</li>
 * </ul>
 */
@Slf4j
public final class RepartoPorTopeDeclarado {

    private RepartoPorTopeDeclarado() {
    }

    /**
     * @param porPeso            el reparto por límites físicos del canal
     * @param topeCents          el tope por bulto en céntimos USD (se rechaza a partir de él); {@code <= 0} = sin tope
     * @param descuentoCents     descuento del pedido
     * @param porteCobradoCents  porte total cobrado
     * @param arancelCobradoCents arancel total cobrado
     * @return los mismos bultos si ninguno llega al tope, o el reparto partido
     */
    public static List<Bin> aplica(List<Bin> porPeso, int topeCents, int descuentoCents, int porteCobradoCents,
            int arancelCobradoCents) {
        if (topeCents <= 0 || porPeso == null || porPeso.isEmpty()) {
            return porPeso;
        }
        List<List<Unit>> bultos = new ArrayList<>();
        for (Bin bin : porPeso) {
            bultos.add(new ArrayList<>(bin.units()));
        }
        boolean partido = false;
        // Cada vuelta pasa UNA unidad a un bulto nuevo y recalcula el valor declarado de todo el pedido. Sin
        // tope, miles de unidades caras volvían el checkout cuadrático (revisión de seguridad, 19-dic-2026): se
        // para al llegar al tope de bultos de la cotización, que por encima rechaza el pedido de todos modos.
        int vueltas = Math.min(bultos.stream().mapToInt(List::size).sum(), FulfillmentRouter.MAX_BULTOS_POR_PEDIDO);
        for (int v = 0; v < vueltas && bultos.size() < FulfillmentRouter.MAX_BULTOS_POR_PEDIDO; v++) {
            int exceso = bultoQueLlegaAlTope(bultos, topeCents, descuentoCents, porteCobradoCents, arancelCobradoCents);
            if (exceso < 0) {
                break;
            }
            List<Unit> origen = bultos.get(exceso);
            // Se mueve la de MAYOR valor neto; a igual valor exacto, la de menor lineIndex y luego la de menor clave, para
            // que no decida el orden en que lleguen. El céntimo del prorrateo sí puede romper un empate entre unidades de
            // igual precio, y no importa: cobro y emisión reparten las MISMAS unidades netas.
            Unit mover = origen
                    .stream().max(
                            Comparator.comparingInt(Unit::valueCents)
                                    .thenComparing(
                                            Comparator.comparingInt(Unit::lineIndex).reversed())
                                    .thenComparing(Comparator
                                            .comparing(Unit::clave,
                                                    Comparator.nullsFirst(Comparator.<String>naturalOrder()))
                                            .reversed()))
                    .orElseThrow();
            origen.remove(mover);
            bultos.add(new ArrayList<>(List.of(mover)));
            partido = true;
        }
        if (bultos.size() >= FulfillmentRouter.MAX_BULTOS_POR_PEDIDO && bultoQueLlegaAlTope(bultos, topeCents,
                descuentoCents, porteCobradoCents, arancelCobradoCents) >= 0) {
            // FALLA CERRADO: al tope de bultos y todavía hay uno que el transportista rechazaría. No se devuelve un
            // reparto que incumple el tope; se rechaza como cualquier pedido que ningún canal admite.
            throw new BusinessException(ErrorCode.SHIPPING_NOT_AVAILABLE.name(),
                    "Ningún canal de transporte admite este pedido para el destino indicado.");
        }
        if (!partido) {
            return porPeso;
        }
        log.debug("Reparto por tope de valor declarado: {} bulto(s) por peso pasan a {}", porPeso.size(),
                bultos.size());
        return bultos.stream().map(ParcelSplitter::binDe).toList();
    }

    /** El primer bulto con varias unidades cuyo valor declarado alcanza el tope; -1 si ninguno. */
    private static int bultoQueLlegaAlTope(List<List<Unit>> bultos, int tope, int descuento, int porte, int arancel) {
        List<List<ValorDeclaradoDelPedido.Unidad>> entrada = new ArrayList<>();
        for (List<Unit> bulto : bultos) {
            entrada.add(bulto.stream()
                    .map(u -> new ValorDeclaradoDelPedido.Unidad(u.weightGrams(), u.valueCents(), u.clave())).toList());
        }
        List<ValorDeclaradoDelPedido.Bulto> reparto = ValorDeclaradoDelPedido
                .reparte(new Entrada(entrada, null, descuento, porte, arancel, true));
        for (int b = 0; b < bultos.size(); b++) {
            if (bultos.get(b).size() > 1 && reparto.get(b).valorCents() >= tope) {
                return b;
            }
        }
        return -1;
    }
}
