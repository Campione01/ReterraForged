package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;

/** Spills and flat ranks, kept for few nodes and derived for the others, against their definition on every node. */
class EpochSpillColumnsTest {
    @Test void everyNodeReadsItsMinimaxSpillAndItsFlatRank() {
        int raised = 0, ranked = 0, wet = 0, outside = 0, refused = 0;
        for (int seed = 0; seed < 60; seed++) {
            String[] outcome = new String[2];
            for (int way = 0; way < 2; way++) {
                String at = "seed " + seed + ", " + (way == 0 ? 1 : 16) + " workers";
                var state = island(seed);
                var topology = new EpochDrainage(state, new FlowRouting(state.lattice));
                topology.traceHeights();
                try (var rows = new RowParallel(way == 0 ? 1 : 16, null, SolveControl.NONE)) {
                    // The second rebuild has other raised nodes, so the first ones must be gone.
                    for (int round = 0; round < 2; round++) {
                        if (round == 1) for (int i = 0; i < state.z.length; i++) if (state.active(i)) state.z[i] = (state.z[i] * 7 + i % 5) % 23;
                        topology.rebuild(new Round6Contracts.EpochKey("island", 15, round), rows, SolveControl.NONE, new StageTimer(), 1);
                        float[] spill = spills(state);
                        int[] rank = ranks(state, spill);
                        for (int i = 0; i < spill.length; i++) {
                            assertEquals(bits(spill[i]), bits(topology.spill(i)), at);
                            assertEquals(rank[i], topology.flatRank(i), at);
                            if (Float.isInfinite(spill[i])) outside++;
                            else if (state.lakeId.get(i) >= 0) wet++;
                            else if (spill[i] != state.z[i]) raised++;
                            if (rank[i] > 0) ranked++;
                        }
                        // The bed of a lake follows its plane after the rebuild.
                        for (int i = 0; i < spill.length; i++) if (state.lakeId.get(i) >= 0) state.z[i] = Math.nextUp(state.lakeLevel[state.lakeId.get(i)]);
                        for (int i = 0; i < spill.length; i++) assertEquals(bits(spill[i]), bits(topology.spill(i)), at);
                        float[] ground = state.z.clone();
                        for (int i = 0; i < spill.length; i++) state.z[i] += 100;
                        for (int i = 0; i < spill.length; i++) assertEquals(bits(spill[i]), bits(topology.tracedSpill(i)), at);
                        System.arraycopy(ground, 0, state.z, 0, ground.length);
                    }
                    outcome[way] = "routed";
                } catch (EpochDrainage.InvalidDrainage noOutlet) {
                    outcome[way] = noOutlet.getMessage();
                    refused++;
                }
            }
            assertEquals(outcome[0], outcome[1], "seed " + seed);
        }
        assertTrue(raised > 500 && ranked > 500 && wet > 500 && outside > 500 && refused < 60,
            raised + " raised, " + ranked + " ranked, " + wet + " wet, " + outside + " outside, " + refused + " refused");
    }

    private static int bits(float value) { return Float.floatToRawIntBits(value); }

    /** Few heights for flats and closed pits, a lake with a registered outlet, and walls between the outlets of the border. */
    private static ErosionState island(int seed) {
        var random = new Random(seed);
        var lattice = new Lattice(19 + seed % 7, 80 + seed % 5, 8);
        var ground = new float[lattice.size];
        var land = new byte[lattice.size];
        var rain = new float[lattice.size];
        Arrays.fill(rain, 1);
        for (int i = 0; i < ground.length; i++) {
            boolean border = lattice.onBorder(i);
            land[i] = (byte) (border || random.nextInt(60) == 0 ? 0 : 1);
            ground[i] = border ? random.nextInt(3) : 1 + random.nextInt(4 + seed % 9);
        }
        var state = new ErosionState(lattice, ground, land, rain, rain, -10);
        for (int i = 0; i < ground.length; i++) if (!state.active(i) && random.nextInt(5) == 0) state.makeWall(i);
        int middle = 40 * lattice.width + 9;
        state.lakeCount = 1;
        state.lakeLevel = new float[] {3};
        state.lakeOutlet = new int[] {middle + 4};
        for (int row = -3; row <= 3; row++) {
            for (int col = -3; col <= 3; col++) {
                int i = middle + row * lattice.width + col;
                if (!state.active(i)) continue;
                state.lakeId.set(i, 0);
                state.flags[i] |= NodeFlags.LAKE;
            }
        }
        return state;
    }

    private static boolean legal(ErosionState state, int i) {
        return state.active(i) || state.terminal(i) != Round6Contracts.Terminal.NONE;
    }

    private static boolean edge(ErosionState state, int from, int to) {
        int lake = state.lakeId.get(from);
        return legal(state, to) && (lake < 0 || state.lakeId.get(to) == lake || state.lakeOutlet[lake] == to);
    }

    private static float[] spills(ErosionState state) {
        var level = new float[state.z.length];
        for (int i = 0; i < level.length; i++) level[i] = state.active(i) || !legal(state, i) ? Float.POSITIVE_INFINITY : state.z[i];
        for (boolean changed = true; changed; ) {
            changed = false;
            for (int i = 0; i < level.length; i++) {
                if (!state.active(i)) continue;
                float surface = state.lakeId.get(i) < 0 ? state.z[i] : state.lakeLevel[state.lakeId.get(i)];
                for (int offset : state.lattice.offset) {
                    if (!edge(state, i, i + offset) || !(Math.max(surface, level[i + offset]) < level[i])) continue;
                    level[i] = Math.max(surface, level[i + offset]);
                    changed = true;
                }
            }
        }
        return level;
    }

    private static int[] ranks(ErosionState state, float[] level) {
        var rank = new int[level.length];
        for (int i = 0; i < rank.length; i++) {
            if (!state.active(i)) continue;
            rank[i] = Integer.MAX_VALUE;
            for (int offset : state.lattice.offset) if (edge(state, i, i + offset) && level[i + offset] < level[i]) rank[i] = 0;
        }
        for (boolean changed = true; changed; ) {
            changed = false;
            for (int i = 0; i < rank.length; i++) {
                for (int offset : state.lattice.offset) {
                    if (rank[i] == 0 || !edge(state, i, i + offset) || level[i + offset] != level[i] || rank[i + offset] >= rank[i] - 1) continue;
                    rank[i] = rank[i + offset] + 1;
                    changed = true;
                }
            }
        }
        return rank;
    }
}
