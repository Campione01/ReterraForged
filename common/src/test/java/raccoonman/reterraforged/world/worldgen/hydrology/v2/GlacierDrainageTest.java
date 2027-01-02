package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GlacierDrainageTest {
    private static final int W = 97, CENTRE = W / 2;
    private static final int TOE = CENTRE * W + CENTRE;
    private static final int STEP = 12;

    /** The ice is 12 nodes long and 11 wide, its trough the given blocks deep in the middle. */
    private static ErosionState valley(double slope, boolean melt, double trough) {
        var grid = new Lattice(W, W, STEP);
        var rock = new float[grid.size];
        var rain = new float[rock.length];
        var land = new byte[rock.length];
        Arrays.fill(land, (byte) 1);
        Arrays.fill(rain, 1);
        for (int i = 0; i < rock.length; i++) {
            double x = (i % W - CENTRE) * STEP, z = (i / W - CENTRE) * STEP;
            rock[i] = (float) Math.max(62, 300 - x * slope + z * z * 0.002);
        }
        var state = new ErosionState(grid, rock, land, rain, rain, 62);
        int n = 12, side = 5;
        float[] y = new float[n * (2 * side + 1)], bed = y.clone(), roof = y.clone();
        int[] axis = new int[n];
        for (int i = 0; i < y.length; i++) {
            int row = i / n - side;
            y[i] = rock[TOE - n + 1 + i % n + row * W];
            bed[i] = (float) (y[i] - trough * (1 - row * row / 36.0));
            roof[i] = bed[i] + 10;
            if (row == 0) axis[i % n] = i;
        }
        var valley = new GlacierPlan.Valley((CENTRE - n + 1) * STEP, (CENTRE - side) * STEP, n, 2 * side + 1, STEP,
            y, bed, roof, axis, 1, 100, 0);
        state.glaciers = new GlacierBasins(new GlacierPlan.Domain(0, 0, W, W, STEP, 62, 42),
            new GlacierPlan.Settings(1, 0.5, 0.7, 0.5, 0.5, 0.5, true, melt), List.of(valley), 0);
        return state;
    }

    @Test void overdeepeningKeepsTheSpillAndTheBorrowedHeights() {
        var state = valley(0.025, true, 36);
        var raw = state.z0.clone();
        var rules = ErosionParameters.builder().build();
        HydrologicalConditioner.condition(state, rules);
        assertArrayEquals(raw, state.z0);
        assertNull(state.initialSurface);
        int node = TOE - 5;
        int lake = state.lakeId.get(node);
        assertTrue(lake >= 0);
        assertTrue(state.bedAt(node) < state.lakeLevel[lake] - rules.lakeMinDepth);
        assertEquals(1, state.lakeCount);
        assertTrue(state.lakeOutlet[lake] >= 0);
        assertTrue(state.z[state.lakeOutlet[lake]] <= state.lakeLevel[lake]);
        assertEquals(-1, state.lakeId.get(TOE + 7));
    }

    @Test void aSnoutOnGroundThatHoldsNoWaterHasNoLake() {
        for (double slope : new double[] {0, 0.025, 0.1}) {
            var state = valley(slope, true, 0);
            HydrologicalConditioner.condition(state, ErosionParameters.builder().build());
            assertEquals(0, state.lakeCount, "slope " + slope);
        }
    }

    @Test void theTroughCannotWearAFrozenCraterNode() {
        var state = valley(0.025, true, 36);
        int centre = TOE - 5;
        float rock = state.z0[centre];
        state.makeWall(centre);
        HydrologicalConditioner.condition(state, ErosionParameters.builder().build());
        assertTrue(state.wall(centre));
        assertEquals(-1, state.lakeId.get(centre));
        assertEquals(rock, state.bedAt(centre));
        assertTrue(state.bedAt(centre + 1) < state.z0[centre + 1]);
    }

    @Test void aGorgeDrainsToTheFirstOpenReceiverWithoutAnotherContribution() {
        var state = valley(0.35, true, 0);
        var rules = ErosionParameters.builder().build();
        HydrologicalConditioner.condition(state, rules);
        assertEquals(0, state.lakeCount);
        var flow = new FlowRouting(state.lattice);
        flow.computeReceivers(state, rules, null, 0, W);
        var marked = new BitSet();
        marked.set(TOE - 14);
        var runoff = state.runoff.clone();
        state.glaciers.emerge(state, flow, marked);
        assertEquals(2, marked.cardinality());
        assertTrue(marked.get(TOE - 14));
        assertTrue(marked.get(flow.receiver[TOE]));
        assertArrayEquals(runoff, state.runoff);
    }
}
