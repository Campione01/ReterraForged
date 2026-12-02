package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** D204 reader witnesses for the D26 support and channel-index fast paths. */
public final class D204Fixtures {
    private static final int SPACING = 8;
    private static final int EDGE = StoredForm.EDGE;
    private static final int TILE = StoredForm.TILE;
    private static final int AREA = EDGE * EDGE;
    private static final double BASE = 145.0;
    private static final int UPSTREAM_X = 376;
    private static final int DOWNSTREAM_X = 424;
    private static final int SAMPLE_X = 400;
    private static final float CHANNEL_WIDTH = 12.0f;
    private static final float CHANNEL_DEPTH = 2.0f;
    private static final float NO_SHOULDER = Float.NaN;
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        beltOnly();
        beltFootprint();
        floorMask();
        gorgeCell();
        positiveRock();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void beltOnly() {
        short[] dz = new short[AREA];
        short[] belt = new short[AREA];
        dz[node(10, 10)] = 32;
        belt[node(9, 9)] = 1152;
        var reader = reader(new ReadParameters(), tile(dz, null, null, null, belt));
        var sample = new BlockSample();
        reader.sample(84, 84, BASE, sample);
        // At (10.5, 10.5), the four weights on either axis are [1, 23, 23, 1] / 48.
        // The leading corner contributes 36/2304 blocks and dz adds 529/2304 blocks.
        check("D204 belt-only tile reads the leading support corner",
            dry(sample, BASE + 565.0 / 2304.0), sample);
    }

    private static void beltFootprint() {
        short[] dz = new short[AREA];
        short[] belt = new short[AREA];
        short[] zFinal = new short[AREA];
        byte[] flags2 = new byte[AREA];
        int fourthColumn = node(12, 10);
        int fourthRow = node(26, 28);
        int fourthCorner = node(44, 44);
        belt[fourthColumn] = 96;
        belt[fourthRow] = 128;
        belt[fourthCorner] = 1152;
        flags2[fourthColumn] = flags2[fourthRow] = flags2[fourthCorner] = (byte) StoredForm.ENTRENCHED;
        dz[node(14, 10)] = 96;
        var reader = reader(new ReadParameters(), tile(dz, zFinal, null, flags2, belt));
        var sample = new BlockSample();
        reader.sample(84, 84, BASE, sample);
        check("D204 belt reads the fourth support column", dry(sample, BASE + 69.0 / 2304.0), sample);
        reader.sample(212, 212, BASE, sample);
        check("D204 belt reads the fourth support row", dry(sample, BASE + 92.0 / 2304.0), sample);
        reader.sample(340, 340, BASE, sample);
        check("D204 belt reads the last support corner", dry(sample, BASE + 36.0 / 2304.0), sample);
        reader.sample(116, 84, BASE, sample);
        check("D204 a belt elsewhere in the tile leaves the local correction intact",
            dry(sample, BASE + 1587.0 / 2304.0), sample);
    }

    private static void floorMask() {
        short[] zFinal = new short[AREA];
        Arrays.fill(zFinal, (short) (125.0 / StoredForm.Z_QUANTUM));
        short[] belt = new short[AREA];
        byte[] flags2 = new byte[AREA];
        flags2[node(9, 10)] = StoredForm.DEPOSIT;
        flags2[node(10, 9)] = StoredForm.DEPOSIT | 2;
        flags2[node(12, 10)] = (byte) (StoredForm.ENTRENCHED | 2);
        belt[node(12, 10)] = 96;
        var reader = reader(new ReadParameters(), tile(new short[AREA], zFinal, null, flags2, belt));
        var sample = new BlockSample();
        // Each marked node has weight 23/2304. All lie outside the bilinear terrace corners.
        double hgt = BASE + 69.0 / 2304.0;
        double perNode = 23.0 / 2304.0 * 1.5 * 0.65 * (125.0 - hgt);
        reader.sample(84, 84, BASE, sample);
        check("D204 deposit and terrace share the floor without double counting",
            dry(sample, hgt + 3.0 * perNode) && sample.terraceLevel == 0, sample);
        reader.sampleWithoutTerraces(84, 84, BASE, sample);
        check("D204 terrace-free floor keeps deposit weighting", dry(sample, hgt + 2.0 * perNode), sample);
        reader.sampleBare(84, 84, BASE, sample);
        check("D204 bare floor keeps terrace weighting", dry(sample, hgt + 2.0 * perNode), sample);
    }

