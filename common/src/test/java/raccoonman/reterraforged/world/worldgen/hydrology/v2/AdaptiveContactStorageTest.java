package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Domain;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.GraphAdmission;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Source;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

class AdaptiveContactStorageTest {
    @Test
    void directedContactsMatchPairwiseGeometryAndOriginalVisitOrder() {
        compare(new Bounds(-259, -9, 41, 13), false, null);
        // All leaves are singletons. Small clusters separated by >1023 inactive ordinals share an arc checkpoint.
        compare(new Bounds(Integer.MAX_VALUE - 4800, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE + 1), true, null);
    }

    @Test
    void committedScratchPrefixAndHeapTailHaveIdenticalDirectedContacts() {
        var storage = new LimitedStorage();
        var graph = compare(new Bounds(-259, -9, 65, 18), false, storage);
        assertEquals(4, storage.writes);
        assertTrue(storage.reads > storage.other.length / AdaptiveArcStorage.READ_BLOCK_EDGES);
        assertEquals(12L * storage.other.length, graph.spilledPayloadBytes());
        assertTrue(graph.edgeCount() > storage.other.length);
    }

    @Test
    void stripedReadersKeepTheSameEndpointsAndRawCrossingWords() {
        var storage = new LimitedStorage() {
            @Override public int readBlockEdges() { return AdaptiveArcStorage.READ_BLOCK_EDGES / 8; }
        };
        var graph = compare(new Bounds(-259, -9, 65, 18), false, storage);
        int count = graph.edgeCount();
        int[] crossing = new int[count], elevation = new int[count];
        long[] endpoints = new long[count];
        for (int i = 0; i < count; i++) {
            endpoints[i] = pair(graph.from(i), graph.to(i));
            crossing[i] = graph.packedCrossing(i);
            elevation[i] = Float.floatToRawIntBits(graph.baseElevation(i));
        }
        try (var rows = new RowParallel(4)) {
            rows.forTasks(8, worker -> {
                for (int j = 0; j < count; j++) {
                    int i = (int) (((long) j * (2 * worker + 1) + worker) % count);
                    assertEquals(endpoints[i], pair(graph.from(i), graph.to(i)));
                    assertEquals(crossing[i], graph.packedCrossing(i));
                    assertEquals(elevation[i], Float.floatToRawIntBits(graph.baseElevation(i)));
                }
            });
        }
    }

