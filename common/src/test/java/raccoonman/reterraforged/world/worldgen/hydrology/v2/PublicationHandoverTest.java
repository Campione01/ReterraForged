package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

/** A publication gives its columns back between the last steps and still writes the form of a solve that keeps them all. */
@ResourceLock(value = Resources.SYSTEM_PROPERTIES, mode = ResourceAccessMode.READ)
class PublicationHandoverTest {
    @Test void everyStepHoldsOnlyWhatItReadsAndTheFormIsTheSame() {
        var kept = new Observed();
        var whole = HydrologySolver.solveForPreparation(kept.input);
        var published = new Observed();
        var form = HydrologySolver.solveForPublication(published.input);
        assertEquals(whole.result.contentHash, form.result.contentHash);
        var packed = List.of("pack columns");
        assertEquals(Map.of("network", List.of(), "belt planing", List.of(), "stored form", List.of(), "packed", packed, "finish", packed), kept.missing);
        var routes = List.of("flow work");
        var layout = List.of("flow work", "flow routes", "last drop");
        var written = List.of("flow work", "flow routes", "last drop", "pack columns");
        var settled = List.of("flow work", "flow routes", "last drop", "runoff", "layers", "pack columns");
        assertEquals(Map.of("network", routes, "belt planing", routes, "stored form", layout, "packed", written, "finish", settled), published.missing);
        // What a step no longer holds has left the ledger with it.
        for (String step : kept.layers.keySet()) assertTrue(published.layers.get(step) < kept.layers.get(step), step);
        assertTrue(published.layers.get("finish") + 4L * form.state.lattice.size < published.layers.get("packed"), "the opening cover and layers");
        assertNull(form.solve.routing.stack);
        assertArrayEquals(whole.solve.routing.receiver, form.solve.routing.receiver);
        assertArrayEquals(whole.solve.routing.area, form.solve.routing.area);
        assertThrows(NullPointerException.class, () -> form.state.bedAt(0));
        // The block composition takes a missing layer for an empty one, so these three have to stay.
        assertArrayEquals(Objects.requireNonNull(whole.state.alluvium), form.state.alluvium);
        assertArrayEquals(Objects.requireNonNull(SparseColumns.plain(whole.state.supply)), SparseColumns.plain(form.state.supply));
        assertArrayEquals(Objects.requireNonNull(SparseColumns.plain(whole.state.minElevation)), SparseColumns.plain(form.state.minElevation));
        whole.solve.releaseMaterial();
    }

    /** The account reserves nothing for the graph from the survey on. */
    @Test void nothingOfTheGraphIsLeftForTheSurvey() {
        var graph = new TreeMap<String, WeakReference<Object>>();
        var run = new DriverLoanTest.Preparation(false, 16, false) {
            @Override void atPack() {
                graph.put("flow", new WeakReference<>(flow));
                graph.put("columns", new WeakReference<>(flow.data));
                graph.put("layout", new WeakReference<>(flow.mesh));
                flow = null;
                assertEquals(graph.keySet(), living(graph), "the coverage still reads it");
            }

            @Override BlockFacts finish() {
                assertEquals(Set.of(), living(graph));
                return super.finish();
            }
        };
        HydrologySolver.solveForPublication(run.input);
        assertEquals(3, graph.size());
    }

    private static Set<String> living(Map<String, WeakReference<Object>> parts) {
        System.gc();
        var living = new java.util.TreeSet<>(parts.keySet());
        living.removeIf(name -> parts.get(name).refersTo(null));
        return living;
    }

