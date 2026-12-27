package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.PriorityQueue;
import java.util.SplittableRandom;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** A stack whose great basins are walked in parts, against one walk and one pass per chunk. */
class BasinCutsTest {
    private static final int SIDE = 200, OUTLETS = 40;
    private static final Lattice GRID = new Lattice(SIDE, SIDE, 8);

    private static final class Lease implements FlowRouting.Lease {
        int calls, refused;

        @Override public void reserveRequired(long bytes) { if (++calls == refused) throw new IllegalStateException("refused"); }
    }

    @Test void partsGiveTheStackTheAreasAndTheOrderOfOneWalk() {
        var state = state();
        var lease = new Lease();
        var plain = new FlowRouting(GRID);
        var cut = new FlowRouting(GRID, lease);
        int[] subtree = new int[GRID.size], depth = new int[GRID.size];
        int nested = 0;
        try (var one = new RowParallel(1); var many = new RowParallel(16)) {
            for (int round = 0; round < 8; round++) {
                int[] receiver = forest(round);
                System.arraycopy(receiver, 0, plain.receiver, 0, receiver.length);
                System.arraycopy(receiver, 0, cut.receiver, 0, receiver.length);
                FlowLinks.directions(plain, GRID);
                FlowLinks.directions(cut, GRID);
                byte[] direction = plain.direction.clone();
                if (round == 3) {
                    cut.releaseStackScratch();
                    // The directory is granted. The first pages are asked for when the donors are already hidden.
                    lease.refused = lease.calls + 2;
                    assertThrows(IllegalStateException.class, () -> cut.buildStack(state, many));
                    assertArrayEquals(receiver, cut.receiver);
                    assertArrayEquals(direction, cut.direction);
                }
                plain.buildStack(state, one);
                cut.buildStack(state, many);
                String at = "round " + round;
                assertArrayEquals(receiver, cut.receiver, at);
                assertArrayEquals(direction, cut.direction, at);
                assertEquals(state.activeCount + plain.outletCount, plain.stackSize, at);
                assertEquals(plain.stackSize, cut.stackSize, at);
                assertEquals(plain.outletCount, cut.outletCount, at);
                assertEquals(plain.chunkCount, cut.chunkCount, at);
                assertArrayEquals(Arrays.copyOf(plain.chunkStart, plain.chunkCount + 1),
                    Arrays.copyOf(cut.chunkStart, cut.chunkCount + 1), at);
                assertArrayEquals(Arrays.copyOf(plain.stack, plain.stackSize), Arrays.copyOf(cut.stack, cut.stackSize), at);
                plain.accumulateArea(state, one);
                cut.accumulateArea(state, many);
                for (int i = 0; i < GRID.size; i++) {
                    assertEquals(Float.floatToRawIntBits(plain.area[i]), Float.floatToRawIntBits(cut.area[i]), at + " node " + i);
                }
                Arrays.fill(depth, -1);
                cut.cuts.downstreamFirst(cut, many, (chunk, from, to) -> {
                    for (int k = from; k < to; k++) {
                        int node = cut.stack[k], next = cut.receiver[node];
                        depth[node] = next < 0 ? 0 : depth[next] < 0 ? -2 : depth[next] + 1;
                    }
                });
                Arrays.fill(subtree, 0);
                for (int k = plain.stackSize - 1; k >= 0; k--) {
                    int node = plain.stack[k];
                    if (state.active(node)) subtree[node]++;
                    if (receiver[node] >= 0) subtree[receiver[node]] += subtree[node];
                }
                for (int k = 0; k < plain.stackSize; k++) {
                    int node = plain.stack[k];
                    assertEquals(receiver[node] < 0 ? 0 : depth[receiver[node]] + 1, depth[node], at + " node " + node);
                }
                int parts = 0;
                for (int c = 0; c < cut.chunkCount; c++) if (met(cut, c)) parts++;
                assertEquals(round > 0, parts > 0, at);
                for (int k = cut.chunkCount; k < cut.chunkCount + 1_100; k++) if (met(cut, k)) nested++;
                cut.cuts.choose(state, cut, subtree);
            }
        }
        // The cuts of the round before are partly stale: some lie inside others now.
        assertTrue(nested > 0);
    }

    private static boolean met(FlowRouting flow, int walk) { return flow.cuts.met(flow.cuts.first(walk), walk); }

    private static ErosionState state() {
        byte[] land = new byte[GRID.size];
        float[] height = new float[GRID.size], rain = new float[GRID.size];
        var random = new SplittableRandom(7);
        for (int i = 0; i < GRID.size; i++) {
            land[i] = 1;
            rain[i] = (float) (0.5 + random.nextDouble());
        }
        return new ErosionState(GRID, height, land, rain, rain, 0);
    }

    /** Trees that grow over their lightest neighbours from outlets on the border. A few patches differ from round to round. */
    private static int[] forest(int round) {
        int[] receiver = new int[GRID.size];
        Arrays.fill(receiver, -1);
        var open = new PriorityQueue<Long>();
        // One tree has the whole grid to itself for a while.
        open.add((long) (SIDE / 2) * SIDE);
        for (int k = 1; k < OUTLETS; k++) open.add((long) (0.46 * (1 << 30)) << 32 | k * 4);
        while (!open.isEmpty()) {
            int node = open.poll().intValue(), x = node % SIDE, z = node / SIDE;
            for (int k = 0; k < 8; k++) {
                int nx = x + Lattice.DX[k], nz = z + Lattice.DZ[k];
                if (nx < 1 || nz < 1 || nx > SIDE - 2 || nz > SIDE - 2) continue;
                int next = nz * SIDE + nx;
                if (receiver[next] >= 0) continue;
                receiver[next] = node;
                open.add((long) (weight(next, round) * (1 << 30)) << 32 | next);
            }
        }
        return receiver;
    }

    private static double weight(int node, int round) {
        int patch = node / SIDE / 20 * 10 + node % SIDE / 20;
        boolean changed = new SplittableRandom(1_000L * patch + round).nextDouble() < 0.2;
        return new SplittableRandom(node * 31L + (changed ? 1_000_003L * (round + 1) : 0)).nextDouble();
    }
}
