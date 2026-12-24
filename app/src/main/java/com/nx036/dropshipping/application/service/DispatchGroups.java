package com.nx036.dropshipping.application.service;

import com.nx036.dropshipping.domain.enums.PackServiceType;
import com.nx036.dropshipping.infrastructure.persistence.entity.SupplierPurchaseEntity;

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
public final class DispatchGroups {

    /**
     * Largo máximo de la nota. La documentación de la API no declara límite para {@code comment}; este
     * tope es de prudencia, para que una nota enorme no sea lo que haga fallar la orden entera.
     */
    public static final int MAX_NOTE = 500;

    public static final String CONSOLIDATE_NOTE = "Consolidar en un solo envío";

    private DispatchGroups() {
    }

    /** Un bulto del pedido: su guía y cuántas unidades de cada línea del pedido lleva. */
    public record Parcel(int sequenceNo, String waybill, Map<UUID, Integer> unitsPerLine) {
    }

    /**
     * Un pedido de almacén: sus compras (paquetes de entrada) y sus bultos (guías de salida).
     *
     * @param numero posición del grupo en el pedido, de 1 en adelante, estable mientras no cambie el reparto
     */
    public record Group(int numero, List<SupplierPurchaseEntity> purchases, List<Parcel> parcels) {

        public List<String> guias() {
            return parcels.stream().map(Parcel::waybill).toList();
        }

        /** Varios paquetes de entrada y varias guías de salida: el almacén no lo hace. */
        public boolean mixed() {
            return purchases.size() > 1 && parcels.size() > 1;
        }
    }

    /**
     * @param compras vigentes del pedido (no canceladas)
     * @param compraDeLinea qué compra cubre cada línea del pedido
     * @param bultos los bultos del pedido con su contenido
     */
    public static List<Group> agrupa(List<SupplierPurchaseEntity> purchases, Map<UUID, UUID> linePurchase,
            List<Parcel> parcels) {
        int n = purchases.size();
        int[] padre = new int[n + parcels.size()];
        for (int i = 0; i < padre.length; i++) {
            padre[i] = i;
        }
        Map<UUID, Integer> purchaseIndex = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            purchaseIndex.put(purchases.get(i).getId(), i);
        }
        boolean[] withPurchase = new boolean[parcels.size()];
        for (int b = 0; b < parcels.size(); b++) {
            for (UUID linea : parcels.get(b).unitsPerLine().keySet()) {
                Integer purchase = purchaseIndex.get(linePurchase.get(linea));
                if (purchase != null) {
                    une(padre, n + b, purchase);
                    withPurchase[b] = true;
                }
            }
        }
        Map<Integer, List<SupplierPurchaseEntity>> purchasesByRoot = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            purchasesByRoot.computeIfAbsent(raiz(padre, i), k -> new ArrayList<>()).add(purchases.get(i));
        }
        Map<Integer, List<Parcel>> parcelsByRoot = new LinkedHashMap<>();
        for (int b = 0; b < parcels.size(); b++) {
            if (withPurchase[b]) {
                parcelsByRoot.computeIfAbsent(raiz(padre, n + b), k -> new ArrayList<>()).add(parcels.get(b));
            }
        }
        List<Group> unnumbered = new ArrayList<>();
        for (Map.Entry<Integer, List<SupplierPurchaseEntity>> e : purchasesByRoot.entrySet()) {
            List<Parcel> itsOwnOnes = new ArrayList<>(parcelsByRoot.getOrDefault(e.getKey(), List.of()));
            itsOwnOnes.sort(Comparator.comparingInt(Parcel::sequenceNo));
            unnumbered.add(new Group(0, e.getValue(), itsOwnOnes));
        }
        // La numeración sigue el orden de los bultos —el primero que sale es el grupo 1— y deja al final lo
        // que no tiene ninguno. Es estable mientras no cambie el reparto, y de ella cuelga la clave
        // (pedido, grupo) con la que se registra cada pedido de almacén.
        unnumbered.sort(Comparator
                .comparingInt(g -> g.parcels().isEmpty() ? Integer.MAX_VALUE : g.parcels().get(0).sequenceNo()));
        List<Group> out = new ArrayList<>();
        for (int i = 0; i < unnumbered.size(); i++) {
            Group g = unnumbered.get(i);
            out.add(new Group(i + 1, g.purchases(), g.parcels()));
        }
        return out;
    }

    /**
     * El servicio del almacén que hace este grupo; {@code null} si ninguno lo hace (sin guías, o varios
     * paquetes a varias guías).
     */
    public static PackServiceType service(Group g) {
        if (g.parcels().isEmpty() || g.mixed()) {
            return null;
        }
        if (g.purchases().size() > 1) {
            return PackServiceType.CONSOLIDATE;
        }
        return g.parcels().size() > 1 ? PackServiceType.SPLIT : PackServiceType.REPACKAGING;
    }

    /**
     * La nota del pedido de almacén. El reempaquetado no admite nota; el consolidado dice que va junto; la
     * división dice qué va en cada guía: {@code «YT1: SKU-A×2, SKU-B×1; YT2: SKU-A×3»}.
     *
     * <p>Si no cabe en {@link #MAX_NOTE} se resume en unidades por guía, y si aun así no cabe se corta.
     */
    public static String note(Group g, Map<UUID, String> lineLabel) {
        PackServiceType service = service(g);
        if (service == PackServiceType.CONSOLIDATE) {
            return CONSOLIDATE_NOTE;
        }
        if (service != PackServiceType.SPLIT) {
            return "";
        }
        List<String> detail = new ArrayList<>();
        List<String> summary = new ArrayList<>();
        for (Parcel b : g.parcels()) {
            // Ordenado por etiqueta: la nota no puede cambiar de un cálculo a otro, y se compara al aclarar.
            Map<String, Integer> byLabel = new TreeMap<>();
            int total = 0;
            for (Map.Entry<UUID, Integer> e : b.unitsPerLine().entrySet()) {
                byLabel.merge(lineLabel.getOrDefault(e.getKey(), "línea"), e.getValue(), Integer::sum);
                total += e.getValue();
            }
            List<String> lineas = new ArrayList<>();
            byLabel.forEach((sku, units) -> lineas.add(sku + "×" + units));
            detail.add(b.waybill() + ": " + String.join(", ", lineas));
            summary.add(b.waybill() + ": " + total + " uds");
        }
        String complete = String.join("; ", detail);
        if (complete.length() <= MAX_NOTE) {
            return complete;
        }
        String shortText = String.join("; ", summary);
        return shortText.length() <= MAX_NOTE ? shortText : shortText.substring(0, MAX_NOTE);
    }

    private static int raiz(int[] padre, int i) {
        int r = i;
        while (padre[r] != r) {
            r = padre[r];
        }
        int actual = i;
        while (padre[actual] != r) {
            int next = padre[actual];
            padre[actual] = r;
            actual = next;
        }
        return r;
    }

    private static void une(int[] padre, int a, int b) {
        padre[raiz(padre, a)] = raiz(padre, b);
    }
}