    private static void gorgeCell() {
        ReadParameters rp = new ReadParameters().set("cliffSlope", "1").set("talusSlope", "1");
        Reach ordinary = new Reach(482, 97.0f, NO_SHOULDER);
        Reach gorge = new Reach(500, 98.0f, 122.5f);
        var reader = reader(rp, tile(new short[AREA], null, null, null, null), ordinary, gorge);
        var sample = new BlockSample();
        // The dry column is 19 blocks from the wetted edge. The ordinary side can reach 26/1.5,
        // while the gorge cap is 16 + 9 = 25. After the 3-block strip, the gorge rises one block per block.
        reader.sample(SAMPLE_X, 525, 125.0, sample);
        check("D204 mixed cell applies the gorge wall inside its cap",
            dry(sample, 116.5) && close(sample.sideCut, 8.5) && sample.entrenched == 1, sample);
        reader.sample(SAMPLE_X, 531, 125.0, sample);
        check("D204 gorge side stops at its cap",
            dry(sample, 125.0) && sample.sideCut == 0.0 && sample.entrenched == -1, sample);

        reader.sample(SAMPLE_X, gorge.z(), BASE, sample);
        check("D204 mixed cell marks the wet gorge winner",
            wet(sample, 1, 98.0, 96.0) && sample.entrenched == 1, sample);
        // On the ordinary centreline the losing gorge can still compute a dry-side cut, 12 blocks from its wetted edge.
        reader.sample(SAMPLE_X, ordinary.z(), BASE, sample);
        check("D204 wet ordinary winner clears the losing gorge side marker",
            wet(sample, 0, 97.0, 95.0) && sample.entrenched == -1, sample);
    }

    private static void positiveRock() {
        ReadParameters rp = new ReadParameters().set("cliffBands", "1").set("layerThickness", "40").set("sideClimb", "0");
        byte[] rock = new byte[AREA];
        Arrays.fill(rock, (byte) 64);
        var reader = reader(rp, tile(new short[AREA], null, rock, null, null), new Reach(500, 98.0f, NO_SHOULDER));
        var sample = new BlockSample();
        reader.sample(SAMPLE_X, 510, BASE, sample);
        // D203's height oracle: the positive 64/255 share is below the layer-2 draw (0.459067...).
        // The soft profile at far=4 is 100.5 + 0.7. Fade is 1 - 4/16, giving height 112.15.
        check("D204 ordinary bands use positive raster hardness",
            dry(sample, 112.15) && sample.entrenched == -1, sample);
    }

    private static int node(int x, int z) {
        return (z + StoredForm.APRON_LO) * EDGE + x + StoredForm.APRON_LO;
    }

    private static StoredForm.Tile tile(short[] dz, short[] zFinal, byte[] rock, byte[] flags2, short[] belt) {
        byte[] flags = new byte[AREA];
        for (int z = 0; z < TILE; z++) {
            int row = node(0, z);
            Arrays.fill(flags, row, row + TILE, (byte) StoredForm.OWNED);
        }
        return new StoredForm.Tile(0, 0, dz, zFinal, flags, null, rock, null, flags2, null, belt);
    }