    @Test void theBeltRoutesAgainOnAFlowThatGaveItsColumnsBack() {
        String expected = null;
        for (boolean handed : new boolean[] {false, true}) {
            var run = new BorrowedTerrainTest.Run(new BorrowedTerrainTest.Island(), true, -1);
            var result = run.solve(16);
            var flow = (RegularFlow) result.adaptiveFlow;
            float[] surface = flow.grid.surface;
            int[] hint = flow.grid.hint;
            byte[] closed = flow.grid.closed;
            if (handed) PublicationHandover.toNetwork(result);
            // The network and the packs go on with the columns of its surface.
            var columns = run.state.packColumns;
            assertEquals(handed, columns.heights() == surface || columns.changes() == surface);
            assertEquals(handed, columns.streams() == hint || columns.places() == hint);
            assertEquals(handed, columns.flags() == closed || columns.details() == closed);
            assertEquals(handed, flow.data.height == null && flow.data.faces == null && flow.weight == null);
            // Lower every third dry node as the belt does, never under its receiver.
            var state = run.state;
            int lowered = 0;
            for (int at = 0; at < result.routing.stackSize; at++) {
                int node = result.routing.stack[at], to = result.routing.receiver[node];
                if (node % 3 != 0 || to < 0 || !BeltPlaning.movable(state, node)) continue;
                float height = Math.max(Math.nextUp(state.z[to]), state.z[node] - 4);
                if (height >= state.z[node]) continue;
                state.z[node] = height;
                lowered++;
            }
            assertTrue(lowered > 50);
            // Corridor selection sees the rerouted topology before the pack takes its rank column back.
            var rebound = new ArrayList<String>();
            var adaptive = run.adaptive;
            var observed = new AdaptiveEpochInput(adaptive.domainKey(), adaptive.domain(), adaptive.surface(), (next, current) -> {
                assertSame(result.adaptiveFlow, next);
                rebound.add(FoundationEpochBoundaryTest.identity(current, run.flow));
                return List.of();
            }, adaptive.channelArea());
            int[] streams = columns.streams();
            var in = new HydrologyInput(0, 0, state.lattice.spacing, state.lattice.width, state.lattice.height, 63.3, run.island.terrain,
                run.island.kinds, new byte[state.lattice.size], run.island.rock, run.island.rain, run.parameters, null, null, run)
                .withAdaptiveEpoch(observed);
            ErosionSolver.routeAfterBelt(result, run.parameters, in, true);
            assertNotSame(flow, result.adaptiveFlow);
            assertSame(streams, columns.streams());
            assertEquals(1, rebound.size());
            String routed = result.adaptiveFlow.fingerprint(SolveControl.NONE) + rebound.getFirst();
            if (expected == null) expected = routed;
            assertEquals(expected, routed);
            result.releaseMaterial();
        }
    }

    /** Names at the start of every late step what the solve no longer holds. */
    private static final class Observed extends DriverLoanTest.Preparation {
        final Map<String, List<String>> missing = new TreeMap<>();
        final Map<String, Long> layers = new TreeMap<>();

        Observed() { super(false, 16, false); }

        /** A crater in the middle becomes a lake. Without one no node has an incision floor. */
        @Override void shape(BorrowedTerrainTest.Island island) {
            int side = island.lattice.width;
            for (int i = 0; i < island.terrain.length; i++) {
                double away = Math.hypot(i % side - side / 2, i / side - side / 2);
                if (away < 11) island.terrain[i] = 110 + (away < 8 ? 0 : 40);
            }
        }

        @Override public void progress(String stage, double fraction) {
            super.progress(stage, fraction);
            if (fraction == 0 && (stage.equals("network") || stage.equals("belt planing") || stage.equals("stored form"))) look(stage);
        }

        @Override void atPack() { look("packed"); }

        @Override BlockFacts finish() {
            look("finish");
            return super.finish();
        }

        private void look(String step) {
            var gone = new ArrayList<String>();
            if (flow.data.height == null && flow.data.weight == null && flow.data.area == null && flow.data.faces == null) gone.add("flow work");
            if (flow.data.recv == null && flow.data.basin == null) gone.add("flow routes");
            if (state.lastDrop == null) gone.add("last drop");
            if (state.runoff == null) gone.add("runoff");
            if (state.deposited == null && state.lakeBedFill == null && state.z0 == null) gone.add("layers");
            if (state.packColumns == null) gone.add("pack columns");
            missing.put(step, gone);
            layers.put(step, ErosionSolver.publicationMaterial(state));
        }
    }
}
