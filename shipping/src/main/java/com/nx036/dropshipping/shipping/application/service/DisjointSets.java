package com.nx036.dropshipping.shipping.application.service;

/** Nodos que se van uniendo: dos están en el mismo grupo si comparten raíz. */
public final class DisjointSets {

    private final int[] parent;

    public DisjointSets(int nodes) {
        parent = new int[nodes];
        for (int i = 0; i < nodes; i++) {
            parent[i] = i;
        }
    }

    public int root(int node) {
        int root = node;
        while (parent[root] != root) {
            root = parent[root];
        }
        int current = node;
        while (parent[current] != root) {
            int next = parent[current];
            parent[current] = root;
            current = next;
        }
        return root;
    }

    public void join(int a, int b) {
        parent[root(a)] = root(b);
    }
}
