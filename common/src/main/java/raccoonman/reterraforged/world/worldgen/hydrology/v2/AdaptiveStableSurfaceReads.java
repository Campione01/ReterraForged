package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveSurfaceBatch.Stable;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** A stable native epoch can classify every leaf once and keep certified contact geometry in packed form. */
final class AdaptiveStableSurfaceReads {
    private static final int UNKNOWN = 0, CHANGED = 1, BASE = 2, SEA = 3, FIXED = 4;

    static void readPasses(AdaptiveLeafFlow.Fields fields, CompactAdaptiveGraph graph,
                           Stable surface, RowParallel rows, AdaptiveFlowStorage.Changes passes, AdaptiveFlowStorage.Changes ports,
                           AdaptiveFlowStorage.Budget budget, SolveControl control) {
        AdaptiveLeaves leaves = fields.leaves;
        AdaptiveFlowIndex active = fields.active;
        int[] state = fields.downstream;
        // This is the downstream BFS array: its first graph consumer writes the entire occupied prefix before reading it.
        new AdaptiveFlowBands(active, rows, control).nodes((slot, node) -> {
            Terminal terminal = leaves.terminal(node);
            if (terminal != Terminal.NONE) {
                state[slot] = terminal == Terminal.SEA ? SEA : FIXED;
            } else {
                Bounds bounds = new Bounds(leaves.x0(node), leaves.z0(node), leaves.x1(node), leaves.z1(node));
                try {
                    state[slot] = surface.changes(bounds) ? CHANGED : BASE;
                } catch (RuntimeException queryFailure) {
                    // The owning edge/leaf replays this predicate in its canonical failure order.
                    state[slot] = UNKNOWN;
                }
            }
        });
        surface.recordReads(active.size, 0, 0);
        int size = Math.min(graph.edgeCount(), AdaptiveSurfaceBatch.SIZE);
        if (size == 0) return;
        var block = new EdgeBlock(size);
        var scratch = new AdaptiveFlowSurfaceReads.Scratch();
        boolean workerRoom = rows != null && rows.threads() > 1;
        Decoded decoded = workerRoom && graph.residentContacts() && fields.smallArea != null
            && active.size >= 2 * size && graph.edgeCount() > size ? new Decoded(fields, size) : null;
        for (int begin = 0; begin < graph.edgeCount();) {
            control.check();
            int length = Math.min(size, graph.edgeCount() - begin);
            if (decoded != null && begin == decoded.end) decoded.fill(begin, graph, active, state, rows);
            block.read(begin, length, leaves, active, state, graph, surface, decoded);
            if (block.detailed != 0) {
                try {
                    if (workerRoom && block.detailed > 1) workerRoom = scratch.fits(surface, block.detailed, budget, control);
                    if (workerRoom && block.detailed > 1) block.parallel(leaves, surface, rows);
                    else block.scalar(leaves, surface);
                } catch (RuntimeException failure) {
                    block.fail(block.positions[0], failure);
                }
            }
            for (int i = 0; i < block.count; i++) {
                if ((block.action[i] & 1) != 0) passes.append(begin + i, block.heights[i], budget);
                if ((block.action[i] & 2) != 0) ports.append(begin + i, block.geometry[i], budget);
            }
            if (block.failure != null) throw block.failure;
            surface.recordReads(0, block.numeric, block.detailed);
            begin += length;
            AdaptiveBootstrapProgress.advance(control, 82, 87, begin, graph.edgeCount());
        }
        if (decoded != null) decoded.release();
    }

    /** Decode only immutable resident contacts, in whole replay packets. The datum, LRU accesses,
     * proof staging, and writes into the sparse columns still run on the coordinator in edge order. */
    private static final class Decoded {
        static final int FIRST = CompactAdaptiveGraph.CROSS_BITS, SECOND = FIRST + 3, REVERSE = 1 << (SECOND + 3);
        final int[] geometry, heights, from, to;
        final int packet, capacity;
        int start, end, used;

