package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * One chunk of a sediment pass, upstream first: what is loose at each node and what its donors handed on settles, stays in a
 * lake, leaves at a base node or goes on to the receiver. The rules are those of {@link SedimentTransport}. The fields that
 * the walk leaves behind are node heights and counts of this chunk.
 */
final class SedimentWalk {
    static final int NO_DEPOSIT = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET;
    /** A mouth exporting less than this (node heights) lays no shoal. */
    static final double SHOAL_MIN = 1.0e-3;
    private static final int RESOLVES = NodeFlags.LAKE_OUTLET | NodeFlags.BASE | NodeFlags.LAKE;

    /** Per lake: what it holds until its outlet comes. A lake lies in one chunk with its outlet. */
    static final class Holds {
        private double[] sum = {};
        private int[][] nodes = {};
        private int[] count = {};
        /** The first node outside the lake that a lake node passed on to while the lake held proposals, or -1. */
        private int[] exit = {};
        /** First routed source of held sediment, used if none reached an exit in the pass. */
        private int[] source = {};

        void reserve(int lakes) {
            if (sum.length < lakes) {
                int size = Math.max(lakes, 2 * sum.length);
                sum = new double[size];
                nodes = Arrays.copyOf(nodes, size);
                count = new int[size];
                exit = new int[size];
                source = new int[size];
            }
            Arrays.fill(exit, -1);
        }

        long heldBytes() {
            long bytes = SolverColumns.bytes(sum) + SolverColumns.bytes(count) + SolverColumns.bytes(exit) + SolverColumns.bytes(source);
            for (int[] list : nodes) bytes += SolverColumns.bytes(list);
            return bytes;
        }

        private void add(int lake, int node) {
            int[] list = nodes[lake];
            int size = count[lake]++;
            if (list == null) nodes[lake] = list = new int[16];
            else if (size == list.length) nodes[lake] = list = Arrays.copyOf(list, 2 * size);
            list[size] = node;
        }
    }

    double released, deposited, lakeFill, exported, passedThrough, carried, ringOffers, dryHeadOffers;
    long lakesCapped, lakesUnresolved, lakesUnresolvedExported;
    /** The base nodes that may lay a shoal of what lies on them in the flux column. */
    int[] mouths = new int[16];
    int mouthCount;

    private final ErosionState st;
    private final FlowRouting routing;
    private final ErosionParameters p;
    private final LakeRooms rooms;
    private final Holds holds;
    private final SedimentTransport.RingBudget rings;
    private final SedimentTransport.LakeHeadBudget heads;
    // What the nodes received from their donors, and what lake nodes hold.
    private final float[] flux, held;
    private final Lattice lattice;
    private final double support, perCell, lambda;
    // The lakes of this chunk that hold something, each once, or resolved since.
    private int[] lakes = new int[8];
    private int lakeCount;

    SedimentWalk(ErosionState st, FlowRouting routing, ErosionParameters p, LakeRooms rooms, Holds holds, float[] flux, float[] held,
                 SedimentTransport.RingBudget rings, SedimentTransport.LakeHeadBudget heads) {
        this.st = st;
        this.routing = routing;
        this.p = p;
        this.rooms = rooms;
        this.holds = holds;
        this.flux = flux;
        this.held = held;
        this.rings = rings;
        this.heads = heads;
        lattice = st.lattice;
        support = lattice.cellArea();
        perCell = p.transportCoefficient / support;
        lambda = p.settlementLength();
    }

    void run(int from, int to) {
        for (int k = to - 1; k >= from; k--) visit(routing.stack[k]);
        layUnresolvedLakes();
    }

    private void visit(int i) {
        float in = flux[i], own = st.supply.get(i);
        byte f = st.flags[i];
        // A lake's outlet (a land node flagged so, a base node or another lake's node beside the lake) lays the
        // lake's held proposals.
        double passed = lakeCount > 0 && (f & RESOLVES) != 0 ? resolveBeside(i) : 0.0;
        if (in == 0f && own == 0f && passed == 0.0) return;
        flux[i] = 0f;
        st.supply.set(i, 0f);
        double inflow = in + passed;
        double s = inflow + own;
        released += own;
        if ((f & NodeFlags.BASE) != 0) {
            if (s > 0.0) leave(i, s);
            return;
        }
        int r = routing.receiver[i];
        if (s > 0.0) {
            if ((f & NodeFlags.LAKE) != 0) s = crossLake(i, r, s);
            else if ((f & NO_DEPOSIT) == 0 && st.epochLandAllowed(i)) s = settle(i, r, s, inflow);
        }
        if (heads != null && s > 0.0 && (f & NodeFlags.LAKE_OUTLET) == 0 && st.lakeId.get(i) < 0 && st.lakeId.get(r) >= 0) s = enterLake(i, r, s);
        if (s > 0.0) handOn(i, r, s);
    }

