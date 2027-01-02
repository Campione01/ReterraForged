package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;

import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.longs.LongHeapPriorityQueue;

/**
 * A lake stands no higher than the lowest way out of it over the ground of every block. Its level came from the lowest way over
 * nodes a whole spacing apart. Between two of them the land can hold a gully, and the height filters of the world wear the rim
 * after the solve, so the lake would stand over its real rim.
 */
public final class LakeRims {
    private static final String PART = "lake-rims";
    /** A way out at least this far under the level counts, in blocks. */
    private static final float LEAST = 1;
    /** Nodes from the rim to the lower land behind it, at most. */
    private static final int THIN = 2;
    /** Nodes from a thin rim that the way is followed, at most: from where a flat shore is deep to where the land behind is low. */
    private static final int REACH = 3;
    private static final int LANES = 4;
    private static final int MAX_LANES = 12;
    /** The visited bit and the heap entry of a block, including the overlap while the heap grows. */
    private static final int BLOCK_BYTES = 1 + 3 * Long.BYTES;

    /** A filtered survey whose compact lanes fit within the ordinary lane grant. */
    public interface TiledGround extends HydrologyInput.WornGround {
        /** Upper bound in bytes per concurrent lane. A single lane uses the ordinary grant. */
        long workingBytes();
        /** Open one pass sharing immutable heights, with a cancellation check per lane. */
        java.util.function.Function<Runnable, Lane> lanes(int count);
        /** Edge of one filtered tile in blocks. */
        int tileSide();
    }

    private final Thread coordinator = Thread.currentThread();
    private final HydrologyInput in;
    private final ErosionState state;
    private final FlowRouting flow;
    private final Lattice grid;
    private final int spacing, originX, originZ;
    /** Weight of each of the four nodes along an axis, by the block's place in the lattice cell. */
    private double[][] weight;
    private final BlockCompositionAssembly.Lease lease;
    private long reserved;

    /** A lake with a thin rim. The ends are nodes of lower land or of other lakes behind that rim. */
    private record Shore(int lake, int[] members, int[] cells, int[] ends) {}

    /** The lowest way to lower land, and the lowest way to each lake that is met before. Infinite for none. */
    private record Way(float land, int[] lakes, float[] over) {}

    private float escape(Way way, float[] levels) {
        float level = way.land;
        for (int i = 0; i < way.lakes.length; i++) {
            poll(i + 1);
            level = Math.min(level, Math.max(way.over[i], levels[way.lakes[i]]));
        }
        return level;
    }

    private LakeRims(HydrologyInput in, ErosionState state, FlowRouting flow) {
        this.in = in;
        this.state = state;
        this.flow = flow;
        grid = state.lattice;
        spacing = (int) in.spacing;
        originX = (int) in.originX;
        originZ = (int) in.originZ;
        lease = in.control.riverLease();
    }

    /**
     * Brings each lake down to its real way out. Call it once, after {@link ChannelStarts#prepare} and before the first network. What
     * rises out of the water becomes land at its old bed. Flow and areas stay. A pool that dries loses its outlet. Silt settles
     * only as high as the new level allows. A lake with a river at its outlet keeps its level, and so does one
     * where a river would lose its mouth.
     *
     * @return the lakes lowered; 0 where the input has no ground after the filters
     */
    public static int settle(HydrologyInput in, ErosionState state, FlowRouting flow, RowParallel rows) {
        if (in.wornGround == null || in.blockBase == null || state.starts == null || state.lakeCount == 0) return 0;
        if (in.spacing != (int) in.spacing || in.originX != (int) in.originX || in.originZ != (int) in.originZ) return 0;
        var rule = new LakeRims(in, state, flow);
        try {
            var shores = rule.shores();
            if (shores.length == 0) return 0;
            return rule.settle(shores, rule.lanes(shores, rows.threads()), rows);
        } finally {
            if (rule.reserved > 0) rule.lease.releaseReserved(PART, rule.reserved);
        }
    }

    private void reserve(long bytes) {
        lease.reserveRequired(PART, bytes);
        reserved += bytes;
    }