        Decoded(AdaptiveLeafFlow.Fields fields, int packet) {
            geometry = fields.rank;
            heights = fields.receiver;
            from = fields.outlet;
            to = fields.smallArea;
            this.packet = packet;
            // Keep a slab local to the worker caches. Each entry borrows four words until replay.
            capacity = Math.min(geometry.length / packet, 1024) * packet;
        }

        void fill(int begin, CompactAdaptiveGraph graph, AdaptiveFlowIndex active, int[] state, RowParallel rows) {
            start = begin;
            int length = Math.min(capacity, graph.edgeCount() - begin);
            end = begin + length;
            used = Math.max(used, length);
            rows.forTasks(Math.ceilDiv(length, packet), band -> {
                int first = band * packet, limit = Math.min(length, first + packet);
                for (int i = first; i < limit; i++) {
                    long pair = graph.proofContact(begin + i, geometry, heights, i);
                    if (pair < 0) continue;
                    int a = (int) (pair >>> 32), b = (int) pair;
                    int left = state[active.slot(a)], right = state[active.slot(b)];
                    geometry[i] |= (left << FIRST) | (right << SECOND);
                    if (left == BASE && right == BASE) {
                        if (i + 1 < limit && graph.repeatsMutableContact(begin + i + 1)) geometry[i++] |= REVERSE;
                    } else {
                        from[i] = a;
                        to[i] = b;
                    }
                }
            });
        }

        void release() {
            // Flood initialisation overwrites rank. Queue links and the final-level bitmap start empty.
            Arrays.fill(heights, 0, used, 0);
            Arrays.fill(from, 0, used, 0);
            Arrays.fill(to, 0, used, 0);
        }
    }

    // 21 bytes per row. This replaces the pre-admitted replay packet, including the compact list of expensive rows.
    private static final class EdgeBlock {
        final int[] from, to, geometry, heights, positions;
        final byte[] action;
        int count, detailed, numeric;
        RuntimeException failure;
        int recentNode = -1, otherNode = -1;
        Leaf recentLeaf, otherLeaf;

        EdgeBlock(int size) {
            from = new int[size];
            to = new int[size];
            geometry = new int[size];
            heights = new int[size];
            positions = new int[size];
            action = new byte[size];
        }

        void fail(int i, RuntimeException error) { count = i; failure = error; }

        void read(int begin, int length, AdaptiveLeaves leaves, AdaptiveFlowIndex active, int[] state,
                  CompactAdaptiveGraph graph, Stable surface, Decoded decoded) {
            count = length;
            detailed = numeric = 0;
            failure = null;
            int previousA = -1, previousB = -1, previousFirst = UNKNOWN, previousSecond = UNKNOWN;
            for (int i = 0; i < length; i++) {
                try {
                    action[i] = 0;
                    int a, b, first, second;
                    boolean repeat;
                    if (decoded != null) {
                        int at = begin - decoded.start + i;
                        int header = decoded.geometry[at];
                        if (CompactAdaptiveGraph.packedFixed(header)) continue;
                        geometry[i] = header & CompactAdaptiveGraph.CROSS_MASK;
                        heights[i] = decoded.heights[at];
                        first = (header >>> Decoded.FIRST) & 7;
                        second = (header >>> Decoded.SECOND) & 7;
                        repeat = (header & Decoded.REVERSE) != 0;
                        a = decoded.from[at];
                        b = decoded.to[at];
                    } else {
                        long ends = graph.proofContact(begin + i, geometry, heights, i);
                        if (ends < 0) continue;
                        a = (int) (ends >>> 32);
                        b = (int) ends;
                        first = a == previousB ? previousSecond : a == previousA ? previousFirst : state[active.slot(a)];
                        second = b == previousA ? previousFirst : b == previousB ? previousSecond : state[active.slot(b)];
                        previousA = a;
                        previousB = b;
                        previousFirst = first;
                        previousSecond = second;
                        repeat = first == BASE && second == BASE && i + 1 < length && graph.repeatsMutableContact(begin + i + 1);
                    }
                    boolean common = first == BASE && second == BASE;
                    if (first == BASE && second == SEA) {
                        float gate = leaves.baseElevation(b);
                        common = surface.baselineElevation(gate) == gate;
                    }
                    if (common) {
                        // The original shortcut returns the certified coordinates and fixed=false. A stored
                        // non-fixed crossing therefore keeps its entire packed port record, even if the datum rounds.
                        int bits = Float.floatToRawIntBits(surface.baselineElevation(Float.intBitsToFloat(heights[i])));
                        if (bits != heights[i]) {
                            heights[i] = bits;
                            action[i] = 1;
                        }
                        numeric++;
                        // Both endpoints use the same datum in either direction. A repeated packed pass
                        // needs the same height action, but retains its own certified coordinates and port.
                        if (repeat) {
                            action[i + 1] = action[i];
                            heights[i + 1] = bits;
                            numeric++;
                            i++;
                        }
                    } else {
                        from[i] = a;
                        to[i] = b;
                        int mask = first == UNKNOWN || second == UNKNOWN ? -1 : (first == BASE ? 1 : 0) | (second == BASE ? 2 : 0);
                        action[i] = (byte) (5 + mask);
                        positions[detailed++] = i;
                    }
                } catch (RuntimeException error) {
                    fail(i, error);
                    return;
                }
            }
        }

