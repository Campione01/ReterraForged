package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.function.IntPredicate;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

/** Passes over the whole lattice on one and on sixteen workers against the plain loops they replaced. */
class LatticePassesParityTest {
    private static final int[] WORKERS = {1, 16};
    private static final int BAND = HydrologySolver.FROZEN_BAND;

    private static final SolveControl CONTROL = SolveControl.NONE;

    @Test
    void matchingListsTheAcceptedIndicesInOrder() {
        IntPredicate test = i -> i * 0x9E3779B9 >>> 29 == 0;
        for (int count : new int[]{0, 1, 65_535, 65_536, 200_003}) {
            int[] expected = IntStream.range(0, count).filter(test).toArray();
            for (int threads : WORKERS) {
                try (var workers = new RowParallel(threads, null, CONTROL)) {
                    assertArrayEquals(expected, LatticePasses.matching(count, workers, test));
                }
            }
        }
    }

    @Test
    void theSkeletonIsChargedAndMarkedAsNodeByNode() {
        int nodes = 70_001;
        // Whole pages stay without a drawn node.
        IntPredicate drawn = i -> (i >>> 12) % 3 != 1 && i * 0x9E3779B9 >>> 26 == 0;
        var charged = new ArrayList<Long>();
        var plain = new ChannelNetwork.Skeleton(nodes, charged::add);
        plain.initialize();
        for (int i = 0; i < nodes; i++) if (drawn.test(i)) plain.select(i);
        for (int threads : WORKERS) {
            var grants = new ArrayList<Long>();
            try (var workers = new RowParallel(threads, null, CONTROL)) {
                var skeleton = new ChannelNetwork.Skeleton(nodes, grants::add);
                skeleton.initialize();
                skeleton.select(drawn, workers);
                assertEquals(charged, grants);
                var walked = new ArrayList<Integer>();
                for (int i = skeleton.next(0); i >= 0; i = skeleton.next(i + 1)) walked.add(i);
                assertEquals(IntStream.range(0, nodes).filter(plain::active).boxed().toList(), walked);
                assertTrue(walked.size() > 500);
            }
        }
    }