    private int lanes(Shore[] shores, int workers) {
        long[] largest = new long[Math.min(Math.min(Math.max(1, workers), shores.length), MAX_LANES)];
        long peak = 0;
        for (int i = 0; i < shores.length; i++) {
            poll(i);
            var shore = shores[i];
            // Window slots, the inner flood (slots, floor, cost and growing heap), and crossings being gathered.
            long cells = shore.cells.length;
            long search = cells * (32 + (long) BLOCK_BYTES * spacing * spacing)
                + 64L * shore.members.length + 24L * shore.ends.length;
            peak = Math.max(peak, search);
            // One index per eligible seed while another lane can look ahead.
            search += AdaptiveLeaves.arrayBytes((long) Integer.BYTES * shore.members.length);
            for (int k = 0; k < largest.length && search > 0; k++) {
                if (search <= largest[k]) continue;
                long smaller = largest[k];
                largest[k] = search;
                search = smaller;
            }
        }
        long bytes = in.wornGround.laneBytes() + 4096 + peak;
        reserve(bytes);
        int lanes = 1, limit = Math.min(Math.min(workers, LANES), shores.length);
        while (lanes < limit && lease.reserveIfFree(PART, bytes)) {
            reserved += bytes;
            lanes++;
        }
        if (lanes == 1 || !(in.wornGround instanceof TiledGround tiles)) return lanes;
        // Simultaneous searches occupy distinct shores. Ask only for the
        // difference after spending the original grant, without waiting.
        long room = lanes * bytes;
        int count = 0;
        for (long search : largest) {
            long need = tiles.workingBytes() + 4096 + search;
            if (room < need) {
                if (lanes < limit || !lease.reserveIfFree(PART, need - room)) break;
                reserved += need - room;
                room = need;
            }
            room -= need;
            count++;
        }
        return count;
    }

    private int settle(Shore[] shores, int lanes, RowParallel rows) {
        weight = new double[spacing][];
        for (int i = 0; i < spacing; i++) weight[i] = spline(i / (double) spacing);
        boolean metrics = Boolean.getBoolean("rtf.fluvial.memoryMetrics");
        LongAdder cpu = metrics ? new LongAdder() : null;
        var ways = new Way[shores.length];
        var worn = new HydrologyInput.WornGround.Lane[lanes];
        java.util.function.Function<Runnable, HydrologyInput.WornGround.Lane> factory =
            in.wornGround instanceof TiledGround tiles ? tiles.lanes(lanes) : in.wornGround::lane;
        // The order occupies the space for levels until the last search ends.
        int[] order = new int[shores.length];
        for (int i = 0; i < order.length; i++) {
            poll(i);
            order[i] = i;
        }
        if (lanes > 1) IntArrays.quickSort(order, (a, b) -> Integer.compare(shores[b].cells.length, shores[a].cells.length));
        var active = new AtomicReferenceArray<Front>(lanes);
        int helpers = lanes > 1 && in.wornGround instanceof TiledGround ? lanes - 1 : 0;
        rows.forLanes(lanes, shores.length + helpers, (lane, job) -> {
            long start = metrics ? EvolutionMetrics.threadCpu() : 0;
            if (worn[lane] == null) worn[lane] = factory.apply(this::check);
            if (job < order.length) {
                int k = order[job];
                try {
                    ways[k] = way(shores[k], new Window(shores[k].cells), worn[lane], active, lane);
                } finally {
                    active.set(lane, null);
                }
            } else {
                for (int i = 0; i < lanes; i++) {
                    Front front = active.get(i);
                    if (front != null) front.help(active, i, worn[lane]);
                }
            }
            if (metrics) cpu.add(EvolutionMetrics.threadCpu() - start);
        });
        // Settle the lowest available escape first. Every way newly opened through it costs at least that
        // much, so no later step can improve it. Keep the escape height even when no visible pool remains.
        float[] levels = Arrays.copyOf(state.lakeLevel, state.lakeCount);
        int lowered = 0;
        while (true) {
            in.control.check();
            int k = -1;
            float level = Float.POSITIVE_INFINITY;
            for (int i = 0; i < ways.length; i++) {
                poll(i);
                if (ways[i] == null) continue;
                float cost = escape(ways[i], levels);
                if (cost < level && cost <= levels[shores[i].lake] - LEAST) {
                    k = i;
                    level = cost;
                }
            }
            if (k < 0) break;
            ways[k] = null;
            float before = levels[shores[k].lake];
            boolean done = lower(shores[k], level);
            if (done) {
                levels[shores[k].lake] = level;
                lowered++;
            }
            if (metrics) {
                int first = shores[k].members[0];
                DiagnosticLine.print("RTF_LAKE_RIM lake=", shores[k].lake + 1, " x=", originX + first % grid.width * spacing,
                    " z=", originZ + first / grid.width * spacing, " from=", before, " to=", level, " lowered=", done);
            }
        }
        if (metrics) DiagnosticLine.print("RTF_LAKE_RIMS asked=", shores.length, " lanes=", lanes, " lowered=", lowered,
            " columns=", Arrays.stream(shores).mapToLong(shore -> shore.cells.length).sum() * spacing * spacing,
            " cpu_ms=", cpu.sum() / 1_000_000);
        return lowered;
    }