        Leaf leaf(AdaptiveLeaves leaves, int node) {
            if (node == recentNode) return recentLeaf;
            Leaf next = node == otherNode ? otherLeaf : leaves.get(node);
            otherNode = recentNode;
            otherLeaf = recentLeaf;
            recentNode = node;
            recentLeaf = next;
            return next;
        }

        void scalar(AdaptiveLeaves leaves, Stable surface) {
            for (int j = 0; j < detailed; j++) {
                int i = positions[j];
                try {
                    Leaf a = leaf(leaves, from[i]), b = leaf(leaves, to[i]);
                    Crossing base = base(i, a);
                    accept(i, a, b, base, surface.classifiedCrossing(a, b, base, action[i] - 5));
                } catch (RuntimeException error) {
                    fail(i, error);
                    return;
                }
            }
        }

        void parallel(AdaptiveLeaves leaves, Stable surface, RowParallel rows) {
            Leaf[] a = new Leaf[detailed], b = new Leaf[detailed];
            Crossing[] base = new Crossing[detailed], current = new Crossing[detailed];
            RuntimeException[] errors = new RuntimeException[detailed];
            byte[] mask = new byte[detailed];
            int gathered = 0;
            for (; gathered < detailed; gathered++) {
                int i = positions[gathered];
                try {
                    a[gathered] = leaf(leaves, from[i]);
                    b[gathered] = leaf(leaves, to[i]);
                    base[gathered] = base(i, a[gathered]);
                    mask[gathered] = (byte) (action[i] - 5);
                } catch (RuntimeException error) {
                    fail(i, error);
                    break;
                }
            }
            surface.classifiedCrossings(rows, a, b, base, current, errors, gathered, mask);
            for (int j = 0; j < gathered; j++) {
                int i = positions[j];
                try {
                    if (errors[j] != null) throw errors[j];
                    accept(i, a[j], b[j], base[j], current[j]);
                } catch (RuntimeException error) {
                    fail(i, error);
                    return;
                }
            }
        }

        Crossing base(int i, Leaf a) { return CompactAdaptiveGraph.unpackCrossing(a, geometry[i], Float.intBitsToFloat(heights[i])); }

        void accept(int i, Leaf a, Leaf b, Crossing base, Crossing current) {
            AdaptiveFlowSurfaceReads.checkPass(a, b, base, current);
            int bits = Float.floatToRawIntBits(current.elevation());
            action[i] = (byte) (bits == heights[i] ? 0 : 1);
            heights[i] = bits;
            if (CompactAdaptiveGraph.packedPort(geometry[i])) {
                int next = CompactAdaptiveGraph.packCrossing(a, current, true);
                if (next != geometry[i]) {
                    geometry[i] = next;
                    action[i] |= 2;
                }
            }
        }
    }

