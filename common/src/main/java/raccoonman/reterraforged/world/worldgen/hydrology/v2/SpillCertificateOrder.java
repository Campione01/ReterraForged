package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** Canonical witnesses after scalar minimax. No height sampler, panel ID or worker order participates. */
final class SpillCertificateOrder {
    record Identity(long surfaceVersion, long ownershipIdentity, long wetBoundaryVersion,
                    long receiverBranchVersion, long terminalSetVersion) {}

    /** A legal exit reaches a terminal directly or via a certified lower escape. Branch and
     * provenance are stable source keys. A continuation into this plateau must be expanded. */
    record Exit(boolean legal, long terminalKey, Terminal terminalKind, long continuation,
                long branchKey, long provenance) {}

    /** Immutable for the pass. One slot per world column, including shared panel edges.
     * Supply all admissible undirected equal-escape edges and all exit proposals. */
    interface Graph {
        int size();
        long column(int slot);
        float escape(int slot);
        int degree(int slot);
        int neighbor(int slot, int edge);
        int exits(int slot);
        Exit exit(int slot, int index);
    }

    /** Component identity is (identity.surfaceVersion, componentKey). Publish only after
     * resolve succeeds, and reuse only under the complete matching identity. */
    @FunctionalInterface
    interface Sink {
        void accept(Identity identity, long componentKey, long column, int escapeHeightBits,
                    Exit exit, long nextColumn, int rank);
    }

    private final int[] queue, rank, next, root;

    /** Caller accounts for the graph, identity and certificate destination separately. */
    static long workspaceBytes(int capacity) {
        if (capacity < 0) throw new IllegalArgumentException("Negative witness capacity");
        return 64L + 4 * BlockCompositionAssembly.Lease.array(4L * capacity);
    }

    SpillCertificateOrder(int capacity) {
        if (capacity < 0) throw new IllegalArgumentException("Negative witness capacity");
        queue = new int[capacity];
        rank = new int[capacity];
        next = new int[capacity];
        root = new int[capacity];
    }

    void resolve(Identity identity, Graph graph, Sink sink) {
        Objects.requireNonNull(identity);
        int size = graph.size();
        if (size < 0 || size > queue.length) throw new IllegalArgumentException("Spill witness capacity exceeded");
        Arrays.fill(rank, 0, size, -1);
        for (int start = 0; start < size; start++) {
            if (rank[start] != -1) continue;
            int count = collect(graph, start, size);
            long component = graph.column(start);
            for (int i = 1; i < count; i++) component = Math.min(component, graph.column(queue[i]));
            route(graph, count, seeds(graph, count));
            for (int i = 0; i < count; i++) {
                int p = queue[i], r = root[p];
                Exit exit = graph.exit(r, ~next[r]);
                long to = p == r ? exit.continuation() : graph.column(next[p]);
                sink.accept(identity, component, graph.column(p), Float.floatToRawIntBits(graph.escape(p)),
                    exit, to, rank[p]);
            }
        }
    }

    /** -1 unseen, -2 in this component, nonnegative once ranked. */
    private int collect(Graph graph, int start, int size) {
        float level = graph.escape(start);
        if (!Float.isFinite(level)) throw new IllegalArgumentException("Nonfinite witness level");
        int tail = 1;
        queue[0] = start;
        rank[start] = -2;
        for (int i = 0; i < tail; i++) {
            int p = queue[i];
            for (int j = 0; j < graph.degree(p); j++) {
                int q = Objects.checkIndex(graph.neighbor(p, j), size);
                if (rank[q] == -2) continue;
                if (rank[q] >= 0 || SpillColumnOrder.compareHeight(level, graph.escape(q)) != 0)
                    throw new IllegalArgumentException("Invalid equal-escape edge");
                rank[q] = -2;
                queue[tail++] = q;
            }
        }
        return tail;
    }

    /** Compact the roots of the best terminal into the consumed prefix. At a root, next
     * stores the complemented exit index. No world column key is reserved as a sentinel. */
    private int seeds(Graph graph, int count) {
        Exit best = null;
        int tail = 0;
        for (int i = 0; i < count; i++) {
            int p = queue[i];
            Exit local = null;
            for (int j = 0; j < graph.exits(p); j++) {
                Exit exit = graph.exit(p, j);
                if (!exit.legal() || exit.terminalKind() == null || exit.terminalKind() == Terminal.NONE) continue;
                if (local == null || compare(exit, local) < 0) {
                    local = exit;
                    next[p] = ~j;
                }
            }
            if (local == null) continue;
            int order = best == null ? -1 : terminal(local, best);
            if (order < 0) {
                best = local;
                tail = 0;
            }
            if (order <= 0) queue[tail++] = p;
        }
        if (tail == 0) throw new IllegalArgumentException("No legal exit for spill component");
        return tail;
    }

    private static int terminal(Exit a, Exit b) {
        int order = Long.compare(a.terminalKey(), b.terminalKey());
        return order != 0 ? order : a.terminalKind().compareTo(b.terminalKind());
    }

    private static int compare(Exit a, Exit b) {
        int order = terminal(a, b);
        if (order == 0) order = Long.compare(a.continuation(), b.continuation());
        if (order == 0) order = Long.compare(a.branchKey(), b.branchKey());
        return order != 0 ? order : Long.compare(a.provenance(), b.provenance());
    }

    /** FIFO finishes every proposal at distance d before expanding any vertex at d + 1. */
    private void route(Graph graph, int count, int tail) {
        for (int i = 0; i < tail; i++) {
            int p = queue[i];
            rank[p] = 0;
            root[p] = p;
        }
        for (int i = 0; i < tail; i++) {
            int p = queue[i], distance = rank[p] + 1;
            for (int j = 0; j < graph.degree(p); j++) {
                int q = graph.neighbor(p, j);
                if (rank[q] == -2) {
                    rank[q] = distance;
                    queue[tail++] = q;
                } else if (rank[q] != distance || graph.column(p) >= graph.column(next[q])) {
                    continue;
                }
                next[q] = p;
                root[q] = root[p];
            }
        }
        if (tail != count) throw new IllegalArgumentException("Incomplete spill plateau");
    }
}
