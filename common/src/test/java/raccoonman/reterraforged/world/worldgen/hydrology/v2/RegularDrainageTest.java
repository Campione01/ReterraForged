package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

class RegularDrainageTest {
    @Test void flatAcrossTilesDrainsToThePartitionAndPublishesExactlyOnce() {
        var reference = solve(1);
        assertEquals(reference, solve(4));
        assertEquals(reference, solve(16));
    }

    private static String solve(int workers) {
        var lattice = new Lattice(17, 17, 8);
        var land = new byte[lattice.size];
        var height = new float[lattice.size];
        var rain = new float[lattice.size];
        Arrays.fill(rain, 1f);
        for (int i = 0; i < land.length; i++) {
            if (!lattice.onBorder(i)) {
                land[i] = 1;
                height[i] = 12;
                // Nonuniform dyadic supply exposes changes in donor accumulation.
                rain[i] = i % 5 == 0 ? 0x1.0p-50f : 1.0f + (i % 11) / 16.0f;
            }
        }
        var state = new ErosionState(lattice, height, land, rain, rain, rain, 0);
        var frame = new Bounds(0, 0, 136, 136);
        var source = new Flat();
        var domain = new AdaptiveDrainage.Domain(frame, new AdaptiveDrainage.Profile(128, 32, 4),
            source, 5000, source);
        var input = new AdaptiveEpochInput("flat", domain, (st, flow) -> leaf -> leaf.site().base(), null, 16);
        var material = new EpochDrainage(state, new FlowRouting(lattice));
        try (var rows = new RowParallel(workers)) {
            EvolutionEngine engine = EvolutionEngine.open(input, null, 0, null, state, material, height, rows, SolveControl.NONE);
            assertTrue(engine instanceof RegularDrainage);
            var base = engine.solveBase(new EpochKey("flat", 30, 0), rows, 0);
            var initial = base.fingerprint(SolveControl.NONE);
            var surface = input.surface().bind(state, material);
            engine.begin();
            var mixed = engine.solve(new EpochKey("flat", 30, 1), surface, rows, 0, base);
            String first = mixed.fingerprint(SolveControl.NONE);
            engine.commit();
            engine.begin();
            var flow = (RegularFlow) engine.solve(new EpochKey("flat", 30, 30), surface, rows, 0, base);
            engine.commit();
            // Cross-band paths improve provisional labels in the plateau
            // interior, while resolved banks keep their local labels.
            assertTrue(flow.global > 0);
            if (workers > 1) assertTrue(flow.global < flow.unresolved);
            long total = 0;
            for (int i = 0; i < flow.nodeCount(); i++) {
                if (flow.receiver(i) < 0) {
                    assertEquals(Terminal.AUTHORIZED_PARTITION, flow.terminal(i));
                    total += flow.exactGeometricArea(i);
                }
            }
            assertEquals(120 * 120, total);
            assertEquals(source.coverage(frame), RegularCoverage.publish(flow, List.of()).coverage().coverage());
            assertEquals(1, source.bindings);
            assertTrue(source.grants > 0);
            assertEquals(initial, base.fingerprint(SolveControl.NONE));
            // The published traversal includes inter-tree ordering, which
            // is not part of the stored flow fingerprint.
            var order = new int[flow.nodeCount()];
            for (int i = 0; i < order.length; i++) order[i] = flow.downstreamFirst(i);
            return initial + first + flow.fingerprint(SolveControl.NONE) + Arrays.toString(order);
        }
    }

    private static class Flat implements AdaptiveDrainage.Source, AdaptiveDrainage.MaterialAdmission {
        int grants, bindings;

        @Override public Coverage coverage(Bounds box) {
            int w = Math.max(0, Math.min(128, box.x1()) - Math.max(8, box.x0()));
            int h = Math.max(0, Math.min(128, box.z1()) - Math.max(8, box.z0()));
            return new Coverage(w * h, 0, 0, box.area() - w * h);
        }

        @Override public Site exactSample(int x, int z) {
            boolean inside = x >= 8 && z >= 8 && x < 128 && z < 128;
            return inside ? new Site(x, z, new Sample(12, 1), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY)
                : new Site(x, z, new Sample(0, 0), Kind.GUARD, Terminal.AUTHORIZED_PARTITION, z * 136L + x);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            throw new AssertionError("regular routing requested a native pass");
        }

        @Override public void graphReady(AdaptiveDrainage.GraphSize size) { bindings++; }

        @Override public void admit(long total, long payload, long material, boolean resume) {
            assertTrue(total >= payload);
            grants++;
        }
    }
}