    private void poll(int step) {
        if ((step & 1023) == 0) check();
    }

    /** Lanes leave the pause to the coordinator. */
    private void check() {
        if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException("Lake rims interrupted");
        if (in.control instanceof LiveSolveControl live) live.checkpoint(false);
        else if (Thread.currentThread() == coordinator) in.control.check();
    }

    private boolean asks(int lake) {
        int outlet = state.lakeOutlet[lake];
        return Float.isFinite(state.lakeLevel[lake]) && !(outlet >= 0 && state.active(outlet) && state.starts.drawn(outlet));
    }

    /** One pair of masks, relative to the first possible cell of the current lake. */
    private record Sites(int base, BitSet cells, BitSet ends) {}

    private int[] nodes(int base, BitSet set) {
        int[] nodes = new int[set.cardinality()];
        int k = 0;
        for (int i = set.nextSetBit(0); i >= 0; i = set.nextSetBit(i + 1)) {
            poll(k);
            nodes[k++] = base + i;
        }
        return nodes;
    }

    private Shore[] shores() {
        int count = state.lakeCount;
        long indices = AdaptiveLeaves.arrayBytes(4L * count), refs = AdaptiveLeaves.arrayBytes(8L * count);
        // Retain the compact shores, ways and levels. Counts and both directories are temporary.
        long temporary = indices + 2 * refs;
        reserve(temporary + indices + 2 * refs + 4096 + AdaptiveLeaves.arrayBytes(8L * spacing)
            + spacing * AdaptiveLeaves.arrayBytes(32));
        int[] sizes = new int[count];
        int[][] members = new int[count][];
        int visited = 0;
        for (int node = state.lakeId.next(0); node < grid.size; node = state.lakeId.next(node + 1)) {
            poll(visited++);
            int lake = state.lakeId.get(node);
            if ((state.flags[node] & NodeFlags.LAKE) != 0 && asks(lake)) sizes[lake]++;
        }
        long pools = 0;
        for (int size : sizes) {
            poll(visited++);
            if (size > 0) pools += AdaptiveLeaves.arrayBytes(4L * size);
        }
        if (pools == 0) return new Shore[0];
        reserve(pools);
        for (int lake = 0; lake < count; lake++) {
            poll(lake);
            if (sizes[lake] == 0) continue;
            members[lake] = new int[sizes[lake]];
            sizes[lake] = 0;
        }
        for (int node = state.lakeId.next(0); node < grid.size; node = state.lakeId.next(node + 1)) {
            poll(visited++);
            int lake = state.lakeId.get(node);
            if (members[lake] != null && (state.flags[node] & NodeFlags.LAKE) != 0) members[lake][sizes[lake]++] = node;
        }
        int pad = (REACH + 1) * (grid.width + 1), span = 0;
        for (int[] pool : members) {
            poll(visited++);
            if (pool != null) span = Math.max(span, pool[pool.length - 1] - pool[0] + 2 * pad + 1);
        }
        long masks = 2 * (32 + AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(span, Long.SIZE)));
        reserve(masks);
        var cells = new BitSet(span);
        var ends = new BitSet(span);
        var shores = new Shore[count];
        int found = 0;
        for (int lake = 0; lake < count; lake++) {
            poll(lake);
            if (members[lake] == null) continue;
            cells.clear();
            ends.clear();
            var sites = new Sites(members[lake][0] - pad, cells, ends);
            for (int node : members[lake]) {
                poll(visited++);
                for (int offset : grid.offset) {
                    int rim = node + offset;
                    if (state.active(rim) && state.lakeId.get(rim) != lake) thin(rim, lake, sites);
                }
            }
            if (ends.isEmpty()) {
                temporary += AdaptiveLeaves.arrayBytes(4L * members[lake].length);
                continue;
            }
            // Shore and Way. There can be at most one crossing per end.
            reserve(128 + AdaptiveLeaves.arrayBytes(4L * cells.cardinality()) + 3 * AdaptiveLeaves.arrayBytes(4L * ends.cardinality()));
            shores[found++] = new Shore(lake, members[lake], nodes(sites.base, cells), nodes(sites.base, ends));
        }
        var result = Arrays.copyOf(shores, found);
        lease.releaseReserved(PART, temporary + masks);
        reserved -= temporary + masks;
        return result;
    }

    private void thin(int rim, int lake, Sites sites) {
        float low = state.lakeLevel[lake] - LEAST;
        if (!lowerLand(rim, lake, low, THIN, null)) return;
        lowerLand(rim, lake, low, REACH, sites);
    }

    /** Whether there is lower land so near. With sets it gathers that land and all cells round the rim. */
    private boolean lowerLand(int rim, int lake, float low, int reach, Sites sites) {
        boolean found = false;
        for (int dz = -reach; dz <= reach; dz++) for (int dx = -reach; dx <= reach; dx++) {
            if (!inside(rim % grid.width + dx, rim / grid.width + dz)) continue;
            int node = rim + dz * grid.width + dx;
            // A neighbouring pool can itself drain, even if it stands as high as this one now.
            int other = state.lakeId.get(node);
            boolean end = other < 0 ? state.z[node] < low : other != lake && (state.lakeLevel[other] < low || asks(other));
            found |= end;
            if (sites == null) continue;
            sites.cells.set(node - sites.base);
            if (end) sites.ends.set(node - sites.base);
        }
        return found;
    }

    /** The spline of the changes needs a node before and two behind. */
    private boolean inside(int x, int z) { return x >= 2 && z >= 2 && x + 2 < grid.width && z + 2 < grid.height; }

    /** The blocks round a thin rim, a square for each of its nodes. */
    private final class Window {
        final int[] cells;
        final Int2IntOpenHashMap slot;
        final int side = spacing * spacing;

        Window(int[] cells) {
            this.cells = cells;
            slot = new Int2IntOpenHashMap(cells.length);
            slot.defaultReturnValue(-1);
            for (int k = 0; k < cells.length; k++) {
                poll(k);
                slot.put(cells[k], k);
            }
        }

        int middle(int node) { return slot.get(node) * side + spacing / 2 * spacing + spacing / 2; }
        int node(int at) { return cells[at / side]; }
        int x(int at) { return originX + node(at) % grid.width * spacing - spacing / 2 + at % side % spacing; }
        int z(int at) { return originZ + node(at) / grid.width * spacing - spacing / 2 + at % side / spacing; }

        /** The block beside this one, or -1 outside. */
        int beside(int at, int k) {
            int i = at % side, x = i % spacing, z = i / spacing, base = at - i;
            return switch (k) {
                case 0 -> x + 1 < spacing ? at + 1 : in(at, 1, base, i - x);
                case 1 -> x > 0 ? at - 1 : in(at, -1, base, i + spacing - 1);
                case 2 -> z + 1 < spacing ? at + spacing : in(at, grid.width, base, x);
                default -> z > 0 ? at - spacing : in(at, -grid.width, base, side - spacing + x);
            };
        }

        private int in(int at, int offset, int base, int i) {
            int other = slot.get(cells[base / side] + offset);
            return other < 0 ? -1 : other * side + i;
        }
    }

    /** A cost and its block as one number, in the order of the costs. */
    private static long entry(float cost, int at) {
        int bits = Float.floatToIntBits(cost);
        return (long) (bits ^ bits >> 31 & 0x7fffffff) << 32 | at;
    }

    // Helpers see only immutable starting sites, never a changing flood heap.
    // The seeds nearest the front in flood order come first. No window corner
    // is rendered merely because it lies in the search rectangle.
    private final class Front {
        private final AtomicInteger next = new AtomicInteger();
        private final int[] seeds;
        private final Window window;

        Front(Shore shore, Window window, float[] inner, float limit, int count) {
            this.window = window;
            seeds = new int[count];
            int n = 0;
            for (int i = 0; i < inner.length; i++) {
                poll(i);
                if (inner[i] <= limit && window.slot.get(shore.members[i]) >= 0) seeds[n++] = i;
            }
            IntArrays.quickSort(seeds, (a, b) -> Float.compare(inner[a], inner[b]));
            for (int i = 0; i < seeds.length; i++) seeds[i] = window.middle(shore.members[seeds[i]]);
        }

        void help(AtomicReferenceArray<Front> active, int index, HydrologyInput.WornGround.Lane worn) {
            while (active.get(index) == this) {
                int i = next.getAndIncrement();
                if (i >= seeds.length) return;
                poll(i);
                int at = seeds[i];
                worn.height(window.x(at), window.z(at));
            }
        }
    }

    private Way way(Shore shore, Window window, HydrologyInput.WornGround.Lane worn, AtomicReferenceArray<Front> active, int lane) {
        // Smoothing and erosion have no fixed displacement bound. The first incoming path to a block
        // has the lowest cost, since every path pays the same height there.
        float limit = state.lakeLevel[shore.lake] - LEAST;
        var inner = inner(shore.members);
        var queue = new LongHeapPriorityQueue();
        var seen = new BitSet(window.cells.length * window.side);
        for (int i = 0; i < shore.members.length; i++) {
            poll(i);
            int node = shore.members[i];
            if (window.slot.get(node) < 0 || inner[i] > limit) continue;
            int at = window.middle(node);
            seen.set(at);
            queue.enqueue(entry(inner[i], at));
        }
        if (active.length() > 1 && queue.size() > 1 && in.wornGround instanceof TiledGround) {
            active.set(lane, new Front(shore, window, inner, limit, queue.size()));
        }
        var lakes = new IntArrayList();
        var over = new FloatArrayList();
        int steps = 0;
        while (!queue.isEmpty()) {
            poll(steps++);
            long next = queue.dequeueLong();
            int at = (int) next, node = window.node(at);
            float cost = cost(next);
            if (at == window.middle(node) && Arrays.binarySearch(shore.ends, node) >= 0) {
                int lake = state.lakeId.get(node);
                if (lake < 0) return new Way(cost, lakes.toIntArray(), over.toFloatArray());
                if (!lakes.contains(lake)) {
                    lakes.add(lake);
                    over.add(cost);
                }
                continue;
            }
            for (int k = 0; k < 4; k++) {
                int to = window.beside(at, k);
                if (to < 0 || seen.get(to)) continue;
                seen.set(to);
                int x = window.x(to), z = window.z(to);
                float height = Math.max(cost, (float) (worn.height(x, z) + change(x, z)));
                if (height <= limit) queue.enqueue(entry(height, to));
            }
        }
        return new Way(Float.POSITIVE_INFINITY, lakes.toIntArray(), over.toFloatArray());
    }

    private static float cost(long entry) {
        int bits = (int) (entry >> 32);
        return Float.intBitsToFloat(bits ^ bits >> 31 & 0x7fffffff);
    }

    /** From the deepest node the highest bed on the way to each other one, without silt. Above the new level it belongs to another pool. */
    private float[] inner(int[] members) {
        var place = new Int2IntOpenHashMap(members.length);
        place.defaultReturnValue(-1);
        float[] floor = new float[members.length], cost = new float[members.length];
        int deepest = 0;
        for (int i = 0; i < members.length; i++) {
            poll(i);
            place.put(members[i], i);
            floor[i] = state.bedAt(members[i]);
            if (floor[i] < floor[deepest]) deepest = i;
        }
        Arrays.fill(cost, Float.POSITIVE_INFINITY);
        cost[deepest] = floor[deepest];
        var queue = new LongHeapPriorityQueue();
        queue.enqueue(entry(cost[deepest], deepest));
        int steps = 0;
        while (!queue.isEmpty()) {
            poll(steps++);
            long next = queue.dequeueLong();
            int i = (int) next;
            if (next != entry(cost[i], i)) continue;
            for (int offset : grid.offset) {
                int to = place.get(members[i] + offset);
                if (to < 0) continue;
                float height = Math.max(cost[i], floor[to]);
                if (height >= cost[to]) continue;
                cost[to] = height;
                queue.enqueue(entry(height, to));
            }
        }
        return cost;
    }

    /** Everything is checked before the first write. */
    private boolean lower(Shore shore, float level) {
        int[] members = shore.members;
        float[] inner = inner(members);
        boolean dry = true;
        for (int i = 0; i < inner.length; i++) {
            poll(i);
            if (inner[i] <= level - LEAST) {
                dry = false;
                break;
            }
        }
        for (int i = 0; i < members.length; i++) {
            poll(i);
            if (!dry && inner[i] < level) continue;
            for (int offset : grid.offset) {
                int donor = members[i] + offset;
                if (state.active(donor) && state.starts.drawn(donor) && flow.receiver[donor] == members[i]) return false;
            }
        }
        if (dry) {
            int outlet = state.lakeOutlet[shore.lake];
            state.lakeLevel[shore.lake] = Float.NaN;
            state.lakeOutlet[shore.lake] = -1;
            if (outlet >= 0) {
                state.flags[outlet] &= ~NodeFlags.LAKE_OUTLET;
                for (int id = 0; id < state.lakeCount; id++) {
                    poll(id);
                    if (state.lakeOutlet[id] == outlet) state.flags[outlet] |= NodeFlags.LAKE_OUTLET;
                }
            }
        } else state.lakeLevel[shore.lake] = level;
        double shallow = Math.max(LEAST, in.erosion.lakeFillDepth);
        for (int i = 0; i < members.length; i++) {
            poll(i);
            int node = members[i];
            // Silt settles under water only, so it never lay higher than this lake lets it.
            float silt = state.lakeBedFill == null ? 0 : state.lakeBedFill.get(node);
            if (silt > 0) state.lakeBedFill.set(node, Math.min(silt, (float) Math.max(0, level - shallow - state.bedAt(node))));
            if (!dry && inner[i] < level) {
                state.z[node] = level;
                continue;
            }
            state.z[node] = state.groundAt(node);
            state.flags[node] &= ~(NodeFlags.LAKE | NodeFlags.FILLED);
            state.lakeId.set(node, -1);
        }
        return true;
    }

    /** What the solve has changed at a block, in blocks, as the reader lays it over the ground. */
    private double change(int x, int z) {
        int u = Math.floorDiv(x - originX, spacing), v = Math.floorDiv(z - originZ, spacing);
        double[] across = weight[Math.floorMod(x - originX, spacing)], along = weight[Math.floorMod(z - originZ, spacing)];
        double sum = 0;
        for (int j = 0; j < 4; j++) {
            double row = 0;
            for (int i = 0; i < 4; i++) row += across[i] * change((v + j - 1) * grid.width + u + i - 1);
            sum += along[j] * row;
        }
        return sum;
    }

    /** At a lake down to its bed: silt does not hold its water, and goes down with it. */
    private double change(int node) {
        if (!state.active(node)) return 0;
        return (double) ((state.flags[node] & NodeFlags.LAKE) != 0 ? state.bedAt(node) : state.groundAt(node)) - state.z0[node];
    }

    private static double[] spline(double t) {
        double r = 1 - t;
        return new double[] {r * r * r / 6, (3 * t * t * t - 6 * t * t + 4) / 6, (-3 * t * t * t + 3 * t * t + 3 * t + 1) / 6, t * t * t / 6};
    }
}
