package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

/** An expanded-only entry must not return through the dry valley-side floor cap. */
public final class D223ReaderSideCases {
    private static final int SAMPLE_X = 32;
    private static final int SAMPLE_Z = 20;
    private static final double HISTORICAL_FLOOR = 20.0 + 2.0 / 3.0;
    private static final double BOUNDARY_FLOOR = 9.0 + (HISTORICAL_FLOOR - 9.0) * 5.0 / 6.0;

    public static void main(String[] args) {
        if (args.length != 1 || (!args[0].equals("legacy") && !args[0].equals("fixed"))) {
            throw new IllegalArgumentException("expected legacy or fixed");
        }
        boolean legacy = args[0].equals("legacy");
        Sample historical = sample(25, false);
        Sample expanded = sample(25, true);
        Sample boundary = sample(26, false);
        Sample expandedBoundary = sample(26, true);
        check(historical.candidates == 1 && expanded.candidates == 2 && boundary.candidates == 2
            && expandedBoundary.candidates == 2, "historical and expanded cell membership");
        checkFloor(historical.block, HISTORICAL_FLOOR);
        checkFloor(expanded.block, legacy ? 19.0 : HISTORICAL_FLOOR);
        checkFloor(boundary.block, BOUNDARY_FLOOR);
        checkFloor(expandedBoundary.block, BOUNDARY_FLOOR);
        System.out.printf(Locale.ROOT, "D223 N3 %s | floorCap %.10f / %.10f | inclusive boundary %.10f / %.10f%n",
            legacy ? "RED" : "GREEN", historical.block.floor, expanded.block.floor, boundary.block.floor,
            expandedBoundary.block.floor);
    }

    private static Sample sample(int leftX, boolean expanded) {
        // The wider-than-bank bench makes the other stream reach floorCap despite missing the normal side cap.
        var read = new ReadParameters().set("sideReach", "1").set("waterSearch", "1").set("sideApron", "0")
            .set("sideBenchFrom", "0").set("sideBenchWidths", "4").set("lakeStrip", "8");
        var header = new StoredForm.Header(0, 0, 1, 128, 128, 0, read);
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        float[] x = {35, 35, leftX, leftX};
        float[] z = {0, 60, 0, 60};
        float[] width = {4, 4, 2, 2};
        int cells = 4;
        int cell = ChannelVectors.INDEX_CELL;
        int[] offsets = new int[cells * cells + 1];
        var ids = new ArrayList<Integer>();
        for (int i = 0; i < cells * cells; i++) {
            offsets[i] = ids.size();
            int cx = i % cells;
            int cz = i / cells;
            for (int q = 0; q < x.length; q += 2) {
                double w = Math.max(width[q], width[q + 1]);
                double oldReach = Math.max(0.5 * w, read.minHalfWidth)
                    + Math.max(read.bankBlendWidths * w, read.minBankBlocks) + read.waterSearch + 1.0;
                double r = expanded ? ChannelVectors.reach(read, w) : oldReach;
                if (cx >= Math.floor((x[q] - r) / cell) && cx <= Math.floor((x[q] + r) / cell)
                    && cz >= Math.floor((z[q] - r) / cell) && cz <= Math.floor((z[q + 1] + r) / cell)) {
                    ids.add(q);
                }
            }
        }
        offsets[cells * cells] = ids.size();
        var vectors = ChannelVectors.of(new int[]{0, 2, 4}, x, z, new float[]{20, 20, 8, 8},
            new float[]{2, 2, 2, 2}, width, new int[]{1, 1}, new int[]{-1, -1},
            new byte[]{ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN}, new float[0], new int[0], 0, 0,
            cells, cells, offsets, ids.stream().mapToInt(Integer::intValue).toArray());
        var block = new BlockSample();
        new FluvialReader(header, (tx, tz) -> tile, vectors).sample(SAMPLE_X, SAMPLE_Z, 10, block);
        int c = (SAMPLE_Z / cell) * cells + SAMPLE_X / cell;
        return new Sample(offsets[c + 1] - offsets[c], block);
    }

    private static void checkFloor(BlockSample block, double expected) {
        check(block.owned && block.landform == BlockSample.BANK && Double.isNaN(block.water)
            && Math.abs(block.floor - expected) < 1e-8 && Math.abs(block.height - expected) < 1e-8,
            "dry bank floor " + block.floor + ", height " + block.height + ", expected " + expected);
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private record Sample(int candidates, BlockSample block) {}
}
