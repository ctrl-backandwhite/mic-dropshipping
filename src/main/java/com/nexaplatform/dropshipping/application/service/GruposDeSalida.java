package com.nexaplatform.dropshipping.application.service;

import com.nexaplatform.dropshipping.domain.enums.PackServiceType;
import com.nexaplatform.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Agrupa los bultos de un pedido en pedidos de almacén (Yunfulfillment).
 *
 * <p>El almacén solo admite UN servicio por pedido de almacén: un paquete a una YT (reempaquetar), un
 * paquete a varias YT (dividir) o varios paquetes a una YT (consolidar). «Varios paquetes a varias YT»
 * está cerrado. Como cada pedido de cliente se reparte en bultos de 2 kg y cada bulto lleva su guía, hay
 * que partir el pedido en GRUPOS DE SALIDA que el almacén sí sepa hacer.
 *
 * <p><b>Regla.</b> Se forma un grafo con dos clases de nodos —las compras al proveedor (un paquete de
 * entrada cada una) y los bultos con su guía— y una arista entre un bulto y cada compra de la que lleva
 * alguna línea. Cada componente conexo es un pedido de almacén. Un bulto sin ninguna compra vigente se
 * ignora; una compra sin ningún bulto queda sola, sin guías, y se tratará como un problema.
 */
public final class GruposDeSalida {

    /**
     * Largo máximo de la nota. La documentación de la API no declara límite para {@code comment}; este
     * tope es de prudencia, para que una nota enorme no sea lo que haga fallar la orden entera.
     */
    public static final int MAX_NOTA = 500;

    public static final String NOTA_CONSOLIDAR = "Consolidar en un solo envío";

    private GruposDeSalida() {
    }

    /** Un bulto del pedido: su guía y cuántas unidades de cada línea del pedido lleva. */
    public record Bulto(int sequenceNo, String guia, Map<UUID, Integer> unidadesPorLinea) {
    }

    /**
     * Un pedido de almacén: sus compras (paquetes de entrada) y sus bultos (guías de salida).
     *
     * @param numero posición del grupo en el pedido, de 1 en adelante, estable mientras no cambie el reparto
     */
    public record Grupo(int numero, List<SupplierPurchaseEntity> compras, List<Bulto> bultos) {

        public List<String> guias() {
            return bultos.stream().map(Bulto::guia).toList();
        }

        /** Varios paquetes de entrada y varias guías de salida: el almacén no lo hace. */
        public boolean mixto() {
            return compras.size() > 1 && bultos.size() > 1;
        }
    }

