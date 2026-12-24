package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SparseColumnTest {
    private static final Lattice GRID = new Lattice(211, 170, 8);
    private static final double SEA = 62;

    @Test
    void everyBitPatternReadsBackAndOnlyTouchedPagesTakeSpace() {
        int n = 40 * 32_768 + 17;
        for (float common : new float[]{0f, Float.NaN, Float.NEGATIVE_INFINITY}) {
            var column = new SparseColumn(n, common);
            var plain = new float[n];
            Arrays.fill(plain, common);
            long directory = 4L * Math.ceilDiv(n, 32);
            var random = new SplittableRandom(11);
            for (int round = 0; round < 2; round++) {
                column.set(n - 1, common);
                assertEquals(round == 0 ? directory : directory + 4L * 32_768, column.retainedBytes(), "the common value needs no page");
                for (int k = 0; k < 900; k++) {
                    int node = k < 4 ? new int[]{0, 31, 32, n - 1}[k] : random.nextInt(n);
                    float value = switch (k % 4) {
                        case 0 -> -0f;
                        case 1 -> Float.intBitsToFloat(0x7fc00001);
                        case 2 -> common;
                        default -> (float) random.nextDouble(-90, 300);
                    };
                    column.set(node, value);
                    plain[node] = value;
                }
                same(plain, column, common);
                assertEquals(directory + 4L * 32_768, column.retainedBytes(), "900 pages fit into one chunk");
                column.clear();
                Arrays.fill(plain, common);
                same(plain, column, common);
            }
            assertThrows(IndexOutOfBoundsException.class, () -> column.set(n, 1f));
        }
    }

    private static void same(float[] plain, SparseColumn column, float common) {
        int bits = Float.floatToRawIntBits(common), next = column.next(0);
        for (int i = 0; i < plain.length; i++) {
            int expected = Float.floatToRawIntBits(plain[i]);
            if (expected != Float.floatToRawIntBits(column.get(i))) fail("node " + i);
            if (expected != bits) {
                assertEquals(i, next);
                next = column.next(i + 1);
            }
        }
        assertEquals(plain.length, next);
    }

    @Test
    void writersOfOnePageLoseNothing() {
        int n = 3 * 32_768;
        try (var workers = new RowParallel(16)) {
            for (int round = 0; round < 40; round++) {
                var column = new SparseColumn(n, Float.NEGATIVE_INFINITY);
                // Every writer writes a node of every page. Eight readers start beside the first eight writers.
                workers.forTasks(32 + 8, at -> {
                    if (at < 16 && at % 2 == 1) {
                        readBeside(column, at);
                    } else {
                        for (int i = at < 16 ? at / 2 : at - 8; i < n; i += 32) column.set(i, i);
                    }
                });
                for (int i = 0; i < n; i++) if (column.get(i) != i) fail("round " + round + " node " + i);
                assertEquals(n / 8 + 4L * (n + 32), column.retainedBytes());
            }
        }
    }

    // Waits a little at every page, so that it looks at one while a writer opens it. A node has the common value or its own.
    private static void readBeside(SparseColumn column, int first) {
        for (int i = first; i < column.size(); i += 32) {
            for (int look = 0; look < 1_000; look++) {
                float value = column.get(i);
                if (value == i) break;
                if (value != Float.NEGATIVE_INFINITY) throw new AssertionError("node " + i + " read as " + value);
            }
        }
    }

    // The substrate as it was: a copy of the datum, a bit for every node with a value of its own.
    private static final class Dense {
        final float[] z0;
        float[] beds;
        final BitSet own = new BitSet();

        Dense(float[] z0) { this.z0 = z0; }

        float[] bed() { return beds == null ? z0 : beds; }

        boolean preserve(int node, float ground, float cover) {
            if (bed()[node] + cover == ground) return true;
            float substrate = ground - cover;
            if (substrate + cover != ground) return false;
            if (beds == null) beds = z0.clone();
            beds[node] = substrate;
            own.set(node);
            return true;
        }

        void release(int node) {
            if (!own.get(node)) return;
            own.clear(node);
            beds[node] = z0[node];
            if (own.isEmpty()) beds = null;
        }

        void rescale(int node, float next, double ratio, boolean additive) {
            if (beds == null) return;
            if (!own.get(node)) beds[node] = next;
            else beds[node] = additive ? (float) ((double) beds[node] + ((double) next - z0[node]))
                : (float) (SEA + ratio * ((double) beds[node] - SEA));
        }

        Dense copy() {
            var copy = new Dense(z0.clone());
            copy.beds = beds == null ? null : beds.clone();
            copy.own.or(own);
            return copy;
        }
    }

    @Test
    void submergedBedsMoveAndReturnLikeTheFullCopy() {
        int n = GRID.size;
        var random = new SplittableRandom(3);
        byte[] land = new byte[n];
        float[] datum = new float[n], drivers = new float[n];
        Arrays.fill(land, (byte) 1);
        Arrays.fill(drivers, 1f);
        for (int i = 0; i < n; i++) datum[i] = (float) random.nextDouble(63, 140);
        var state = new ErosionState(GRID, datum.clone(), land, drivers, drivers, SEA);
        var dense = new Dense(datum.clone());
        assertSame(state.z0, state.bed(), "no bed of its own, no copy");
        int equalToDatum = 0, refused = 0;
        ErosionState.SubstrateSnapshot saved = null;
        Dense before = null;
        for (int round = 0; round < 24; round++) {
            for (int k = 0; k < 300; k++) {
                int node = random.nextInt(n);
                float cover = k % 3 == 0 ? 0f : (float) random.nextDouble(0, 4);
                float ground = k % 5 == 0 ? state.z0[node] : (float) random.nextDouble(63, 140);
                if (random.nextInt(4) == 0) {
                    state.releaseSubmergedBed(node);
                    dense.release(node);
                } else {
                    boolean kept = state.preserveSubmergedBed(node, ground, cover);
                    assertEquals(dense.preserve(node, ground, cover), kept);
                    if (!kept) refused++;
                }
            }
            // A bed may meet the datum by chance and must still move by its own rule afterwards.
            for (int k = 0; k < 20; k++) {
                int node = random.nextInt(n);
                float apart = state.z0[node] + 5, back = state.z0[node];
                assertTrue(state.preserveSubmergedBed(node, apart, 0) && dense.preserve(node, apart, 0));
                assertTrue(state.preserveSubmergedBed(node, back, 0) && dense.preserve(node, back, 0));
                equalToDatum++;
            }
            compare(dense, state);
            if (round % 6 == 2) {
                saved = state.snapshotSubmergedBeds();
                before = dense.copy();
                assertArrayEquals(dense.own.stream().toArray(), saved.nodes());
            }
            double ratio = 1 + 0.01 * (round + 1);
            boolean additive = round % 2 == 0;
            for (int i = 0; i < n; i++) {
                float next = (float) (SEA + ratio * ((double) state.z0[i] - SEA));
                state.rescaleSubmergedBed(i, next, ratio, additive);
                dense.rescale(i, next, ratio, additive);
                state.z0[i] = dense.z0[i] = next;
            }
            compare(dense, state);
            if (round % 6 == 4) {
                System.arraycopy(before.z0, 0, state.z0, 0, n);
                long held = state.heldBytes();
                state.restoreSubmergedBeds(saved);
                assertEquals(held, state.heldBytes(), "restoring allocates nothing");
                dense = before.copy();
                compare(dense, state);
            }
        }
        assertTrue(equalToDatum > 0 && refused > 0, equalToDatum + " " + refused);
        for (int i = 0; i < n; i++) state.releaseSubmergedBed(i);
        assertEquals(0, state.ownBeds());
        assertNull(state.snapshotSubmergedBeds());
        assertSame(state.z0, state.bed());
        state.restoreSubmergedBeds(null);
        assertSame(state.z0, state.bed());
    }

    private static void compare(Dense dense, ErosionState state) {
        float[] expected = dense.bed(), all = state.bed();
        for (int i = 0; i < expected.length; i++) {
            int bits = Float.floatToRawIntBits(expected[i]);
            if (bits != Float.floatToRawIntBits(state.bedAt(i)) || bits != Float.floatToRawIntBits(all[i])) fail("node " + i);
        }
        assertEquals(dense.own.stream().count(), state.ownBeds());
    }
}
