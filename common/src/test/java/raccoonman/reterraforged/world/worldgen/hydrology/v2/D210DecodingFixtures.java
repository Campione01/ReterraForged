package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class D210DecodingFixtures {
    private static final int RASTER = StoredForm.EDGE * StoredForm.EDGE;
    private static int failures;

    public static void main(String[] args) throws ReflectiveOperationException {
        if (args.length > 1) throw new IllegalArgumentException("expected R7, R8 or R9");
        switch (args.length == 0 ? "all" : args[0]) {
            case "R7" -> terraces();
            case "R8" -> lakeStrip();
            case "R9" -> reconstruction();
            case "all" -> {
                terraces();
                lakeStrip();
                reconstruction();
            }
            default -> throw new IllegalArgumentException("expected R7, R8 or R9");
        }
        if (failures != 0) throw new AssertionError(failures + " D210 decoding checks failed");
    }

    private static void terraces() throws ReflectiveOperationException {
        var form = terraceForm(false, false);
        var base = new TerraceDrainage.BlockBase(0, 0, (x, z) -> {
            if (x < 0 || z < 0 || x >= 64 || z >= 64) return Float.NaN;
            if (z == 42 && x >= 22 && x <= 52) return x == 52 ? -1 : 10;
            return 30;
        });
        var certified = TerraceDrainage.certify(form, base, SolveControl.NONE);
        var guard = certified.header.terraceDrainage;
        if (guard == null) throw new AssertionError("fixture must produce sparse limits");
        var plain = reader(form);
        var limited = reader(certified);
        var unchecked = reader(TerraceDrainage.certify(form, null, SolveControl.NONE));
        int zeroColumns = 0;
        double oldCrest = Double.NEGATIVE_INFINITY;
        double certifiedCrest = Double.NEGATIVE_INFINITY;
        double uncheckedCrest = Double.NEGATIVE_INFINITY;
        double largestZeroLift = 0;
        for (int x = 22; x < 52; x++) {
            double old = withoutTerraces(plain, x, 42, 10).height;
            double checked = sample(limited, x, 42, 10).height;
            oldCrest = Math.max(oldCrest, old);
            certifiedCrest = Math.max(certifiedCrest, checked);
            uncheckedCrest = Math.max(uncheckedCrest, sample(unchecked, x, 42, 10).height);
            if (guard.strength(x, 42) == 0) {
                zeroColumns++;
                largestZeroLift = Math.max(largestZeroLift, checked - old);
            }
        }
        check(zeroColumns > 0 && oldCrest == 10 && certifiedCrest == oldCrest && largestZeroLift == 0
                && sample(limited, 52, 42, -1).water == 0,
            "R7 certified terrace-only lift", "crest " + oldCrest + " -> " + certifiedCrest
                + ", zero-strength columns " + zeroColumns + ", largest lift " + largestZeroLift);
        check(uncheckedCrest == oldCrest && sample(unchecked, 33, 42, 10).terraceLevel == 1,
            "R7 unchecked terrace-only lift", "crest " + oldCrest + " -> " + uncheckedCrest);

        // A decoded fractional limit exercises the interpolation even when all corridor limits are zero.
        var constructor = TerraceDrainage.class.getDeclaredConstructor(long[].class, byte[].class);
        constructor.setAccessible(true);
        var partial = constructor.newInstance(new long[]{DrainageJoins.key(33, 42)}, new byte[]{(byte) 128});
        var h = form.header;
        var header = new StoredForm.Header(h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, h.read, partial);
        double before = withoutTerraces(plain, 33, 42, 10).height;
        double proposal = sample(plain, 33, 42, 10).height;
        BlockSample blended = sample(reader(new StoredForm(header, form.tiles, form.vectors)), 33, 42, 10);
        double expected = before + 128.0 / 255.0 * (proposal - before);
        check(proposal > before && Math.abs(blended.height - expected) <= 1e-12
                && blended.correction == blended.height - 10,
            "R7 fractional terrace-only lift", "height " + blended.height + ", expected " + expected);

        var mixed = terraceForm(true, false);
        var mixedReader = reader(TerraceDrainage.certify(mixed, null, SolveControl.NONE));
        BlockSample otherFloors = withoutTerraces(reader(mixed), 33, 42, 10);
        BlockSample kept = sample(mixedReader, 33, 42, 10);
        check(otherFloors.height > 10 && kept.height == otherFloors.height && kept.terraceLevel == 1,
            "R7 ordinary floor support survives", "floodplain, filled and deposit height " + kept.height
                + ", expected " + otherFloors.height);
        BlockSample bare = new BlockSample();
        mixedReader.sampleBare(33, 42, 10, bare);
        var bareControl = new BlockSample();
        reader(TerraceDrainage.certify(ordinaryFloorsOnly(mixed), null, SolveControl.NONE)).sampleBare(33, 42, 10, bareControl);
        check(bareControl.height > 10 && bareControl.height < kept.height && bare.height == bareControl.height,
            "R7 bare floor support survives", "bare height " + bare.height + ", expected " + bareControl.height);

        var lake = terraceForm(true, true);
        var lakeReader = reader(lake);
        BlockSample wet = sample(reader(TerraceDrainage.certify(lake, null, SolveControl.NONE)), 33, 42, 10);
        BlockSample oldWet = withoutTerraces(lakeReader, 33, 42, 10);
        check(wet.landform == BlockSample.LAKE && wet.water == 50 && wet.height == oldWet.height
                && wet.bed == oldWet.bed && wet.terraceLevel == 0,
            "R7 lake precedence survives", "water " + wet.water + ", bed " + wet.bed);
    }

    private static StoredForm terraceForm(boolean mixed, boolean lake) {
        var header = new StoredForm.Header(0, 0, 1, 64, 64, 0, new ReadParameters());
        byte[] flags = owned();
        byte[] flags2 = new byte[RASTER];
        for (int x = 32; x <= 34; x++) flags2[node(x, 42)] = 1;
        if (mixed) {
            flags[node(32, 42)] |= StoredForm.FLOODPLAIN;
            flags[node(33, 42)] |= StoredForm.FILLED;
            flags2[node(34, 42)] |= StoredForm.DEPOSIT | StoredForm.RAISED;
            flags2[node(33, 41)] = 1;
        }
        short[] lakes = lake ? new short[RASTER] : null;
        if (lake) {
            flags[node(33, 42)] |= StoredForm.LAKE;
            lakes[node(33, 42)] = 1;
        }
        var tile = new StoredForm.Tile(0, 0, new short[RASTER], heights(30), flags, lakes, null, null, flags2);
        return new StoredForm(header, new StoredForm.Tile[]{tile}, emptyVectors(lake));
    }

    private static StoredForm ordinaryFloorsOnly(StoredForm form) {
        var tile = form.tiles[0];
        byte[] flags2 = tile.flags2.clone();
        for (int q = 0; q < flags2.length; q++) flags2[q] &= ~StoredForm.TERRACE_MASK;
        var ordinary = new StoredForm.Tile(0, 0, tile.dz, tile.zFinal, tile.flags, tile.lake, null, null, flags2);
        return new StoredForm(form.header, new StoredForm.Tile[]{ordinary}, form.vectors);
    }

    private static void lakeStrip() {
        var read = new ReadParameters().set("sideReach", "0").set("waterSearch", "0").set("lakeStrip", "8");
        // Use the historical finite reach explicitly so the new packer cannot hide a reader regression.
        double oldReach = oldReach(read, 2);
        var side = lakeReader(read, 31, 20, 37, 15, 37, 25, 20, oldReach);
        BlockSample stream = sample(side, 37, 20, 40);
        BlockSample dry = sample(side, 31, 20, 40);
        check(stream.landform == BlockSample.CHANNEL && stream.water == 20 && Double.isNaN(dry.water),
            "R8 adjacent legacy cell", "lake water " + dry.water + ", channel water " + stream.water);

        var diagonalRead = read.copy().set("minBankBlocks", "0.125");
        var diagonal = lakeReader(diagonalRead, 31, 31, 36, 36, 36, 42, 20, oldReach(diagonalRead, 2));
        BlockSample diagonalColumn = sample(diagonal, 31, 31, 40);
        check(Double.isNaN(diagonalColumn.water), "R8 diagonal legacy cell", "lake water " + diagonalColumn.water);

        var edge = lakeReader(read, 31, 20, 39, 15, 39, 25, 20, oldReach);
        var beyond = lakeReader(read, 31, 20, 40, 15, 40, 25, 20, oldReach);
        var oneBlockDrop = lakeReader(read, 31, 20, 37, 15, 37, 25, 49, oldReach);
        check(Double.isNaN(sample(edge, 31, 20, 40).water)
                && sample(beyond, 31, 20, 40).water == 50 && sample(oneBlockDrop, 31, 20, 40).water == 50,
            "R8 exact strip and drop", "eight blocks included, nine blocks and a one-block drop excluded");
        var production = new ReadParameters().set("lakeStrip", "2");
        double packedReach = ChannelVectors.reach(read, 2);
        check(packedReach >= 9
                && ChannelVectors.reach(production, 2) == oldReach(production, 2)
                && ChannelVectors.reach(production, 20) == oldReach(production, 20),
            "R8 packed index reach", "new narrow reach " + packedReach + ", legacy " + oldReach);
    }

    private static double oldReach(ReadParameters rp, double width) {
        return Math.max(0.5 * width, rp.minHalfWidth) + Math.max(rp.bankBlendWidths * width, rp.minBankBlocks) + rp.waterSearch + 1.0;
    }

    private static FluvialReader lakeReader(ReadParameters rp, int lakeX, int lakeZ,
                                            float x0, float z0, float x1, float z1, float water, double radius) {
        var header = new StoredForm.Header(0, 0, 1, 128, 128, 0, rp);
        var flags = owned();
        flags[node(lakeX, lakeZ)] |= StoredForm.LAKE;
        var lakes = new short[RASTER];
        lakes[node(lakeX, lakeZ)] = 1;
        var tile = new StoredForm.Tile(0, 0, new short[RASTER], heights(10), flags, lakes);
        int cells = 4;
        int cell = ChannelVectors.INDEX_CELL;
        int minX = (int) Math.floor((Math.min(x0, x1) - radius) / cell);
        int maxX = (int) Math.floor((Math.max(x0, x1) + radius) / cell);
        int minZ = (int) Math.floor((Math.min(z0, z1) - radius) / cell);
        int maxZ = (int) Math.floor((Math.max(z0, z1) + radius) / cell);
        int[] offsets = new int[cells * cells + 1];
        for (int z = 0, c = 0; z < cells; z++) {
            for (int x = 0; x < cells; x++, c++) {
                boolean indexed = x >= minX && x <= maxX && z >= minZ && z <= maxZ;
                offsets[c + 1] = offsets[c] + (indexed ? 1 : 0);
            }
        }
        var vectors = ChannelVectors.of(new int[]{0, 2}, new float[]{x0, x1}, new float[]{z0, z1},
            new float[]{water, water}, new float[]{2, 2}, new float[]{2, 2}, new int[]{1}, new int[]{-1},
            new byte[]{ChannelVectors.END_OCEAN}, new float[]{50}, new int[]{1}, 0, 0, cells, cells,
            offsets, new int[offsets[cells * cells]]);
        return reader(new StoredForm(header, new StoredForm.Tile[]{tile}, vectors));
    }

    private static void reconstruction() throws ReflectiveOperationException {
        ChannelVectors good = branch(20, 10, 24);
        check(good.kind[1] == ChannelVectors.KIND_OPEN_BRANCH && good.receiving[1] == 0,
            "R9 real branch join accepted", "the endpoint is the parent's interior vertex at its stored water level");
        check(rejected(() -> branch(20, 10, 23)), "R9 wrong branch level", "the shared position has a different level");
        check(rejected(() -> branch(20, 20, 24)), "R9 wrong branch position", "the level exists at a different position");
        check(rejected(() -> branch(15, 10, 24.5f)), "R9 unstored branch endpoint", "a segment interior is no stored vertex");
        check(rejected(() -> active(ChannelVectors.END_CLOSED)), "R9 closed active end", "legacy factory without kind arrays");
        check(rejected(() -> active((byte) -1)) && active(ChannelVectors.END_LAKE).streamCount == 1,
            "R9 active end domain", "invalid code refused and lake mouth accepted");

        String emptyResult;
        try {
            decodedJoins(new long[0], new double[0]).apply(4, 5, 30, new BlockSample());
            emptyResult = "accepted";
        } catch (IllegalArgumentException e) {
            emptyResult = "rejected";
        } catch (IndexOutOfBoundsException e) {
            emptyResult = "accepted and failed during sample with " + e.getClass().getSimpleName();
        }
        check(emptyResult.equals("rejected"), "R9 present empty join payload", emptyResult);

        long earlier = DrainageJoins.key(5, -1);
        long later = DrainageJoins.key(-5, 0);
        check(rejected(() -> decodedJoins(new long[]{later, earlier}, new double[]{21.25, 22.75}))
                && rejected(() -> decodedJoins(new long[]{later, later}, new double[]{21.25, 22.75}))
                && rejected(() -> decodedJoins(new long[]{later}, new double[0]))
                && rejected(() -> decodedJoins(new long[]{later}, new double[]{Double.NaN})),
            "R9 corrupt join columns", "requires ordered unique keys, parallel heights and finite values");
        long[] columns = {earlier, later};
        double[] heights = {21.25, 22.75};
        var joined = decodedJoins(columns, heights);
        columns[0] = later;
        heights[0] = 30;
        var out = new BlockSample();
        joined.apply(5, -1, 30, out);
        check(out.absolute && out.height == 21.25 && out.correction == -8.75,
            "R9 valid signed join keys round trip", "sampled exact height " + out.height);
    }

    private static ChannelVectors branch(float endpointX, float endpointZ, float level) {
        return ChannelVectors.of(new int[]{0, 3, 5}, new float[]{10, 20, 30, 15, endpointX},
            new float[]{10, 10, 10, 20, endpointZ}, new float[]{25, 24, 23, level, level},
            new float[]{2, 2, 2, 2, 2}, new float[]{4, 4, 4, 4, 4}, new int[]{1, 1}, new int[]{-1, 0},
            new byte[]{ChannelVectors.END_OCEAN, ChannelVectors.END_JOIN},
            new byte[]{ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_OPEN_BRANCH}, new int[]{-1, 0}, new float[]{0, .01f},
            new float[0], new int[0], 0, 0, 1, 1, new int[]{0, 3}, new int[]{0, 1, 3});
    }

    private static ChannelVectors active(byte end) {
        return ChannelVectors.of(new int[]{0, 2}, new float[]{10, 20}, new float[]{10, 10}, new float[]{25, 24},
            new float[]{2, 2}, new float[]{4, 4}, new int[]{1}, new int[]{-1}, new byte[]{end},
            new float[0], new int[0], 0, 0, 1, 1, new int[]{0, 1}, new int[]{0});
    }

    private static DrainageTile decodedJoins(long[] keys, double[] heights) throws ReflectiveOperationException {
        try {
            var factory = DrainageTile.class.getMethod("fromColumns", long[].class, double[].class);
            return (DrainageTile) factory.invoke(null, keys, heights);
        } catch (NoSuchMethodException baseline) {
            // Baseline reconstruction accepted an empty list and threw only when the payload was sampled.
            var constructor = DrainageTile.class.getDeclaredConstructor(List.class);
            constructor.setAccessible(true);
            if (keys.length != heights.length) throw new IllegalArgumentException("fixture received shapes that only the decoder accepts");
            var rows = new ArrayList<Map.Entry<Long, Double>>();
            for (int q = 0; q < keys.length; q++) rows.add(Map.entry(keys[q], heights[q]));
            return constructor.newInstance(rows);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof IllegalArgumentException invalid) throw invalid;
            throw e;
        }
    }

    @FunctionalInterface
    private interface Reconstruction {
        Object build() throws ReflectiveOperationException;
    }

    private static boolean rejected(Reconstruction action) throws ReflectiveOperationException {
        try {
            action.build();
            return false;
        } catch (IllegalArgumentException expected) {
            return true;
        }
    }

    private static ChannelVectors emptyVectors(boolean lake) {
        var f = new float[0];
        var i = new int[0];
        return ChannelVectors.of(new int[]{0}, f, f, f, f, f, i, i, new byte[0],
            lake ? new float[]{50} : f, lake ? new int[]{1} : i, 0, 0, 1, 1, new int[2], i);
    }

    private static FluvialReader reader(StoredForm form) {
        return new FluvialReader(form.header, form.source(), form.vectors);
    }

    private static BlockSample sample(FluvialReader reader, int x, int z, double base) {
        var result = new BlockSample();
        reader.sample(x, z, base, result);
        return result;
    }

    private static BlockSample withoutTerraces(FluvialReader reader, int x, int z, double base) {
        var result = new BlockSample();
        reader.sampleWithoutTerraces(x, z, base, result);
        return result;
    }

    private static short[] heights(double height) {
        var heights = new short[RASTER];
        Arrays.fill(heights, (short) (height / StoredForm.Z_QUANTUM));
        return heights;
    }

    private static byte[] owned() {
        var flags = new byte[RASTER];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        return flags;
    }

    private static int node(int x, int z) {
        return (z + StoredForm.APRON_LO) * StoredForm.EDGE + x + StoredForm.APRON_LO;
    }

    private static void check(boolean passed, String name, String details) {
        if (!passed) failures++;
        System.out.println((passed ? "PASS " : "FAIL ") + name + " | " + details);
    }
}