    /**
     * @param compras vigentes del pedido (no canceladas)
     * @param compraDeLinea qué compra cubre cada línea del pedido
     * @param bultos los bultos del pedido con su contenido
     */
    public static List<Grupo> agrupa(List<SupplierPurchaseEntity> compras, Map<UUID, UUID> compraDeLinea,
            List<Bulto> bultos) {
        int n = compras.size();
        int[] padre = new int[n + bultos.size()];
        for (int i = 0; i < padre.length; i++) {
            padre[i] = i;
        }
        Map<UUID, Integer> indiceDeCompra = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            indiceDeCompra.put(compras.get(i).getId(), i);
        }
        boolean[] conCompra = new boolean[bultos.size()];
        for (int b = 0; b < bultos.size(); b++) {
            for (UUID linea : bultos.get(b).unidadesPorLinea().keySet()) {
                Integer compra = indiceDeCompra.get(compraDeLinea.get(linea));
                if (compra != null) {
                    une(padre, n + b, compra);
                    conCompra[b] = true;
                }
            }
        }
        Map<Integer, List<SupplierPurchaseEntity>> comprasPorRaiz = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            comprasPorRaiz.computeIfAbsent(raiz(padre, i), k -> new ArrayList<>()).add(compras.get(i));
        }
        Map<Integer, List<Bulto>> bultosPorRaiz = new LinkedHashMap<>();
        for (int b = 0; b < bultos.size(); b++) {
            if (conCompra[b]) {
                bultosPorRaiz.computeIfAbsent(raiz(padre, n + b), k -> new ArrayList<>()).add(bultos.get(b));
            }
        }
        List<Grupo> sinNumerar = new ArrayList<>();
        for (Map.Entry<Integer, List<SupplierPurchaseEntity>> e : comprasPorRaiz.entrySet()) {
            List<Bulto> suyos = new ArrayList<>(bultosPorRaiz.getOrDefault(e.getKey(), List.of()));
            suyos.sort(Comparator.comparingInt(Bulto::sequenceNo));
            sinNumerar.add(new Grupo(0, e.getValue(), suyos));
        }
        // La numeración sigue el orden de los bultos —el primero que sale es el grupo 1— y deja al final lo
        // que no tiene ninguno. Es estable mientras no cambie el reparto, y de ella cuelga la clave
        // (pedido, grupo) con la que se registra cada pedido de almacén.
        sinNumerar.sort(Comparator
                .comparingInt(g -> g.bultos().isEmpty() ? Integer.MAX_VALUE : g.bultos().get(0).sequenceNo()));
        List<Grupo> out = new ArrayList<>();
        for (int i = 0; i < sinNumerar.size(); i++) {
            Grupo g = sinNumerar.get(i);
            out.add(new Grupo(i + 1, g.compras(), g.bultos()));
        }
        return out;
    }

    /**
     * El servicio del almacén que hace este grupo; {@code null} si ninguno lo hace (sin guías, o varios
     * paquetes a varias guías).
     */
    public static PackServiceType servicio(Grupo g) {
        if (g.bultos().isEmpty() || g.mixto()) {
            return null;
        }
        if (g.compras().size() > 1) {
            return PackServiceType.CONSOLIDATE;
        }
        return g.bultos().size() > 1 ? PackServiceType.SPLIT : PackServiceType.REPACKAGING;
    }

    /**
     * La nota del pedido de almacén. El reempaquetado no admite nota; el consolidado dice que va junto; la
     * división dice qué va en cada guía: {@code «YT1: SKU-A×2, SKU-B×1; YT2: SKU-A×3»}.
     *
     * <p>Si no cabe en {@link #MAX_NOTA} se resume en unidades por guía, y si aun así no cabe se corta.
     */
    public static String nota(Grupo g, Map<UUID, String> etiquetaDeLinea) {
        PackServiceType servicio = servicio(g);
        if (servicio == PackServiceType.CONSOLIDATE) {
            return NOTA_CONSOLIDAR;
        }
        if (servicio != PackServiceType.SPLIT) {
            return "";
        }
        List<String> detalle = new ArrayList<>();
        List<String> resumen = new ArrayList<>();
        for (Bulto b : g.bultos()) {
            // Ordenado por etiqueta: la nota no puede cambiar de un cálculo a otro, y se compara al aclarar.
            Map<String, Integer> porEtiqueta = new TreeMap<>();
            int total = 0;
            for (Map.Entry<UUID, Integer> e : b.unidadesPorLinea().entrySet()) {
                porEtiqueta.merge(etiquetaDeLinea.getOrDefault(e.getKey(), "línea"), e.getValue(), Integer::sum);
                total += e.getValue();
            }
            List<String> lineas = new ArrayList<>();
            porEtiqueta.forEach((sku, uds) -> lineas.add(sku + "×" + uds));
            detalle.add(b.guia() + ": " + String.join(", ", lineas));
            resumen.add(b.guia() + ": " + total + " uds");
        }
        String completa = String.join("; ", detalle);
        if (completa.length() <= MAX_NOTA) {
            return completa;
        }
        String corta = String.join("; ", resumen);
        return corta.length() <= MAX_NOTA ? corta : corta.substring(0, MAX_NOTA);
    }

    private static int raiz(int[] padre, int i) {
        int r = i;
        while (padre[r] != r) {
            r = padre[r];
        }
        int actual = i;
        while (padre[actual] != r) {
            int siguiente = padre[actual];
            padre[actual] = r;
            actual = siguiente;
        }
        return r;
    }

    private static void une(int[] padre, int a, int b) {
        padre[raiz(padre, a)] = raiz(padre, b);
    }
}