    @Test
    void regularCheckpointDirectionsEnumerateSpilledArcsWithoutReadingScratch() {
        var storage = new LimitedStorage() {
            @Override public int readBlockEdges() { return AdaptiveArcStorage.READ_BLOCK_EDGES / 8; }
        };
        var frame = new Bounds(0, 0, 257, 256);
        var source = new Source() {
            public Coverage coverage(Bounds box) { return new Coverage(box.area(), 0, 0, 0); }
            public Site exactSample(int x, int z) {
                return new Site(x, z, new Sample(0f, 1.0), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
            }
            public Site leafSite(Bounds box, Coverage area) {
                return box.x0() == 256 && box.area() > 1 ? null : exactSample(box.centerX(), box.centerZ());
            }
            public boolean allowsBlockFallback(Bounds box, Coverage area) { return true; }
            public AdaptiveArcStorage arcStorage(int leaves, int pageSize) { return storage; }
            public Crossing crossing(Leaf from, Leaf to) {
                Bounds a = from.bounds(), b = to.bounds();
                int x = Math.clamp(b.x0(), a.x0(), a.x1() - 1), z = Math.clamp(b.z0(), a.z0(), a.z1() - 1);
                return new Crossing(x, z, Math.clamp(x, b.x0(), b.x1() - 1), Math.clamp(z, b.z0(), b.z1() - 1), 0f, false);
            }
        };
        var tree = AdaptiveSurfaceSampling.sample(new Domain(frame, new Profile(256, 64, 8), source, 5000), SolveControl.NONE);
        assertEquals(257, tree.leaves().size());
        var graph = AdaptiveLeafContacts.compile(tree, source, ignored -> {}, SolveControl.NONE);
        assertTrue(graph.spilledPayloadBytes() >= 512L * 12);
        int reads = storage.reads, i = 0;
        for (int at = graph.firstIn(0); at != CompactAdaptiveGraph.END; at = graph.nextIn(0, at)) {
            assertEquals(2 * i++ + 1, graph.inEdge(at));
        }
        assertEquals(256, i);
        i = 0;
        for (int at = graph.firstOut(0); at != CompactAdaptiveGraph.END; at = graph.nextOut(0, at)) {
            assertEquals(2 * i++, graph.outEdge(at));
        }
        assertEquals(256, i);
        assertEquals(reads, storage.reads);
    }

    private static CompactAdaptiveGraph compare(Bounds frame, boolean sparse, AdaptiveArcStorage storage) {
        Profile profile = new Profile(256, 64, 8);
        SourceFixture source = new SourceFixture(frame, sparse, storage);
        var tree = AdaptiveSurfaceSampling.sample(new Domain(frame, profile, source, 20000), SolveControl.NONE);
        List<Leaf> leaves = new ArrayList<>();
        List<Integer> active = new ArrayList<>();
        for (int i = 0; i < tree.leaves().size(); i++) {
            Leaf leaf = tree.leaves().get(i);
            leaves.add(leaf);
            source.ids.put(leaf.bounds(), i);
            if (leaf.coverage().owned() > 0 || leaf.site().terminal() != Terminal.NONE) active.add(i);
        }
        List<Long> calls = new ArrayList<>();
        List<Expected> arcs = new ArrayList<>();
        Map<Integer, List<Integer>> in = new HashMap<>(), out = new HashMap<>();
        for (int i = 0; i < active.size(); i++) {
            int first = active.get(i);
            Leaf a = leaves.get(first);
            for (int j = i + 1; j < active.size(); j++) {
                int second = active.get(j);
                Leaf b = leaves.get(second);
                if (!touch(a.bounds(), b.bounds())) continue;
                for (int direction = 0; direction < 2; direction++) {
                    int from = direction == 0 ? first : second, to = direction == 0 ? second : first;
                    Leaf start = direction == 0 ? a : b, end = direction == 0 ? b : a;
                    if (start.coverage().owned() == 0) continue;
                    calls.add(pair(from, to));
                    Crossing crossing = pass(from, to, start, end);
                    if (crossing == null) continue;
                    boolean port = AdaptiveFlowPorts.crossesInterface(profile, start, end);
                    double distance = Math.hypot((double) start.site().x() - end.site().x(), (double) start.site().z() - end.site().z());
                    in.computeIfAbsent(to, ignored -> new ArrayList<>()).add(arcs.size());
                    out.computeIfAbsent(from, ignored -> new ArrayList<>()).add(arcs.size());
                    arcs.add(new Expected(from, to, crossing, port, distance));
                }
            }
        }

        long[] lastAdmission = new long[2];
        GraphAdmission admission = (total, resident) -> {
            assertTrue(total >= resident && resident >= 0);
            lastAdmission[0] = total;
            lastAdmission[1] = resident;
        };
        var graph = AdaptiveLeafContacts.compile(tree, source, admission, SolveControl.NONE);
        assertEquals(calls, source.calls);
        assertTrue(calls.size() > arcs.size() && !arcs.isEmpty());
        assertEquals(arcs.size(), graph.edgeCount());
        assertTrue(lastAdmission[0] >= tree.leaves().retainedBytes() + graph.retainedBytes());
        assertTrue(lastAdmission[1] <= tree.leaves().payloadBytes() + graph.payloadBytes() - 4L * arcs.size());
        int[] contact = new int[1], height = new int[1];
        for (int edge = 0; edge < arcs.size(); edge++) {
            Expected expected = arcs.get(edge);
            assertEquals(expected.from, graph.from(edge));
            assertEquals(expected.to, graph.to(edge));
            assertEquals(pair(expected.from, expected.to), graph.endpoints(edge));
            assertEquals(expected.crossing, graph.crossing(edge));
            int packed = CompactAdaptiveGraph.packCrossing(leaves.get(expected.from), expected.crossing, expected.port);
            assertEquals(pair(packed, Float.floatToRawIntBits(expected.crossing.elevation())), graph.crossingElevation(edge));
            long ends = graph.proofContact(edge, contact, height, 0);
            assertEquals(expected.crossing.fixed() ? -1L : pair(expected.from, expected.to), ends);
            assertEquals(packed, contact[0]);
            assertEquals(Float.floatToRawIntBits(expected.crossing.elevation()), height[0]);
            assertEquals(Float.floatToRawIntBits(expected.crossing.elevation()), Float.floatToRawIntBits(graph.baseElevation(edge)));
            assertEquals(expected.crossing.fixed(), graph.fixed(edge));
            assertEquals(expected.port, graph.port(edge));
            assertEquals(Double.doubleToRawLongBits(expected.distance), Double.doubleToRawLongBits(graph.distance(edge)));
        }
        for (int node = 0; node < tree.leaves().size(); node++) {
            List<Integer> incoming = new ArrayList<>(), outgoing = new ArrayList<>();
            for (int at = graph.firstIn(node); at != CompactAdaptiveGraph.END; at = graph.nextIn(node, at)) {
                int edge = graph.inEdge(at);
                Expected expected = arcs.get(edge);
                assertEquals(pair(expected.from, Float.floatToRawIntBits(expected.crossing.elevation())), graph.adjacentPass(edge, at));
                incoming.add(edge);
            }
            for (int at = graph.firstOut(node); at != CompactAdaptiveGraph.END; at = graph.nextOut(node, at)) {
                int edge = graph.outEdge(at);
                Expected expected = arcs.get(edge);
                assertEquals(pair(expected.to, Float.floatToRawIntBits(expected.crossing.elevation())), graph.adjacentPass(edge, at));
                outgoing.add(edge);
            }
            assertEquals(in.getOrDefault(node, List.of()), incoming);
            assertEquals(out.getOrDefault(node, List.of()), outgoing);
        }
        return graph;
    }

    private record Expected(int from, int to, Crossing crossing, boolean port, double distance) {}

    private static boolean touch(Bounds a, Bounds b) {
        return ((a.x1() == b.x0() || b.x1() == a.x0()) && a.z0() <= b.z1() && b.z0() <= a.z1())
            || ((a.z1() == b.z0() || b.z1() == a.z0()) && a.x0() <= b.x1() && b.x0() <= a.x1());
    }

    private static long pair(int from, int to) {
        return ((long) from << 32) | Integer.toUnsignedLong(to);
    }

    private static Crossing pass(int from, int to, Leaf a, Leaf b) {
        if ((from + 2 * to) % 7 == 0) return null;
        Bounds p = a.bounds(), q = b.bounds();
        int x = Math.clamp(q.x0(), p.x0(), p.x1() - 1), z = Math.clamp(q.z0(), p.z0(), p.z1() - 1);
        int nx = Math.clamp(x, q.x0(), q.x1() - 1), nz = Math.clamp(z, q.z0(), q.z1() - 1);
        float height = switch ((from + to) & 3) {
            case 0 -> -0.0f;
            case 1 -> Float.MIN_VALUE;
            case 2 -> -12.125f;
            default -> 81.25f;
        };
        return new Crossing(x, z, nx, nz, height, (from & 1) == 0);
    }

    private static final class SourceFixture implements Source {
        final Bounds frame;
        final boolean sparse;
        final AdaptiveArcStorage storage;
        final Map<Bounds, Integer> ids = new HashMap<>();
        final List<Long> calls = new ArrayList<>();

        SourceFixture(Bounds frame, boolean sparse, AdaptiveArcStorage storage) {
            this.frame = frame;
            this.sparse = sparse;
            this.storage = storage;
        }

        @Override public AdaptiveArcStorage arcStorage(int leafCount, int pageSize) { return storage; }

        Kind kind(int x, int z) {
            if (sparse) return (x - frame.x0()) % 1101 < 3 ? Kind.OWNED : Kind.FOREIGN;
            if (x < 0) return Kind.OWNED;
            return switch (Math.floorMod(x + 3 * z, 9)) {
                case 0 -> Kind.SEA;
                case 1, 2 -> Kind.FOREIGN;
                default -> Kind.OWNED;
            };
        }

        @Override public Coverage coverage(Bounds b) {
            int[] counts = new int[4];
            for (int z = b.z0(); z < b.z1(); z++) {
                for (int x = b.x0(); x < b.x1(); x++) counts[kind(x, z).ordinal()]++;
            }
            return new Coverage(counts[0], counts[1], counts[2], counts[3]);
        }

        @Override public Site exactSample(int x, int z) {
            Kind kind = kind(x, z);
            Terminal terminal = kind == Kind.SEA ? Terminal.SEA : Terminal.NONE;
            return new Site(x, z, new Sample(13.0f, 1.0), kind, terminal, terminal == Terminal.NONE ? Round6Contracts.NO_KEY : 37L);
        }

        @Override public Site leafSite(Bounds support, Coverage coverage) {
            return sparse && support.area() > 1 ? null : Source.super.leafSite(support, coverage);
        }

        @Override public boolean allowsBlockFallback(Bounds support, Coverage coverage) { return true; }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            int a = ids.get(from.bounds()), b = ids.get(to.bounds());
            calls.add(pair(a, b));
            return pass(a, b, from, to);
        }
    }