    private double resolveBeside(int i) {
        int x = i % lattice.width, z = i / lattice.width;
        double passed = 0.0;
        for (int k = 0; k < 8; k++) {
            int xx = x + Lattice.DX[k], zz = z + Lattice.DZ[k];
            if (xx < 0 || zz < 0 || xx >= lattice.width || zz >= lattice.height) continue;
            int id = st.lakeId.get(i + lattice.offset[k]);
            if (id >= 0 && st.lakeOutlet[id] == i && holds.sum[id] > 0.0) passed += resolve(id);
        }
        return passed;
    }

    private void leave(int i, double s) {
        exported += s;
        if (st.seaFill == null || !(routing.area[i] >= p.areaChannel) || !(s * p.seaDepositShare >= SHOAL_MIN)
            || !SedimentTransport.seaFloor(st, i)) return;
        flux[i] = (float) s;
        if (mouthCount == mouths.length) mouths = Arrays.copyOf(mouths, mouthCount * 2);
        mouths[mouthCount++] = i;
    }

    private double crossLake(int i, int r, double s) {
        int id = st.lakeId.get(i);
        if (id < 0) return s;
        // A lake with room under its caps holds a proposal: the share 1 - exp(-d / L) of what this link
        // carries, up to lakeFillDepth under the level, spread over the node and its 8-neighbours of the same
        // lake by their room (a fan under water); which nodes are lake never depends on the fill.
        if (rooms.open(id)) s = holdFan(id, i, s);
        if (holds.sum[id] > 0.0 && holds.exit[id] < 0 && st.lakeId.get(r) != id) holds.exit[id] = r;
        return s;
    }

    private double settle(int i, int r, double s, double inflow) {
        float[] z = st.z;
        double d = lattice.distance[routing.direction[i]];
        double slope = Math.max(0.0, (double) z[i] - z[r]) / d;
        double capacity = perCell * routing.area[i] * slope;
        if (!(s > capacity) || st.minElevation != null && st.minElevation.get(i) != Float.NEGATIVE_INFINITY) return s;
        // At most the raise at which the steeper link to the receiver carries the rest (implicit in the
        // node's own height): a large river aggrades a little, a small stream at a slope break a lot.
        double want = SedimentTransport.ordinaryDryOffer(s - capacity, d, lambda, routing.area[i], perCell);
        // Only what the donors brought settles here: a node's own loosened material moves on at least one
        // link, so a cut is never refilled in place.
        want = Math.min(want, inflow);
        float low = lowestDonor(i);
        double dep = Math.min(want, (double) low - p.epsilon - z[i]);
        if (!(dep > 0.0)) return s;
        if (rings != null) {
            double offered = dep * support;
            double heldForRings = rings.hold(i, offered);
            if (!(heldForRings >= 0 && heldForRings <= offered)) throw refusal("Ring reservation exceeds real settling volume at ", i);
            double reserved = heldForRings / support;
            s -= reserved;
            dep -= reserved;
            ringOffers += reserved;
            if (!(dep > 0.0)) return s;
        }
        float raised = (float) (z[i] + dep);
        double got = (double) raised - z[i];
        if (!(got > 0.0 && raised < low)) return s;
        z[i] = raised;
        st.alluvium[i] += (float) got;
        st.deposited.add(i, (float) got);
        deposited += got;
        return s - got;
    }

    // All its donors' deposits are already laid: they come first in the pass.
    private float lowestDonor(int i) {
        float low = Float.POSITIVE_INFINITY;
        for (int offset : lattice.offset) {
            int j = i + offset;
            if (routing.receiver[j] == i && st.z[j] < low) low = st.z[j];
        }
        return low;
    }

    private double enterLake(int i, int r, double s) {
        int lake = st.lakeId.get(r);
        float level = st.lakeLevel[lake], z = st.z[i];
        if (!(z > level) || !(((double) z - level) / lattice.distance[routing.direction[i]] <= p.alluvialSlope)) return s;
        double offered = s * support;
        double heldAtInlet = heads.hold(i, r, lake, offered);
        if (!(heldAtInlet >= 0 && heldAtInlet <= offered)) throw refusal("Lake-head reservation exceeds routed inlet volume at ", i);
        double reserved = heldAtInlet / support;
        dryHeadOffers += reserved;
        return s - reserved;
    }

