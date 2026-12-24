package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Reads a drawn landmass with the header that the release 0.0.9 gave to every landmass it stored. The values were measured with the
 * classes of that release. When one of them changes, worlds of the release look different where players have already been: put the
 * new rule behind a parameter of {@link ReadParameters} that their headers do not have, as it is done for heldBetweenRivers.
 */
class ReleasedReadingTest {
    private static final int NODES = 128, SPACING = 8, SEA = 63;
    /** Written by the release beside the defaults of the other parameters. */
    private static final String[] OPTIONS = {"bendAsymmetry", "1", "lakeStrip", "2", "sameLakeInletBed", "1", "localBankFreeboard", "1",
        "c4Hydraulics", "1", "confinedTerrainWrites", "1", "cliffBands", "1"};

    /** A part of the landmass in blocks, and how many blocks of each form of {@link BlockSample} the release reads there. */
    private record Part(String name, int x, int z, int sizeX, int sizeZ, String released) {}

    private static final Part[] PARTS = {
        new Part("a fall beside another river", 40, 60, 540, 100,
            "[39626,0,0,0,9320,5054,0,0,0,0,0,0,0,0] aad0a118c8b0a2627f4bf553"),
        new Part("the bends of a wide river", 620, 20, 380, 240,
            "[62406,0,0,0,17497,11297,0,0,0,0,0,0,0,0] 4f4d05e4f6477012e742b61e"),
        new Part("a tributary that falls into its river", 40, 180, 520, 150,
            "[62654,0,0,0,9297,6049,0,0,0,0,0,0,0,0] d274c997f0743bb55422f926"),
        new Part("a river above the land", 40, 340, 520, 80,
            "[31678,0,0,0,6030,3892,0,0,0,0,0,0,0,0] 88926784b4a94681492386f6"),
        new Part("a lake between rivers", 600, 300, 400, 260,
            "[83303,0,0,0,7761,4085,8851,0,0,0,0,0,0,0] 23ae42540b1745207803543a"),
        new Part("a gorge", 40, 440, 520, 100,
            "[34227,0,0,0,11388,6385,0,0,0,0,0,0,0,0] 66b37fb6c5cecbc91be93878"),
        new Part("terraces", 40, 580, 520, 180,
            "[9913,0,4257,0,9471,6362,0,0,0,0,0,0,0,63597] 4be53b863fe96aa958147312"),
        new Part("hard rock", 600, 600, 400, 160,
            "[55136,0,0,0,5555,3309,0,0,0,0,0,0,0,0] 31c8a9c562495dce96dd46fe"),
        new Part("deposits", 40, 800, 520, 100,
            "[2607,0,0,0,6247,4376,0,0,38770,0,0,0,0,0] ed0d0ec5b511a7ec7842f353"),
        new Part("a mouth", 600, 800, 400, 200,
            "[33111,0,0,0,3600,3509,0,39780,0,0,0,0,0,0] 2cb5062eff1aeb4790db3e38")};

    /** x, z, level and width of the corners of each river; the last one is the outlet of the lake. */
    private static final double[][] RIVERS = {
        {60, 100, 130, 8, 300, 100, 126, 8, 306, 100, 94, 8, 560, 100, 92, 8},
        {60, 116, 140, 4, 560, 116, 138, 4},
        {640, 60, 122, 20, 700, 60, 121, 20, 740, 100, 120, 21, 740, 150, 119, 21, 780, 190, 118, 22, 830, 190, 117, 22, 870, 150, 113, 22,
            870, 100, 112, 23, 910, 60, 111, 24, 980, 60, 110, 24},
        {60, 300, 104, 10, 280, 300, 101, 11, 540, 300, 98, 12},
        {180, 190, 131, 4, 240, 250, 124, 5, 244, 254, 109, 5, 280, 300, 101, 5},
        {60, 380, 106, 7, 540, 380, 103, 9},
        {620, 330, 118, 6, 700, 400, 112, 7, 730, 430, 108, 7},
        {840, 320, 110, 9, 840, 480, 96, 9, 980, 520, 94, 10},
        {60, 490, 120, 14, 540, 490, 118, 14},
        {60, 670, 100, 12, 540, 670, 97, 13},
        {620, 680, 112, 9, 800, 680, 110, 9, 806, 680, 101, 9, 980, 680, 99, 10},
        {60, 850, 99, 8, 540, 850, 96, 9},
        {620, 900, 72, 12, 860, 900, 63, 16},
        {760, 480, 108, 6, 760, 548, 101, 6}};
    private static final int TRIBUTARY = 4, RECEIVER = 3, INLET = 6, GORGE = 8;

    @Test
    void whatTheReleaseStoredIsReadAsItDid() throws Exception {
        var released = new ArrayList<String>();
        var read = new ArrayList<String>();
        try (var reader = new FluvialReader(landmass())) {
            for (var part : PARTS) {
                released.add(part.name() + " " + part.released());
                read.add(part.name() + " " + read(reader, part));
            }
        }
        assertEquals(String.join("\n", released), String.join("\n", read));
    }

