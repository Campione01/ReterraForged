package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.function.LongConsumer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Source;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** Side and corner contacts through certified D8 passes between disjoint adaptive supports. */
final class AdaptiveLeafContacts {
    private final Profile profile;
    private final Bounds frame;
    private final AdaptiveLeaves leaves;
    private final AdaptiveLeafLocator locator;
    private final Source source;
    private final CompactAdaptiveGraph.Builder graph;
    private final SolveControl control;
    private final int[] neighbors;
    private int size;

    static long scratchBytes(Profile profile) {
        return 1024L + (long) Integer.BYTES * (4 * profile.coarse() + 4);
    }

    static CompactAdaptiveGraph compile(AdaptiveSurfaceSampling.Hierarchy tree, Source source,
                                        LongConsumer admission, SolveControl control) {
        AdaptiveBootstrapProgress.complete(control, 30);
        int capacity = 4 * tree.profile().coarse() + 4;
        AdaptiveLeaves leaves = tree.leaves();
        // The compiler, one perimeter and the two materialized leaf values used by a callback.
        long contactBytes = scratchBytes(tree.profile());
        var storage = source.arcStorage(leaves.size(), CompactAdaptiveGraph.pageSize(leaves.size()));
        var graph = new CompactAdaptiveGraph.Builder(leaves, storage, admission,
            leaves.retainedBytes() + tree.locator().retainedBytes() + contactBytes,
            leaves.payloadBytes() + tree.locator().payloadBytes());
        new AdaptiveLeafContacts(tree, source, graph, control, capacity).visit();
        tree.releaseLocator();
        AdaptiveBootstrapProgress.complete(control, 55);
        return graph.finish(control);
    }

    private AdaptiveLeafContacts(AdaptiveSurfaceSampling.Hierarchy tree, Source source, CompactAdaptiveGraph.Builder graph,
                                 SolveControl control, int capacity) {
        this.profile = tree.profile();
        this.frame = tree.bounds();
        this.leaves = tree.leaves();
        this.locator = tree.locator();
        this.source = source;
        this.graph = graph;
        this.control = control;
        this.neighbors = new int[capacity];
    }

    private void visit() {
        int contacts = 0;
        var grid = source.materialGrid();
        for (int first = 0; first < leaves.size(); first++) {
            if ((first & 1023) == 0) {
                control.check();
                AdaptiveBootstrapProgress.advance(control, 30, 55, first, leaves.size());
            }
            if (!graph.beginLeaf(first)) continue;
            size = 0;
            int x0 = leaves.x0(first), x1 = leaves.x1(first);
            int z0 = leaves.z0(first), z1 = leaves.z1(first);
            // Top and bottom include the corners. Clipping before stepping also handles signed world limits.
            int left = x0 > frame.x0() ? x0 - 1 : x0;
            int right = x1 < frame.x1() ? x1 + 1 : x1;
            if (z0 > frame.z0()) horizontal(first, left, right, z0 - 1);
            if (z1 < frame.z1()) horizontal(first, left, right, z1);
            if (x0 > frame.x0()) vertical(first, z0, z1, x0 - 1);
            if (x1 < frame.x1()) vertical(first, z0, z1, x1);
            if (size == 0) continue;

            Arrays.sort(neighbors, 0, size);
            Leaf a = leaves.get(first);
            for (int i = 0; i < size; i++) {
                int second = neighbors[i];
                if (i != 0 && second == neighbors[i - 1]) continue;
                if ((contacts++ & 1023) == 0) control.check();
                Leaf b = leaves.get(second);
                if (a.coverage().owned() == 0 && b.coverage().owned() == 0) continue;
                boolean port = AdaptiveFlowPorts.crossesInterface(profile, a, b);
                boolean forward = add(first, second, a, b, port);
                boolean reverse = add(second, first, b, a, port);
                // One sorted contact covers both directions, including a reverse-only certificate.
                if ((forward || reverse) && a.coverage().owned() != 0 && b.coverage().owned() != 0) {
                    graph.ownedPair(port && (grid == null || AdaptiveMaterialRouting.potentialDonorPair(a, b,
                        grid.originX(), grid.originZ(), grid.width(), grid.height(), grid.spacing())));
                }
            }
        }
    }

    private void horizontal(int first, int x, int endX, int z) {
        while (x < endX) {
            int adjacent = locator.find(x, z);
            if (adjacent > first && participates(adjacent)) neighbors[size++] = adjacent;
            x = leaves.x1(adjacent);
        }
    }

    private void vertical(int first, int z, int endZ, int x) {
        while (z < endZ) {
            int adjacent = locator.find(x, z);
            if (adjacent > first && participates(adjacent)) neighbors[size++] = adjacent;
            z = leaves.z1(adjacent);
        }
    }

    private boolean participates(int leaf) {
        return leaves.owned(leaf) != 0 || leaves.terminal(leaf) != Terminal.NONE;
    }

    private boolean add(int fromIndex, int toIndex, Leaf from, Leaf to, boolean port) {
        if (from.coverage().owned() == 0) return false;
        Crossing cross = source.crossing(from, to);
        if (cross == null) return false;
        validateCrossing(from, to, cross);
        graph.add(fromIndex, toIndex, from, cross, port, to.site().terminal() != Terminal.NONE);
        return true;
    }

    static void validateCrossing(Leaf from, Leaf to, Crossing cross) {
        long dx = Math.abs((long) cross.fromX() - cross.toX());
        long dz = Math.abs((long) cross.fromZ() - cross.toZ());
        if (!Float.isFinite(cross.elevation()) || dx > 1 || dz > 1 || dx + dz == 0
                || !from.bounds().contains(cross.fromX(), cross.fromZ())
                || !to.bounds().contains(cross.toX(), cross.toZ())) {
            throw new Refusal(Reason.UNCERTIFIED_CROSSING, "invalid exact adaptive crossing " + cross);
        }
    }
}