    @Test
    void runoffWeightsAndTheirKeyDoNotDependOnWorkers() throws Exception {
        int width = 301, height = 77, spacing = 12, originX = -1804, originZ = 96;
        var biomes = ClimateRunoffControls.Biome.values();
        var controls = ClimateRunoffControls.build(42, "a".repeat(64), "test",
            ClimateRunoffControls.ControlBounds.enclosing(originX, originZ, spacing, width, height),
            (x, z, sample) -> sample.set((float) Math.sin(x * .003), (float) Math.cos(z * .002), 40 + 60 * (float) Math.sin((x + z) * .004),
                biomes[Math.floorMod(x / 640 + z / 320, biomes.length)]), CONTROL);
        var alone = controls.sample(originX, originZ, spacing, width, height, CONTROL);
        for (int row = 0; row < height; row++) for (int col = 0; col < width; col++) {
            assertEquals(controls.weightAt(originX + col * spacing, originZ + row * spacing), alone.weight(row * width + col));
        }
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        string(out, "raccoonman.reterraforged/fluvial/runoff-weights/v1");
        string(out, alone.receipt().profile().getSerializedName());
        for (int value : new int[]{originX, originZ, spacing, width, height}) out.writeInt(value);
        for (float weight : alone.weights()) out.writeFloat(weight);
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())), alone.receipt().weightSha256());
        for (int threads : WORKERS) {
            try (var workers = new RowParallel(threads, null, CONTROL)) {
                var shared = controls.sample(originX, originZ, spacing, width, height, CONTROL, workers);
                assertArrayEquals(alone.weights(), shared.weights());
                assertEquals(alone.receipt(), shared.receipt());
            }
        }
    }

    private static void string(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    /** Patches of every kind with their frozen bands drawn at random: the census only reads them. */
    private static HydrologyInput partition(int width, int height, Random random) {
        int n = width * height;
        byte[] kind = new byte[n], owned = new byte[n];
        float[] ones = new float[n];
        java.util.Arrays.fill(ones, 1);
        byte[] patch = new byte[64];
        for (int i = 0; i < patch.length; i++) {
            patch[i] = new byte[]{HydrologyInput.LAND, HydrologyInput.LAND, HydrologyInput.LAND, HydrologyInput.OCEAN, HydrologyInput.FOREIGN_LAND,
                HydrologyInput.UNOWNED_LAND}[random.nextInt(6)];
        }
        for (int i = 0; i < n; i++) {
            kind[i] = random.nextInt(40) == 0 ? HydrologyInput.FOREIGN_LAND : patch[(i % width / 7 + i / width / 5 * 11) % patch.length];
            owned[i] = (byte) (kind[i] == HydrologyInput.LAND && random.nextInt(5) != 0 ? 1 : 0);
        }
        return new HydrologyInput(0, 0, 16, width, height, 63, new float[n], kind, owned, ones, ones, ErosionParameters.builder().build(),
            new ChannelNetwork.Parameters(), new ReadParameters(), CONTROL, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
    }

    @Test
    void thePartitionCensusCountsWhatThePlainLoopsCount() {
        var random = new Random(7);
        for (int round = 0; round < 12; round++) {
            var in = partition(5 + random.nextInt(90), 4 + random.nextInt(60), random);
            int n = in.nodeKind.length;
            // The solve may have turned land into OUTSIDE after the input was made.
            byte[] kind = in.nodeKind.clone();
            boolean[] foreignFrozen = new boolean[n], edgeFrozen = round % 3 == 0 ? null : new boolean[n];
            for (int i = 0; i < n; i++) {
                if (kind[i] == HydrologyInput.LAND && random.nextInt(9) == 0) kind[i] = HydrologyInput.OUTSIDE;
                foreignFrozen[i] = kind[i] == HydrologyInput.LAND && random.nextInt(6) == 0;
                if (edgeFrozen != null) edgeFrozen[i] = kind[i] == HydrologyInput.LAND && random.nextInt(6) == 0;
            }
            byte[] drainage = new byte[n];
            List<Integer> expected = plain(in, kind, foreignFrozen, edgeFrozen, drainage);
            int across = plainAcrossWater(new Lattice(in.width, in.height, in.spacing), kind, foreignFrozen);
            for (int threads : WORKERS) {
                try (var workers = new RowParallel(threads, null, CONTROL)) {
                    var census = new PartitionCensus(in, kind, bits(foreignFrozen), bits(edgeFrozen), BAND, workers);
                    for (int i = 0; i < n; i++) assertEquals(drainage[i], census.outlets(i));
                    assertEquals(expected, List.of(census.foreign, census.excluded, census.frozenOwned, census.edgeLand, census.frozenEdgeOwned,
                        census.frozenBothOwned, census.unownedLand));
                    assertEquals(across, PartitionCensus.foreignReachOutside(new Lattice(in.width, in.height, in.spacing), kind, bits(foreignFrozen), BAND, workers));
                }
            }
        }
    }

    @Test
    void theBitsOfAnOutletReachItsWholeTree() {
        var random = new Random(11);
        for (int[] size : new int[][]{{31, 17}, {410, 390}}) {
            var in = partition(size[0], size[1], random);
            int n = in.nodeKind.length;
            byte[] land = new byte[n];
            for (int i = 0; i < n; i++) land[i] = (byte) (in.nodeKind[i] == HydrologyInput.LAND ? 1 : 0);
            var lattice = new Lattice(in.width, in.height, in.spacing);
            var state = new ErosionState(lattice, in.baseElevation, land, in.erodibility, in.rain, in.seaLevel);
            // Trees with long rivers over a random order of the nodes. A few nodes stay outside the routing.
            var routing = new FlowRouting(lattice);
            java.util.Arrays.fill(routing.receiver, -1);
            var order = new ArrayList<>(IntStream.range(0, n).boxed().toList());
            java.util.Collections.shuffle(order, random);
            for (int q = 0; q < n - 5; q++) {
                routing.stack[q] = order.get(q);
                if (q > 0 && random.nextInt(300) != 0) routing.receiver[routing.stack[q]] = routing.stack[Math.max(0, q - 1 - random.nextInt(4))];
            }
            routing.stackSize = n - 5;
            boolean[] frozen = new boolean[n], edgeFrozen = new boolean[n];
            byte[] drainage = new byte[n];
            plain(in, in.nodeKind, frozen, edgeFrozen, drainage);
            int foreign = 0, edge = 0, both = 0, unowned = 0;
            for (int q = 0; q < routing.stackSize; q++) {
                int i = routing.stack[q];
                if (routing.receiver[i] >= 0) drainage[i] = drainage[routing.receiver[i]];
                if (!state.active(i) || in.owned[i] == 0) continue;
                if ((drainage[i] & 1) != 0) foreign++;
                if ((drainage[i] & 2) != 0) edge++;
                if ((drainage[i] & 3) == 3) both++;
                if ((drainage[i] & 4) != 0) unowned++;
            }
            var expected = new PartitionCensus.Active(foreign, edge, both, unowned);
            for (int threads : WORKERS) {
                try (var workers = new RowParallel(threads, null, CONTROL)) {
                    var census = new PartitionCensus(in, in.nodeKind, bits(frozen), bits(edgeFrozen), BAND, workers);
                    assertEquals(expected, census.passUpstream(state, routing, in.owned, workers));
                    for (int i = 0; i < n; i++) assertEquals(drainage[i], census.outlets(i));
                }
            }
            if (n > 1 << 17) assertTrue(foreign > 0 && edge > 0 && unowned > 0);
        }
    }

    private static BitSet bits(boolean[] marks) {
        if (marks == null) return null;
        var bits = new BitSet();
        for (int i = 0; i < marks.length; i++) bits.set(i, marks[i]);
        return bits;
    }

    private static List<Integer> plain(HydrologyInput in, byte[] kind, boolean[] foreignFrozen, boolean[] edgeFrozen, byte[] drainage) {
        int foreign = 0, excluded = 0, frozenOwned = 0, edgeLand = 0, frozenEdgeOwned = 0, frozenBothOwned = 0, unownedLand = 0;
        for (int i = 0; i < kind.length; i++) {
            boolean border = i < in.width || i >= kind.length - in.width || i % in.width == 0 || i % in.width == in.width - 1;
            if (kind[i] == HydrologyInput.FOREIGN_LAND || foreignFrozen[i]) drainage[i] |= 1;
            if (edgeFrozen != null && (edgeFrozen[i] || border)) drainage[i] |= 2;
            if (kind[i] == HydrologyInput.UNOWNED_LAND) {
                drainage[i] |= 4;
                unownedLand++;
            }
            if (kind[i] == HydrologyInput.FOREIGN_LAND && nearLand(kind, in.width, in.height, i)) foreign++;
            if (edgeFrozen != null && border && kind[i] == HydrologyInput.LAND) edgeLand++;
            if (in.nodeKind[i] == HydrologyInput.LAND && in.owned[i] != 0) {
                if (kind[i] == HydrologyInput.OUTSIDE) excluded++;
                if (foreignFrozen[i]) frozenOwned++;
                if (edgeFrozen != null && edgeFrozen[i]) {
                    frozenEdgeOwned++;
                    if (foreignFrozen[i]) frozenBothOwned++;
                }
            }
        }
        return List.of(foreign, excluded, frozenOwned, edgeLand, frozenEdgeOwned, frozenBothOwned, unownedLand);
    }

    private static boolean nearLand(byte[] kind, int w, int h, int i) {
        int x = i % w, z = i / w;
        for (int zz = Math.max(0, z - BAND); zz <= Math.min(h - 1, z + BAND); zz++) {
            for (int xx = Math.max(0, x - BAND); xx <= Math.min(w - 1, x + BAND); xx++) {
                if (kind[zz * w + xx] == HydrologyInput.LAND) return true;
            }
        }
        return false;
    }

    private static int plainAcrossWater(Lattice lat, byte[] kind, boolean[] band) {
        boolean[] square = new boolean[lat.size];
        for (int i = 0; i < lat.size; i++) {
            if (kind[i] != HydrologyInput.FOREIGN_LAND) continue;
            int x = i % lat.width, z = i / lat.width;
            for (int dz = -BAND; dz <= BAND; dz++) for (int dx = -BAND; dx <= BAND; dx++) {
                int xx = x + dx, zz = z + dz;
                if (xx < 0 || zz < 0 || xx >= lat.width || zz >= lat.height) continue;
                if (kind[zz * lat.width + xx] == HydrologyInput.LAND) square[zz * lat.width + xx] = true;
            }
        }
        int count = 0;
        for (int i = 0; i < lat.size; i++) if (square[i] && !band[i]) count++;
        return count;
    }
}