    private static String read(FluvialReader reader, Part part) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        var row = ByteBuffer.allocate(12 * Double.BYTES);
        var out = new BlockSample();
        int[] forms = new int[BlockSample.TERRACE + 1];
        for (int z = part.z(); z < part.z() + part.sizeZ(); z++) for (int x = part.x(); x < part.x() + part.sizeX(); x++) {
            double ground = ground(x, z);
            reader.sample(x, z, ground, out);
            forms[out.landform]++;
            row.clear().put((byte) ((out.owned ? 1 : 0) | (out.absolute ? 2 : 0) | (out.cliffBand ? 4 : 0))).put(out.landform).put(out.terraceLevel);
            for (int number : new int[] {out.stream, out.lake, out.entrenched}) row.putInt(number);
            for (double number : new double[] {out.height, out.water, out.bed, out.channelWidth, out.floor, out.distanceToWater, out.sideCut,
                out.alluvium}) row.putDouble(number);
            digest.update(row.flip());
            reader.sampleBare(x, z, ground, out);
            digest.update(row.clear().putDouble(out.height).flip());
        }
        return Arrays.toString(forms).replace(" ", "") + " " + HexFormat.of().formatHex(digest.digest(), 0, 12);
    }

    /** High ground beside the fall, the gorge and the rock, low ground under the raised river, hills elsewhere, and a sea floor. */
    private static double ground(int x, int z) {
        double waves = 1.5 * StrictMath.sin(x / 3.0 + z / 5.0);
        if (z < 170 && x < 600) return 146 + waves;
        if (z >= 340 && z < 420 && x < 580) return 94 + 4 * waves;
        if (z >= 430 && z < 580 && x < 580) return 165 + waves;
        if (x >= 600 && z >= 580 && z < 780) return 150 + 4 * waves;
        if (x >= 600 && z >= 780) return Math.max(40, 86 - 0.12 * (x - 600)) + waves;
        return (x >= 600 && z < 270 ? 124 : 110) + 22 * StrictMath.sin(x / 47.0) * StrictMath.cos(z / 31.0) + waves;
    }

    private static StoredForm landmass() {
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, SPACING, NODES, NODES, SEA, new ReadParameters());
        for (int i = 0; i < OPTIONS.length; i += 2) header.read.set(OPTIONS[i], OPTIONS[i + 1]);
        int size = NODES * NODES, lakeNodes = 0;
        float[] correction = new float[size], top = new float[size], laid = new float[size];
        byte[] flags = new byte[size], flags2 = new byte[size], rock = new byte[size], alluvium = new byte[size];
        short[] lake = new short[size];
        for (int n = 0; n < size; n++) {
            int x = n % NODES * SPACING, z = n / NODES * SPACING;
            correction[n] = (float) (2 * StrictMath.cos(x / 60.0) * StrictMath.sin(z / 40.0));
            top[n] = (float) ground(x, z) + correction[n];
            flags[n] = StoredForm.OWNED;
            // Strips without support cross every river.
            if (n % NODES % 40 < 36) flags2[n] = StoredForm.WRITE_SUPPORT;
            if (x >= 600 && z >= 580 && z < 780) rock[n] = (byte) (x < 800 ? 255 : 110);
            if (x >= 700 && x <= 800 && z >= 420 && z <= 500) {
                flags[n] |= StoredForm.LAKE;
                lake[n] = 1;
                top[n] = 99;
                lakeNodes++;
            }
            if (x < 580 && z >= 580 && z < 780) {
                boolean low = Math.abs(z - 670) < 40;
                if (low || Math.abs(z - 670) < 80) {
                    flags[n] |= StoredForm.FLOODPLAIN;
                    flags2[n] |= low ? 1 : 2;
                    top[n] = (low ? 106 : 114) - x / 170f;
                }
            }
            if (x < 580 && z >= 800 && z < 900) {
                flags2[n] |= StoredForm.DEPOSIT | (x < 300 ? StoredForm.RAISED : StoredForm.CORRIDOR);
                alluvium[n] = 40;
                laid[n] = 2.5f;
            }
            if (x >= 600 && z >= 780 && top[n] < SEA) flags[n] |= StoredForm.OCEAN;
        }
        var none = ChannelVectors.of(new int[1], new float[0], new float[0], new float[0], new float[0], new float[0], new int[0], new int[0],
            new byte[0], new float[] {108}, new int[] {lakeNodes}, 0, 0, 1, 1, new int[2], new int[0]);
        var form = new StoredForm(header, StoredForm.buildTiles(header, correction, top, flags, lake, rock, alluvium, flags2,
            SparseColumns.of(0, laid)), none);
        var drawn = new GateFixtures.Drawn[RIVERS.length];
        for (int r = 0; r < drawn.length; r++) {
            double[] at = RIVERS[r];
            drawn[r] = new GateFixtures.Drawn().at(at[0], at[1], at[2], at[3]);
            for (int i = 4; i < at.length; i += 4) drawn[r].to(at[i], at[i + 1], at[i + 2], at[i + 3], 5);
        }
        var v = GateFixtures.drawnVectors(form, drawn);
        v.receiving[TRIBUTARY] = RECEIVER;
        v.end[TRIBUTARY] = ChannelVectors.END_JOIN;
        v.end[INLET] = ChannelVectors.END_LAKE;
        float[] shoulder = new float[v.x.length];
        Arrays.fill(shoulder, Float.NaN);
        Arrays.fill(shoulder, v.start[GORGE] + 20, v.start[GORGE] + 70, 150);
        return new StoredForm(header, form.tiles, new ChannelVectors(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, v.receiving, v.end,
            null, null, null, v.lakeLevel, v.lakeNodes, 0, 0, v.cellsX, v.cellsZ, v.cellStart, v.cellSegment, shoulder));
    }
}
