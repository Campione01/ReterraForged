package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

class AdaptiveIncidenceIndexTest {
    @Test
    void blockWidthsHighEdgeIdsAndMissingDirectionsMatchIndependentSlots() {
        int count = 3 * 128 + 2;
        int[] ids = new int[count], directions = new int[count], order = new int[count];
        var index = new AdaptiveIncidenceIndex(count);
        for (int visit = 0; visit < count; visit++) {
            int block = visit / 128, rank = visit % 128;
            int slot = block == 3 ? visit : 128 * block + ((17 + 53 * rank) & 127);
            order[visit] = slot;
            ids[slot] = switch (block) {
                case 0 -> 1000 + 2 * rank;
                case 1 -> 5000 + 511 * rank;
                case 2 -> Integer.MAX_VALUE - 200000 + 1290 * rank;
                default -> Integer.MAX_VALUE - 20 + 3 * rank;
            };
            directions[slot] = switch (block) {
                case 0 -> 0;
                case 1 -> slot % 128 < 49 ? 2 : slot % 128 < 98 ? 1 : 0;
                case 2 -> 2;
                default -> rank + 1;
            };
            index.measure(slot, ids[slot], directions[slot]);
        }
        assertEquals(AdaptiveIncidenceIndex.directoryBytes(count), index.retainedBytes());
        assertEquals(4L * 2 * 4, index.payloadBytes());
        // Byte, short and plain int blocks, then a two-entry tail stored plain. Three blocks carry flags.
        long words = 32 + 64 + 128 + 2 + 3 * 8;
        assertEquals(words, index.layout(SolveControl.NONE));
        index.allocate(words);
        assertEquals(AdaptiveIncidenceIndex.directoryBytes(count) + AdaptiveIntPages.bytes(words), index.retainedBytes());
        assertEquals(4L * 2 * 4 + 4L * words, index.payloadBytes());
        for (int slot : order) index.put(slot, ids[slot], directions[slot]);
        for (int slot = count - 1; slot >= 0; slot--) {
            if (directions[slot] != 2) assertEquals(ids[slot], index.edge(slot, false));
            if (directions[slot] != 1) assertEquals(ids[slot] + (directions[slot] == 0 ? 1 : 0), index.edge(slot, true));
            for (int end : new int[] {slot, Math.min(slot + 10, count), count}) {
                for (int excluded = 1; excluded <= 2; excluded++) {
                    int expected = slot;
                    while (expected < end && directions[expected] == excluded) expected++;
                    assertEquals(expected, index.next(slot, end, excluded == 2));
                }
            }
        }
        var empty = new AdaptiveIncidenceIndex(0);
        assertEquals(0, empty.layout(SolveControl.NONE));
        empty.allocate(0);
        assertEquals(0, empty.next(0, 0, true));
    }