    private static FluvialReader reader(ReadParameters rp, StoredForm.Tile tile, Reach... reaches) {
        var header = new StoredForm.Header(0.0, 0.0, SPACING, TILE, TILE, 40.0, rp);
        var form = new StoredForm(header, new StoredForm.Tile[] {tile}, vectors(rp, reaches));
        return new FluvialReader(header, form.source(), form.vectors);
    }

    private record Reach(int z, float water, float shoulder) {}

    private static ChannelVectors vectors(ReadParameters rp, Reach[] reaches) {
        int count = reaches.length;
        int vertices = count * 2;
        int[] start = new int[count + 1];
        float[] x = new float[vertices], z = new float[vertices], water = new float[vertices];
        float[] width = new float[vertices], depth = new float[vertices], shoulder = new float[vertices];
        int[] order = new int[count], receiving = new int[count];
        byte[] end = new byte[count];
        Arrays.fill(width, CHANNEL_WIDTH);
        Arrays.fill(depth, CHANNEL_DEPTH);
        Arrays.fill(order, 1);
        Arrays.fill(receiving, -1);
        Arrays.fill(end, ChannelVectors.END_OCEAN);
        boolean anyGorge = false;
        for (int s = 0; s < count; s++) {
            int q = 2 * s;
            Reach reach = reaches[s];
            start[s] = q;
            x[q] = UPSTREAM_X;
            x[q + 1] = DOWNSTREAM_X;
            z[q] = z[q + 1] = reach.z();
            water[q] = water[q + 1] = reach.water();
            shoulder[q] = shoulder[q + 1] = reach.shoulder();
            anyGorge |= Float.isFinite(reach.shoulder());
        }
        start[count] = vertices;
        int cellSize = ChannelVectors.INDEX_CELL;
        int cells = TILE * SPACING / cellSize;
        int[] cellStart = new int[cells * cells + 1];
        int[] cellSegment = new int[cells * cells * count];
        double radius = ChannelVectors.reach(rp, CHANNEL_WIDTH);
        int minX = (int) Math.floor((UPSTREAM_X - radius) / cellSize);
        int maxX = (int) Math.floor((DOWNSTREAM_X + radius) / cellSize);
        int used = 0;
        for (int cz = 0; cz < cells; cz++) {
            for (int cx = 0; cx < cells; cx++) {
                cellStart[cz * cells + cx] = used;
                if (cx < minX || cx > maxX) continue;
                for (int s = 0; s < count; s++) {
                    int minZ = (int) Math.floor((reaches[s].z() - radius) / cellSize);
                    int maxZ = (int) Math.floor((reaches[s].z() + radius) / cellSize);
                    if (cz >= minZ && cz <= maxZ) cellSegment[used++] = start[s];
                }
            }
        }
        cellStart[cells * cells] = used;
        return new ChannelVectors(start, x, z, water, depth, width, order, receiving, end, null, null, null,
            new float[0], new int[0], 0.0, 0.0, cells, cells, cellStart, Arrays.copyOf(cellSegment, used),
            anyGorge ? shoulder : null);
    }

    private static boolean dry(BlockSample s, double height) {
        return s.owned && !s.absolute && Double.isNaN(s.water) && close(s.height, height);
    }

    private static boolean wet(BlockSample s, int stream, double level, double bed) {
        return s.owned && s.absolute && s.landform == BlockSample.CHANNEL && s.stream == stream
            && close(s.water, level) && close(s.bed, bed) && close(s.height, bed) && close(s.channelWidth, CHANNEL_WIDTH)
            && s.sideCut == 0.0 && !s.cliffBand;
    }

    private static boolean close(double actual, double expected) {
        return Math.abs(actual - expected) < 1.0e-6;
    }

    private static void check(String name, boolean ok, BlockSample s) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + "  [height=" + s.height + ", water=" + s.water
            + ", bed=" + s.bed + ", sideCut=" + s.sideCut + ", stream=" + s.stream + ", entrenched=" + s.entrenched + "]");
        if (ok) passed++;
        else failed++;
    }
}