    /** Six backing blocks exceed this fixture's four cache slots. The fourth page is declined. */
    private static class LimitedStorage implements AdaptiveArcStorage {
        int writes, reads;
        int[] other, geometry;
        float[] elevation;

        @Override public long workspaceBytes() { return 1L << 20; }

        @Override public boolean append(int first, int[] other, int[] geometry, float[] elevation) {
            writes++;
            if (writes == 4) {
                assertEquals(this.other.length, first);
                return false;
            }
            assertTrue(writes <= 3);
            assertEquals((writes - 1) * other.length, first);
            if (writes == 1) {
                this.other = new int[3 * other.length];
                this.geometry = new int[3 * other.length];
                this.elevation = new float[3 * other.length];
            }
            System.arraycopy(other, 0, this.other, first, other.length);
            System.arraycopy(geometry, 0, this.geometry, first, other.length);
            System.arraycopy(elevation, 0, this.elevation, first, other.length);
            return true;
        }

        @Override public void read(int first, int[] other, int[] geometry, float[] elevation) {
            reads++;
            assertEquals(Math.min(readBlockEdges(), this.other.length), other.length);
            assertEquals(0, first % other.length);
            System.arraycopy(this.other, first, other, 0, other.length);
            System.arraycopy(this.geometry, first, geometry, 0, geometry.length);
            System.arraycopy(this.elevation, first, elevation, 0, elevation.length);
        }
    }
}