    @Test
    void packedGraphSharesOnlyCertifiedReverseContactsAndChargesEachAllocation() {
        var tinyRequests = new ArrayList<long[]>();
        var tinyStorage = new PackedStore(0);
        var tinyPacked = twoLeaves(tinyStorage, tinyRequests);
        assertEquals(1, tinyRequests.size());
        var tinyHeap = twoLeaves(null, tinyRequests);
        assertEquals(tinyHeap.retainedBytes() + tinyStorage.workspaceBytes(), tinyPacked.retainedBytes());
        assertEquals(tinyHeap.payloadBytes(), tinyPacked.payloadBytes());
        assertEquals(0, tinyPacked.inEdge(tinyPacked.firstIn(1)));
        assertEquals(CompactAdaptiveGraph.END, tinyPacked.firstOut(1));

        final int width = 32, height = 32, nodes = width * height;
        var leaves = new AdaptiveLeaves(new Bounds(0, 0, width, height), new Profile(256, 64, 8), nodes);
        for (int node = 0; node < nodes; node++) {
            int x = node % width, z = node / width;
            Bounds bounds = new Bounds(x, z, x + 1, z + 1);
            var site = new Site(x, z, new Sample(7f, 1.0), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
            leaves.append(3, bounds, new Coverage(1, 0, 0, 0), site, ignored -> {});
        }
        for (int storedPages : new int[] {0, 2}) {
            var storage = new PackedStore(storedPages * nodes);
            var requests = new ArrayList<long[]>();
            GraphAdmission admission = (total, resident) -> {
                assertTrue(total >= resident && resident >= 0);
                requests.add(new long[]{total, resident});
            };
            var builder = new CompactAdaptiveGraph.Builder(leaves, storage, admission, leaves.retainedBytes(), leaves.payloadBytes());
            var edges = new ArrayList<int[]>();
            int contacts = 0;
            for (int a = 0; a < nodes; a++) {
                builder.beginLeaf(a);
                for (int b = a + 1; b < Math.min(nodes, a + width + 2); b++) {
                    if (Math.abs(a % width - b % width) > 1 || b / width - a / width > 1) continue;
                    // Consecutive opposite signs at the same larger endpoint, on opposite sides of an anchor boundary.
                    if (a < 2 && b != width + 1) continue;
                    int direction = a < 2 ? a + 1 : (a + 3 * b) % 11;
                    if (direction != 2) add(builder, leaves, edges, a, b, width);
                    if (direction != 1) add(builder, leaves, edges, b, a, width);
                    contacts++;
                }
            }
            requests.clear();
            var graph = builder.finish(SolveControl.NONE);
            assertEquals(edges.size(), graph.edgeCount());
            assertEquals(12L * nodes * storedPages, graph.spilledPayloadBytes());
            int[] geometry = {-1, -1, -1}, heights = {-1, -1, -1};
            for (int edge = 0; edge < edges.size(); edge++) {
                int[] pair = edges.get(edge);
                assertEquals((long) pair[0] << 32 | Integer.toUnsignedLong(pair[1]), graph.proofContact(edge, geometry, heights, 1));
                assertEquals(graph.packedCrossing(edge), geometry[1]);
                assertEquals(Float.floatToRawIntBits(7f), heights[1]);
                if (graph.repeatsMutableContact(edge)) {
                    int[] prior = edges.get(edge - 1);
                    assertEquals(prior[0], pair[1]);
                    assertEquals(prior[1], pair[0]);
                }
            }
            assertEquals(-1, geometry[0]);
            assertEquals(-1, heights[2]);
            assertTrue(requests.size() >= 2);
            if (storedPages == 0) {
                assertEquals(8L * Math.ceilDiv(contacts, 128), requests.get(1)[1] - requests.get(0)[1]);
                assertEquals(64 + leaves.retainedBytes() + graph.retainedBytes(), requests.get(1)[0]);
            } else {
                assertTrue(storage.reads > 0);
            }
            var bulk = graph.new Incoming();
            for (int node = 0; node < nodes; node++) {
                bulk.reset(node);
                for (int column = 0; column < 2; column++) {
                    int cursor = column == 0 ? graph.firstOut(node) : graph.firstIn(node);
                    for (int id = 0; id < edges.size(); id++) {
                        int[] edge = edges.get(id);
                        if (edge[column] != node) continue;
                        assertNotEquals(CompactAdaptiveGraph.END, cursor);
                        if (column == 1) {
                            assertEquals(cursor, bulk.next());
                            assertEquals(edge[0], bulk.predecessor(id, cursor));
                            assertEquals(Float.floatToRawIntBits(graph.baseElevation(id)), bulk.passBits(id));
                        }
                        assertEquals(edge[1 - column] < node, cursor < 0);
                        assertEquals(id, column == 0 ? graph.outEdge(cursor) : graph.inEdge(cursor));
                        assertEquals(edge[1 - column], (int) (graph.adjacentPass(id, cursor) >>> 32));
                        cursor = column == 0 ? graph.nextOut(node, cursor) : graph.nextIn(node, cursor);
                    }
                    assertEquals(CompactAdaptiveGraph.END, cursor);
                }
                assertEquals(CompactAdaptiveGraph.END, bulk.next());
            }
        }
    }

    @Test
    void repricedRoutesRepairAnInteriorBarrierAndPreserveTheFirstZeroSign() {
        // The old flat drains to its nearest end. Raising just one westbound pass makes an
        // interior leaf on that branch switch to the eastern route, far from both seed outlets.
        int width = 1536, nodes = 5 * width;
        Bounds frame = new Bounds(0, 0, width, 5);
        var profile = new Profile(128, 32, 4);
        var leaves = new AdaptiveLeaves(frame, profile, nodes);
        for (int node = 0; node < nodes; node++) {
            int x = node % width, z = node / width;
            boolean inactive = z == 4, sea = !inactive && (x == 0 || x == width - 1);
            var area = new Coverage(inactive || sea ? 0 : 1, sea ? 1 : 0, inactive ? 1 : 0, 0);
            var site = new Site(x, z, new Sample(sea ? 0f : 1f, 1.0), inactive ? Kind.FOREIGN : sea ? Kind.SEA : Kind.OWNED,
                sea ? Terminal.SEA : Terminal.NONE, sea ? node + 1L : Round6Contracts.NO_KEY);
            leaves.append(3, new Bounds(x, z, x + 1, z + 1), area, site, ignored -> {});
        }
        var tree = new AdaptiveSurfaceSampling.Hierarchy(profile, frame, leaves,
            new Coverage(4 * (width - 2), 8, width, 0), nodes, null);
        var active = AdaptiveFlowIndex.build(leaves, SolveControl.NONE, ignored -> {});
        int[] optional = {0};
        AdaptiveDrainage.AllocationAdmission budget = (total, resident, material, allocation) -> {
            if (allocation == AdaptiveDrainage.Allocation.OPTIONAL) optional[0]++;
        };
        var builder = new CompactAdaptiveGraph.Builder(leaves, new PackedStore(2 * nodes), budget, 0, 0);
        for (int node = 0; node < nodes; node++) {
            builder.beginLeaf(node);
            int x = node % width, z = node / width;
            if (z == 4 || x + 1 == width) continue;
            if (x > 0) builder.add(node, node + 1, leaves.get(node), new Crossing(x, z, x + 1, z, 2f, false), false);
            if (x + 2 < width) builder.add(node + 1, node, leaves.get(node + 1), new Crossing(x + 1, z, x, z, 2f, false), false);
        }
        var graph = builder.finish(SolveControl.NONE);
        assertTrue(optional[0] > 0, "packed projections must be optional");
        var routes = graph.routeWindow();
        assertNotNull(routes);
        Surface changed = new Surface() {
            @Override public Sample sample(Leaf a) {
                return a.site().z() == 1 ? new Sample(-0f, 1.0) : a.site().base();
            }
            @Override public Sample terminal(Leaf a) {
                return new Sample(a.site().z() == 1 && a.site().x() == 0 ? -0f : +0f, 0.0);
            }
            @Override public float passHeight(Leaf from, Leaf to, Crossing old) {
                if (old.fromZ() == 1) return -0f;
                // Neither exit from this leaf may retain its old price, even after a reroute.
                if (old.fromZ() == 2 && old.fromX() == 100) return 7f;
                return old.fromX() == 257 && old.toX() == 256 ? 9f : 2f;
            }
        };
        try (var rows = new RowParallel(4)) {
            Surface original = new Surface() {
                @Override public Sample sample(Leaf a) { return a.site().base(); }
                @Override public float passHeight(Leaf from, Leaf to, Crossing old) { return old.elevation(); }
            };
            var first = AdaptiveLeafFlow.solve(tree, graph, active, original, rows, SolveControl.NONE, ignored -> {});
            assertEquals(499, first.fields().receiver(500));
            assertTrue(routes.routesReady());
            long stamp = routes.borrowRoutes();
            assertNotEquals(0L, stamp);
            AdaptiveLeafFlow.Result cold;
            try {
                cold = AdaptiveLeafFlow.solve(tree, graph, active, changed, rows, SolveControl.NONE, ignored -> {});
            } finally {
                routes.returnRoutes(stamp);
            }
            var warm = AdaptiveLeafFlow.solve(tree, graph, active, changed, rows, SolveControl.NONE, ignored -> {});
            assertEquals(501, warm.fields().receiver(500));
            assertEquals(Integer.MIN_VALUE, Float.floatToRawIntBits(warm.fields().spill(2 * width - 2)));
            assertEquals(7f, warm.fields().spill(2 * width + 100));
            assertArrayEquals(cold.downstream(), warm.downstream());
            assertArrayEquals(cold.fields().receiver, warm.fields().receiver);
            assertArrayEquals(cold.fields().rank, warm.fields().rank);
            assertArrayEquals(cold.fields().outlet, warm.fields().outlet);
            assertArrayEquals(cold.fields().smallArea, warm.fields().smallArea);
            assertFalse(cold.saddles().isEmpty());
            assertEquals(cold.saddles(), warm.saddles());
            for (int i = 0; i < active.size; i++) {
                assertEquals(Float.floatToRawIntBits(cold.fields().spill[i]), Float.floatToRawIntBits(warm.fields().spill[i]));
                assertEquals(Double.doubleToRawLongBits(cold.fields().weighted[i]), Double.doubleToRawLongBits(warm.fields().weighted[i]));
            }
        }
    }

    private static CompactAdaptiveGraph twoLeaves(AdaptiveArcStorage storage, List<long[]> requests) {
        var leaves = new AdaptiveLeaves(new Bounds(0, 0, 2, 1), new Profile(256, 64, 8), 2);
        for (int i = 0; i < 2; i++) {
            var site = new Site(i, 0, new Sample(7f, 1.0), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
            leaves.append(3, new Bounds(i, 0, i + 1, 1), new Coverage(1, 0, 0, 0), site, ignored -> {});
        }
        GraphAdmission admission = (total, live) -> requests.add(new long[] {total, live});
        var builder = new CompactAdaptiveGraph.Builder(leaves, storage, admission, leaves.retainedBytes(), leaves.payloadBytes());
        builder.beginLeaf(0);
        builder.add(0, 1, leaves.get(0), new Crossing(0, 0, 1, 0, 7f, false), false);
        builder.beginLeaf(1);
        requests.clear();
        return builder.finish(SolveControl.NONE);
    }

    private static void add(CompactAdaptiveGraph.Builder builder, AdaptiveLeaves leaves, List<int[]> order, int from, int to, int width) {
        var crossing = new Crossing(from % width, from / width, to % width, to / width, 7f, false);
        builder.add(from, to, leaves.get(from), crossing, false);
        order.add(new int[] {from, to});
    }

    static final class PackedStore implements AdaptiveArcStorage.Packed {
        private final byte[] data;
        int reads;
        PackedStore(int capacity) { data = new byte[12 * capacity]; }
        @Override public long workspaceBytes() { return AdaptiveLeaves.arrayBytes(data.length); }
        @Override public int readBlockEdges() { return 64; }
        @Override public boolean append(int first, int[] other, int[] geometry, float[] elevation) {
            if (12 * (first + other.length) > data.length) return false;
            var target = ByteBuffer.wrap(data).position(12 * first);
            for (int i = 0; i < other.length; i++) target.putInt(other[i]).putInt(geometry[i]).putFloat(elevation[i]);
            return true;
        }
        @Override public void readPacked(int first, int count, byte[] destination) {
            reads++;
            System.arraycopy(data, 12 * first, destination, 0, 12 * count);
        }
        @Override public void read(int first, int[] other, int[] geometry, float[] elevation) { throw new AssertionError(); }
    }
}
