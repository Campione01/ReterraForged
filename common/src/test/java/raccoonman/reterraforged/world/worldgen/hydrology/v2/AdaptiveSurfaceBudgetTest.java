package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;

class AdaptiveSurfaceBudgetTest {
    private static final class Shortage extends RuntimeException {}
    private static final class Projection implements AdaptiveSurfaceBatch {
        int scalar, batched;
        @Override public boolean supportsBatches() { return true; }
        @Override public long batchBytes(int count) { return 2048; }
        @Override public boolean scratchShortage(RuntimeException error) { return error instanceof Shortage; }
        @Override public Sample sample(Leaf leaf) { this.scalar++; return leaf.site().base(); }
        @Override public void crossings(RowParallel rows, Leaf[] a, Leaf[] b, Crossing[] base, Crossing[] current,
                                        RuntimeException[] errors, int count) { throw new AssertionError(); }
        @Override public void samples(RowParallel rows, Leaf[] leaves, Sample[] result, RuntimeException[] errors, int count) {
            this.batched += count;
            for (int i = 0; i < count; i++) result[i] = leaves[i].site().base();
        }
    }

    @Test
    void aLaterMandatoryAllocationFitsWithoutOptionalScratchAndRemainingNodesUseScalar() {
        int nodes = AdaptiveSurfaceBatch.SIZE + 1;
        var leaves = new AdaptiveLeaves(new Bounds(0, 0, nodes, 1), new Profile(128, 32, 4), nodes);
        for (int i = 0; i < nodes; i++) {
            var site = new Site(i, 0, new Sample(i, 1), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
            leaves.append(3, new Bounds(i, 0, i + 1, 1), new Coverage(1, 0, 0, 0), site, ignored -> {});
        }
        var index = AdaptiveFlowIndex.build(leaves, SolveControl.NONE, ignored -> {});
        long[] cap = {Long.MAX_VALUE};
        AdaptiveDrainage.AllocationAdmission admission = (required, resident, material, allocation) -> {
            if (required > cap[0]) {
                assertEquals(AdaptiveDrainage.Allocation.OPTIONAL, allocation);
                throw new Shortage();
            }
        };
        var budget = new AdaptiveFlowStorage.Budget(admission);
        var surface = new Projection();
        long initial = budget.bytes();
        cap[0] = initial + surface.batchBytes(AdaptiveSurfaceBatch.SIZE);
        try (var rows = new RowParallel(16)) {
            int[] visited = {0};
            AdaptiveFlowSurfaceReads.samples(leaves, index, surface, rows, budget, SolveControl.NONE, (node, sample) -> {
                assertEquals(visited[0]++, node);
                if (node == 0) budget.add(64, 0);
            });
            assertEquals(nodes, visited[0]);
            assertEquals(1, surface.scalar);
            assertEquals(AdaptiveSurfaceBatch.SIZE, surface.batched);
            assertEquals(initial + 64, budget.bytes());
            var unrelated = new AdaptiveFlowStorage.Budget(required -> {
                if (required > initial) throw new IllegalArgumentException("unrelated admission fault");
            });
            assertThrows(IllegalArgumentException.class, () -> AdaptiveFlowSurfaceReads.samples(leaves, index, surface,
                rows, unrelated, SolveControl.NONE, (node, sample) -> { throw new AssertionError(); }));
        }
    }
}