    static void samples(AdaptiveLeaves leaves, AdaptiveFlowIndex active, int[] state, Stable surface, RowParallel rows,
                        AdaptiveFlowStorage.Budget budget, SolveControl control, AdaptiveFlowSurfaceReads.SampleConsumer sink) {
        int size = Math.min(active.size, AdaptiveSurfaceBatch.SIZE);
        if (size == 0) return;
        var block = new SampleBlock(size);
        var scratch = new AdaptiveFlowSurfaceReads.Scratch();
        boolean workerRoom = rows != null && rows.threads() > 1;
        for (int begin = 0; begin < active.size;) {
            control.check();
            int length = Math.min(size, active.size - begin);
            block.read(begin, length, leaves, active, state, surface);
            if (block.detailed != 0) {
                try {
                    if (workerRoom && block.detailed > 1) workerRoom = scratch.fits(surface, block.detailed, budget, control);
                    if (workerRoom && block.detailed > 1) block.parallel(begin, leaves, state, surface, rows);
                    else block.scalar(begin, leaves, state, surface);
                } catch (RuntimeException error) {
                    block.count = block.positions[0];
                    block.failure = error;
                }
            }
            for (int i = 0; i < block.count; i++) sink.accept(block.nodes[i], new Sample(block.heights[i], block.rain[i]));
            if (block.failure != null) throw block.failure;
            begin += length;
        }
    }

    private static final class SampleBlock {
        final int[] nodes, positions;
        final float[] heights;
        final double[] rain;
        int count, detailed;
        RuntimeException failure;

        SampleBlock(int size) {
            nodes = new int[size];
            positions = new int[size];
            heights = new float[size];
            rain = new double[size];
        }

        void read(int begin, int length, AdaptiveLeaves leaves, AdaptiveFlowIndex active, int[] state, Stable surface) {
            count = length;
            detailed = 0;
            failure = null;
            int node = active.node(begin);
            for (int i = 0; i < length; i++, node = active.next(node)) {
                nodes[i] = node;
                int type = state[begin + i];
                if (type == BASE || type == SEA) {
                    try {
                        float raw = leaves.baseElevation(node);
                        heights[i] = type == SEA ? raw : surface.baselineElevation(raw);
                        rain[i] = leaves.baseRunoff(node);
                    } catch (RuntimeException error) {
                        failure = error;
                        count = i;
                        return;
                    }
                } else {
                    positions[detailed++] = i;
                }
            }
        }

        void scalar(int begin, AdaptiveLeaves leaves, int[] state, Stable surface) {
            for (int j = 0; j < detailed; j++) {
                int i = positions[j];
                try {
                    Leaf leaf = leaves.get(nodes[i]);
                    put(i, AdaptiveFlowSurfaceReads.valid(leaf, surface.classifiedSample(leaf, state[begin + i] == UNKNOWN ? -1 : 0)));
                } catch (RuntimeException error) {
                    failure = error;
                    count = i;
                    return;
                }
            }
        }

        void parallel(int begin, AdaptiveLeaves leaves, int[] state, Stable surface, RowParallel rows) {
            Leaf[] pending = new Leaf[detailed];
            Sample[] samples = new Sample[detailed];
            RuntimeException[] errors = new RuntimeException[detailed];
            byte[] mask = new byte[detailed];
            int gathered = 0;
            for (; gathered < detailed; gathered++) {
                int i = positions[gathered];
                try {
                    pending[gathered] = leaves.get(nodes[i]);
                    mask[gathered] = (byte) (state[begin + i] == UNKNOWN ? -1 : 0);
                } catch (RuntimeException error) {
                    count = i;
                    failure = error;
                    break;
                }
            }
            surface.classifiedSamples(rows, pending, samples, errors, gathered, mask);
            for (int j = 0; j < gathered; j++) {
                int i = positions[j];
                try {
                    if (errors[j] != null) throw errors[j];
                    put(i, AdaptiveFlowSurfaceReads.valid(pending[j], samples[j]));
                } catch (RuntimeException error) {
                    count = i;
                    failure = error;
                    return;
                }
            }
        }

        void put(int i, Sample sample) { heights[i] = sample.elevation(); rain[i] = sample.runoff(); }
    }

    private AdaptiveStableSurfaceReads() {}
}
