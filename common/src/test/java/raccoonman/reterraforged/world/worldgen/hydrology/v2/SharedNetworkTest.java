package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/** On epoch axes the network packed as the join reference is the one the solve goes on with. */
class SharedNetworkTest {
    private static final Lattice GRID = new Lattice(48, 40, 12);
    private static final float BANK = 74;
    private static final int TRUNK = 20;

    @Test
    void theSettingsOfGorgesBeltsAndClassesDoNotReachEpochAxes() {
        for (int threads : new int[]{1, 16}) {
            var given = settings();
            assertTrue(given.entrenched && given.planform.active());
            assertTrue(!ChannelNetwork.evolvesPlanform(given));
            var valley = new Valley();
            var solve = extract(valley, given, threads, true);
            var plain = new ChannelNetwork.Parameters();
            given.asMap().forEach((name, value) -> plain.set(name, value.toString()));
            plain.set("entrenched", "0");
            var reference = extract(valley, plain, threads, false);
            assertEquals(columns(solve), columns(reference));
            assertArrayEquals(solve.nodeOrder, reference.nodeOrder);
            assertTrue(solve.streams.size() > 4);
        }
    }

    @Test
    void beltPlaningHasNothingToWorkOnWithoutAPlanform() {
        var valley = new Valley();
        var network = extract(valley, settings(), 1, true);
        assertNull(network.planformRun);
        assertNull(network.entrenched);
        float[] before = valley.state.z.clone();
        byte[] flags = valley.state.flags.clone();
        var solved = new ErosionSolver.Result();
        solved.routing = valley.flow;
        var report = BeltPlaning.apply(valley.state, solved, network, ErosionParameters.builder().set("beltPlaneMax", "4").build(), 0, 0,
            SolveControl.NONE);
        assertEquals(0, report.lowered);
        assertArrayEquals(before, valley.state.z);
        assertArrayEquals(flags, valley.state.flags);
    }

    private static ChannelNetwork.Parameters settings() {
        var given = new ChannelNetwork.Parameters().set("planform.migration", "1").set("entrenched", "1").set("oldReliefShare", "0.3")
            .set("c4Hydraulics", "1");
        given.areaChannel = GRID.cellArea();
        given.seed = 42;
        return given;
    }

    private static ChannelNetwork extract(Valley valley, ChannelNetwork.Parameters settings, int threads, boolean belt) {
        var selected = ActiveChannelSelection.select(valley.state, valley.flow, 0, 0, settings.areaChannel, SolveControl.NONE);
        return ChannelNetwork.extract(valley.state, valley.flow, settings, 0, 0, threads, null, belt, false, true, selected,
            null, null, (x, z) -> BANK, SolveControl.NONE);
    }

    private static List<String> columns(ChannelNetwork network) {
        var out = new ArrayList<String>();
        for (var s : network.streams) {
            for (double[] column : new double[][]{s.x, s.z, s.water, s.bed, s.width, s.baseWidth, s.param}) out.add(Arrays.toString(column));
            out.add(Arrays.toString(s.nodes) + Arrays.toString(s.reaches) + Arrays.toString(s.shoulder) + s.endNode + " " + s.receivingStream + " "
                + s.joinWater + " " + s.order + " " + s.mouthVertex + " " + s.length + " " + s.slope + " " + s.phaseLinks);
        }
        for (var r : network.reaches) {
            out.add(Arrays.toString(r.nodes) + r.endNode + " " + r.downstreamReach + " " + r.order + " " + r.stream + " " + r.fromLake + " " + r.length
                + r.oceanMouth + r.lakeMouth + r.partitionMouth + r.throughLake);
        }
        out.add(network.relicts.size() + " " + network.cutoffs.size() + " " + network.smoothedSpans().size() + network.smoothingRejections()
            + network.approachRefusedCount());
        return out;
    }

    /** A trunk with an arm from either side at every eighth node. */
    private static final class Valley {
        final ErosionState state;
        final FlowRouting flow = new FlowRouting(GRID);

        Valley() {
            byte[] land = new byte[GRID.size];
            float[] datum = new float[GRID.size], ones = new float[GRID.size];
            Arrays.fill(land, (byte) 1);
            Arrays.fill(datum, BANK);
            Arrays.fill(ones, 1);
            state = new ErosionState(GRID, datum, land, ones, ones, 62);
            state.floorRecord = new FloorRecord(GRID.size, 30);
            for (int i = 0; i < GRID.size; i++) state.z[i] = BANK + 0.01f * (GRID.width - i % GRID.width) + 0.02f * Math.abs(i / GRID.width - TRUNK);
            int outlet = TRUNK * GRID.width + 44;
            state.makeFixedOutlet(outlet, BANK);
            int[] basin = new int[GRID.size];
            Arrays.fill(basin, outlet);
            state.epochWriteMask = new EpochWriteMask();
            state.epochWriteMask.finish(basin);
            Arrays.fill(flow.receiver, -1);
            flow.stack[flow.stackSize++] = outlet;
            for (int x = 43; x >= 4; x--) link(TRUNK * GRID.width + x, 1, 900_000 + 20_000 * x);
            for (int x = 12; x <= 36; x += 8) {
                for (int side : new int[]{-1, 1}) {
                    for (int k = 1; k <= 7; k++) link((TRUNK + side * k) * GRID.width + x - k, 1 - side * GRID.width, 400_000);
                    for (int k = 8; k <= 14; k++) link((TRUNK + side * k) * GRID.width + x - 7, -side * GRID.width, 300_000);
                }
            }
        }

        private void link(int node, int offset, float area) {
            for (byte d = 0; d < GRID.offset.length; d++) {
                if (GRID.offset[d] != offset) continue;
                flow.receiver[node] = node + offset;
                flow.direction[node] = d;
                flow.area[node] = area;
                flow.stack[flow.stackSize++] = node;
                return;
            }
            throw new AssertionError("not a D8 link");
        }
    }
}
