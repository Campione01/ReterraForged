package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Regression witnesses for the gorge wall switch and stored read identity. */
public final class D210ReadIdentityFixtures {
    private static final int RASTER = StoredForm.EDGE * StoredForm.EDGE;
    private static final String LEGACY_OFF = "5cf1d30cf808079c65f5cab951fcaa9a67d4c317baa92c0bf3ccbbd36eee7091";
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        if (args.length > 1 || (args.length == 1 && !args[0].equals("R2") && !args[0].equals("R3"))) {
            throw new IllegalArgumentException("expected R2, R3, or no arguments");
        }
        if (args.length == 0 || args[0].equals("R2")) gorgeBands();
        if (args.length == 0 || args[0].equals("R3")) readIdentity();
        System.out.printf("%d passed, %d failed%n", passed, failed);
        if (failed != 0) System.exit(1);
    }

    private static void gorgeBands() {
        var off = wallForm(new ReadParameters(), true, new byte[RASTER]);
        var on = withRead(off, new ReadParameters().set("cliffBands", "1"));
        var offReader = reader(off);
        var onReader = reader(on);
        int profiles = 0, offMarks = 0, onMarks = 0, materialChanges = 0, dryWalls = 0;
        for (int z = 507; z <= 531; z++) {
            BlockSample a = sample(offReader, 400, z, 300);
            BlockSample b = sample(onReader, 400, z, 300);
            if (a.height != b.height || a.sideCut != b.sideCut || a.entrenched != b.entrenched) profiles++;
            if (b.entrenched == 0 && b.sideCut > 0.0 && Double.isNaN(b.water)) dryWalls++;
            if (a.cliffBand) offMarks++;
            if (b.cliffBand) onMarks++;
            if (a.cliffBand != b.cliffBand) materialChanges++;
        }
        check("R2", "gorge profiles ignore the ordinary switch", profiles == 0 && dryWalls > 0,
            "profile changes=" + profiles + " dry walls=" + dryWalls);
        check("R2", "gorge material ignores the ordinary switch",
            materialChanges == 0 && offMarks > 0 && onMarks < dryWalls,
            "material changes=" + materialChanges + " off=" + offMarks + " on=" + onMarks + " dry walls=" + dryWalls);

        // At far=4, the strip ends at y=100.5. At thickness 40 the whole one-block wall step lies in layer 2.
        // Its hard draw is 0.4590673121, so zero raster rock must still give slope 4 and a hard material mark.
        var broadLayer = withRead(off, new ReadParameters().set("layerThickness", "40"));
        BlockSample minimumShare = sample(reader(broadLayer), 400, 510, 300);
        check("R2", "zero raster rock uses the gorge hard floor",
            minimumShare.entrenched == 0 && close(minimumShare.height, 104.5) && minimumShare.cliffBand,
            "height=" + minimumShare.height + " hard=" + minimumShare.cliffBand);

        var ordinaryRead = new ReadParameters().set("layerThickness", "40").set("sideClimb", "0");
        byte[] rock = new byte[RASTER];
        Arrays.fill(rock, (byte) 64);
        var ordinary = wallForm(ordinaryRead, false, rock);
        BlockSample ordinaryOff = sample(reader(ordinary), 400, 510, 145);
        var ordinaryOnRead = new ReadParameters().set("cliffBands", "1").set("layerThickness", "40").set("sideClimb", "0");
        BlockSample ordinaryOn = sample(reader(withRead(ordinary, ordinaryOnRead)), 400, 510, 145);
        check("R2", "ordinary walls still honor their own switch",
            !ordinaryOff.cliffBand && close(ordinaryOn.height, 112.15) && ordinaryOff.height != ordinaryOn.height,
            "off=" + ordinaryOff.height + " on=" + ordinaryOn.height);

        var base = new TerraceDrainage.BlockBase(0, 0, (x, z) -> 300.0f);
        int thicknessFrames = DrainageFootprint.select(off, broadLayer, base).bandFrames();
        int switchFrames = DrainageFootprint.select(off, on, base).bandFrames();
        check("R2", "certification sees changed gorge thickness with ordinary bands off", thicknessFrames > 0,
            "band frames=" + thicknessFrames);
        check("R2", "certification skips identical gorge profiles on ordinary toggle", switchFrames == 0,
            "band frames=" + switchFrames);
    }

    private static void readIdentity() {
        var bendOnly = lakeBesideChannel(new ReadParameters().set("bendAsymmetry", "1"));
        var stripOnly = withRead(bendOnly, new ReadParameters().set("lakeStrip", "1"));
        BlockSample lake = sample(reader(bendOnly), 31, 20, 40);
        BlockSample sill = sample(reader(stripOnly), 31, 20, 40);
        String bendHash = ContentHash.of(bendOnly), stripHash = ContentHash.of(stripOnly);
        check("R3", "5c option keys separate equal values",
            lake.landform == BlockSample.LAKE && lake.water == 50 && Double.isNaN(sill.water) && !bendHash.equals(stripHash),
            "water=" + lake.water + "/" + sill.water + " bend=" + bendHash + " strip=" + stripHash);

        byte[] rock = new byte[RASTER];
        Arrays.fill(rock, (byte) 64);
        var riser = wallForm(new ReadParameters().set("riserWidth", "1"), false, rock);
        var bands = withRead(riser, new ReadParameters().set("cliffBands", "1"));
        int ordinaryChanges = profileDifferences(riser, bands, 145);
        check("R3", "riser and ordinary band settings have distinct stored identities",
            ordinaryChanges > 0 && !ContentHash.of(riser).equals(ContentHash.of(bands)),
            "different columns=" + ordinaryChanges + " riser=" + ContentHash.of(riser) + " bands=" + ContentHash.of(bands));

        var gorge = wallForm(new ReadParameters(), true, null);
        var slope = withRead(gorge, new ReadParameters().set("cliffSlope", "8"));
        var talus = withRead(gorge, new ReadParameters().set("talusSlope", "1.4"));
        var thickness = withRead(gorge, new ReadParameters().set("layerThickness", "40"));
        String gorgeHash = ContentHash.of(gorge);
        int slopeChanges = profileDifferences(gorge, slope, 300);
        check("R3", "gorge slope is bound with ordinary bands off",
            slopeChanges > 0 && !gorgeHash.equals(ContentHash.of(slope)),
            "different columns=" + slopeChanges + " default=" + gorgeHash + " slope=" + ContentHash.of(slope));
        check("R3", "gorge talus and thickness are bound with ordinary bands off",
            !gorgeHash.equals(ContentHash.of(talus)) && !gorgeHash.equals(ContentHash.of(thickness)),
            "default=" + gorgeHash + " talus=" + ContentHash.of(talus) + " thickness=" + ContentHash.of(thickness));

        var custom = new ReadParameters().set("cliffSlope", "8").set("talusSlope", "1.4").set("layerThickness", "40");
        var copy = custom.copy();
        var decoded = new ReadParameters();
        custom.asMap().forEach((name, value) -> decoded.set(name, value.toString()));
        var direct = withRead(gorge, custom);
        var copied = withRead(gorge, copy);
        var reconstructed = withRead(gorge, decoded);
        check("R3", "copy preserves custom gorge settings",
            copy.cliffBands == 0 && copy.cliffSlope == 8 && copy.talusSlope == 1.4 && copy.layerThickness == 40
                && profileDifferences(direct, copied, 300) == 0 && ContentHash.of(direct).equals(ContentHash.of(copied)),
            "copied slope/talus/thickness=" + copy.cliffSlope + "/" + copy.talusSlope + "/" + copy.layerThickness);
        check("R3", "stored verification binds the reconstructed gorge",
            decoded.cliffBands == 0 && decoded.cliffSlope == 8 && decoded.talusSlope == 1.4 && decoded.layerThickness == 40
                && profileDifferences(direct, reconstructed, 300) == 0
                && ContentHash.of(direct).equals(ContentHash.of(reconstructed))
                && !ContentHash.of(direct).equals(gorgeHash),
            "direct=" + ContentHash.of(direct) + " reconstructed=" + ContentHash.of(reconstructed));

        String off = GateFixtures.legacyHash(emptyForm(new ReadParameters()));
        String unused = GateFixtures.legacyHash(emptyForm(custom));
        check("R3", "fully disabled settings retain the exact legacy digest", off.equals(LEGACY_OFF) && unused.equals(off),
            "default=" + off + " unused wall overrides=" + unused);
    }

    private static int profileDifferences(StoredForm a, StoredForm b, double base) {
        int count = 0;
        var left = reader(a);
        var right = reader(b);
        for (int z = 507; z <= 531; z++) {
            BlockSample p = sample(left, 400, z, base);
            BlockSample q = sample(right, 400, z, base);
            if (p.height != q.height || p.cliffBand != q.cliffBand) count++;
        }
        return count;
    }

    private static StoredForm wallForm(ReadParameters rp, boolean gorge, byte[] rock) {
        var header = new StoredForm.Header(0, 0, 8, 128, 128, 40, rp);
        var tile = new StoredForm.Tile(0, 0, new short[RASTER], null, owned(), null, rock);
        var vectors = indexedLine(rp, 32, 376, 500, 424, 500, 98, 12, gorge ? new float[]{250, 250} : null,
            new float[0], new int[0]);
        return new StoredForm(header, new StoredForm.Tile[]{tile}, vectors);
    }

    private static StoredForm lakeBesideChannel(ReadParameters rp) {
        var header = new StoredForm.Header(0, 0, 1, 128, 128, 0, rp);
        var flags = owned();
        int node = (20 + StoredForm.APRON_LO) * StoredForm.EDGE + 31 + StoredForm.APRON_LO;
        flags[node] |= StoredForm.LAKE;
        var heights = new short[RASTER];
        Arrays.fill(heights, (short) (10 / StoredForm.Z_QUANTUM));
        var lakes = new short[RASTER];
        lakes[node] = 1;
        var tile = new StoredForm.Tile(0, 0, new short[RASTER], heights, flags, lakes);
        var vectors = indexedLine(rp, 4, 32.5f, 15, 32.5f, 25, 20, 2, null, new float[]{50}, new int[]{1});
        return new StoredForm(header, new StoredForm.Tile[]{tile}, vectors);
    }

    private static ChannelVectors indexedLine(ReadParameters rp, int cells, float x0, float z0, float x1, float z1,
                                              float water, float width, float[] shoulder, float[] lakes, int[] lakeNodes) {
        double radius = ChannelVectors.reach(rp, width);
        int size = ChannelVectors.INDEX_CELL;
        int minX = (int) Math.floor((Math.min(x0, x1) - radius) / size);
        int maxX = (int) Math.floor((Math.max(x0, x1) + radius) / size);
        int minZ = (int) Math.floor((Math.min(z0, z1) - radius) / size);
        int maxZ = (int) Math.floor((Math.max(z0, z1) + radius) / size);
        int[] offsets = new int[cells * cells + 1];
        int segments = 0;
        for (int z = 0; z < cells; z++) {
            for (int x = 0; x < cells; x++) {
                offsets[z * cells + x] = segments;
                if (x >= minX && x <= maxX && z >= minZ && z <= maxZ) segments++;
            }
        }
        offsets[cells * cells] = segments;
        return new ChannelVectors(new int[]{0, 2}, new float[]{x0, x1}, new float[]{z0, z1}, new float[]{water, water},
            new float[]{2, 2}, new float[]{width, width}, new int[]{1}, new int[]{-1}, new byte[]{ChannelVectors.END_OCEAN},
            null, null, null, lakes, lakeNodes, 0, 0, cells, cells, offsets, new int[segments], shoulder);
    }

    private static StoredForm emptyForm(ReadParameters rp) {
        var header = new StoredForm.Header(112, -36, 8, 2, 3, 63, rp);
        float[] f = new float[0];
        int[] i = new int[0];
        var vectors = ChannelVectors.of(new int[]{0}, f, f, f, f, f, i, i, new byte[0], f, i,
            112, -36, 1, 1, new int[2], i);
        return new StoredForm(header, new StoredForm.Tile[]{null}, vectors);
    }

    private static StoredForm withRead(StoredForm form, ReadParameters rp) {
        StoredForm.Header h = form.header;
        var header = new StoredForm.Header(h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, rp);
        return new StoredForm(header, form.tiles, form.vectors);
    }

    private static byte[] owned() {
        var flags = new byte[RASTER];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        return flags;
    }

    private static FluvialReader reader(StoredForm form) {
        return new FluvialReader(form.header, form.source(), form.vectors);
    }

    private static BlockSample sample(FluvialReader reader, int x, int z, double base) {
        var result = new BlockSample();
        reader.sample(x, z, base, result);
        return result;
    }

    private static boolean close(double a, double b) {
        return Math.abs(a - b) < 1.0e-9;
    }

    private static void check(String finding, String name, boolean ok, String detail) {
        if (ok) passed++;
        else failed++;
        System.out.printf("%s %s %s [%s]%n", ok ? "PASS" : "FAIL", finding, name, detail);
    }
}