    private void handOn(int i, int r, double s) {
        float before = flux[r];
        flux[r] += (float) s;
        if (routing.materialPorts != null) routing.materialPorts.transfer(i, r, ((double) flux[r] - before) * support);
    }

    private static IllegalStateException refusal(String text, int at) { return new IllegalStateException(text + at); }

    /** Holds lake node i's proposal in the lake around it and returns what is left of s. Weights are the rooms before this
     * pass (linear in what arrives); each node takes at most what is left of its room. */
    private double holdFan(int id, int i, double s) {
        double total = 0.0;
        for (int k = -1; k < 8; k++) {
            int j = k < 0 ? i : i + lattice.offset[k];
            if (k >= 0 && st.lakeId.get(j) != id) continue;
            double room = room(id, j);
            if (room > 0.0) total += room;
        }
        if (!(total > 0.0)) return s;
        double want = -s * Math.expm1(-lattice.distance[routing.direction[i]] / rooms.length[id]);
        for (int k = -1; k < 8; k++) {
            int j = k < 0 ? i : i + lattice.offset[k];
            if (k < 0 || st.lakeId.get(j) == id) s -= hold(id, i, j, want, total);
        }
        return s;
    }

    private double room(int id, int j) {
        return ((double) st.lakeLevel[id] - st.lakeFillDepthAt(j, p.lakeFillDepth)) - ((double) st.bedAt(j) + st.lakeBedFill.get(j));
    }

    private double hold(int id, int i, int j, double want, double total) {
        double room = room(id, j);
        double left = room - held[j];
        if (!(left > 0.0)) return 0.0;
        float next = (float) (held[j] + Math.min(left, want * room / total));
        double got = (double) next - held[j];
        if (!(got > 0.0)) return 0.0;
        if (held[j] == 0f) holds.add(id, j);
        held[j] = next;
        if (holds.sum[id] == 0.0) {
            holds.source[id] = i;
            if (lakeCount == lakes.length) lakes = Arrays.copyOf(lakes, lakeCount * 2);
            lakes[lakeCount++] = id;
        }
        holds.sum[id] += got;
        return got;
    }

    /** Lakes whose recorded outlet did not resolve them (the lake drained over another rim between lake updates, or the
     * outlet came first): their proposals are laid within the caps, the rest set loose at the lake's actual exit. */
    private void layUnresolvedLakes() {
        for (int q = 0; q < lakeCount; q++) {
            int id = lakes[q];
            if (!(holds.sum[id] > 0.0)) continue;
            int x = holds.exit[id];
            if (x < 0) {
                // Follow the first proposal's route when the lake held all incoming sediment upstream.
                x = holds.source[id];
                while (x >= 0 && st.lakeId.get(x) == id) x = routing.receiver[x];
                if (x < 0) throw refusal("No routed exit for lake ", id);
            }
            double refused = resolve(id);
            if ((st.flags[x] & NodeFlags.BASE) == 0) {
                float loose = st.supply.get(x), next = (float) (loose + refused);
                double got = (double) next - loose;
                st.supply.set(x, next);
                carried += got;
                exported += refused - got;
            } else {
                exported += refused;
                lakesUnresolvedExported++;
            }
            lakesUnresolved++;
        }
    }

    /**
     * Lays lake id's held proposals scaled by min(1, room under its cap / held), the same factor on every node; returns
     * what is refused (it passes on from the outlet). The lake lies in this chunk.
     */
    private double resolve(int id) {
        double sum = holds.sum[id];
        double room = Math.max(0.0, rooms.capacity[id] - rooms.filled[id]);
        double factor = sum <= room ? 1.0 : room / sum;
        SparseColumn fill = st.lakeBedFill;
        int[] nodes = holds.nodes[id];
        double got = 0.0;
        for (int q = 0, c = holds.count[id]; q < c; q++) {
            int j = nodes[q];
            float hj = held[j];
            held[j] = 0f;
            float laid = fill.get(j), next = (float) (laid + factor * hj);
            double add = (double) next - laid;
            if (add > 0.0) {
                fill.set(j, next);
                got += add;
            }
        }
        holds.count[id] = 0;
        holds.sum[id] = 0.0;
        holds.exit[id] = -1;
        rooms.filled[id] += got;
        lakeFill += got;
        if (factor < 1.0) lakesCapped++;
        double refused = Math.max(0.0, sum - got);
        passedThrough += refused;
        return refused;
    }
}
