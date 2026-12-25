package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Locale;

/** R1 production regressions with a single low, four-neighbour path to real water. */
public final class D210SeamFixture {
    private static final int RASTER = StoredForm.EDGE * StoredForm.EDGE;
    private static int failed;

    public static void main(String[] args) {
        check("aligned seam", new Corridor(0, 0, 1025, 128, 50, -1, false, false), true);
        check("translated vertical seam", new Corridor(-93, -611, 128, 1025, 50, -1, true, false), false);
        check("corner seam", new Corridor(0, 0, 1025, 1025, 509, 520, false, false), false);
        check("real alternate outlet", new Corridor(0, 0, 1025, 128, 50, -1, false, true), false);
        terraceSeam();
        if (failed != 0) System.exit(1);
    }

    private static void check(String name, Corridor c, boolean exact) {
        var base = new TerraceDrainage.BlockBase(c.originX, c.originZ, c);
        StoredForm old = form(c, Shape.NONE), shaped = form(c, Shape.BELT);
        FluvialReader earlier = reader(old), formed = reader(shaped);
        int oldClosed = closed(earlier, c), formedClosed = closed(formed, c);
        double sill = height(formed, c, c.sill());
        need(oldClosed == 0 && (c.alternate ? formedClosed == 0 : formedClosed > 0)
            && Math.abs(sill - 16.22222222222222) < 1e-9, "the controlled sill and outlet must exist");
        if (exact) need(formedClosed == 15, "the frozen R1 geometry must expose 15 closed columns");
        StoredForm joined = DrainageJoins.certify(old, shaped, input(c, base));
        int residual = closed(reader(joined), c);
        DrainageJoins joins = joined.header.drainageJoins;
        int edits = joins == null ? 0 : joins.dryCuts + joins.dryLifts;
        // The join only lifts the closed columns to their spill. It never cuts dry ground.
        boolean pass = residual == 0 && (joins == null || joins.dryCuts == 0)
            && (c.alternate ? edits == 0 : exact ? edits == 15 : edits > 0);
        System.out.printf(Locale.ROOT, "%s R1 %s | old=%d formed=%d residual=%d joins=%d%n",
            pass ? "PASS" : "FAIL", name, oldClosed, formedClosed, residual, edits);
        if (!pass) failed++;
    }

    private static void terraceSeam() {
        var c = new Corridor(0, 0, 1025, 128, 50, -1, false, false);
        var base = new TerraceDrainage.BlockBase(c.originX, c.originZ, c);
        StoredForm shaped = form(c, Shape.TERRACE);
        FluvialReader formed = reader(shaped);
        int formedClosed = closed(formed, c);
        var previous = new BlockSample();
        Point sill = c.sill();
        formed.sampleWithoutTerraces(sill.x, sill.z, c.height(sill.x, sill.z), previous);
        need(previous.height == 10.0 && height(formed, c, sill) == 22.0 && formedClosed == 15,
            "a terrace tread must form the only dry sill without a generic floor lift");
        StoredForm guarded = TerraceDrainage.certify(shaped, base, SolveControl.NONE);
        int residual = closed(reader(guarded), c);
        TerraceDrainage drainage = guarded.header.terraceDrainage;
        int adjusted = drainage == null ? 0 : drainage.adjustedColumns();
        boolean pass = residual == 0 && drainage != null && drainage.strength(sill.x, sill.z) == 0.0;
        System.out.printf(Locale.ROOT, "%s R1 terrace seam | formed=%d residual=%d attenuated=%d%n",
            pass ? "PASS" : "FAIL", formedClosed, residual, adjusted);
        if (!pass) failed++;
    }

    /** The background is 30; the controlled dry path is at 10 before shaping. */
    private static int closed(FluvialReader reader, Corridor c) {
        int first = c.corner < 0 ? 0 : c.corner - 502;
        int steps = c.corner < 0 ? 25 : first + 526 - c.row + 1;
        double[] ground = new double[steps], spill = new double[steps];
        boolean[] wet = new boolean[steps];
        var sample = new BlockSample();
        for (int i = 0; i < steps; i++) {
            int along = c.corner >= 0 && i >= first ? c.corner : 502 + i;
            int across = c.corner >= 0 && i >= first ? c.row + i - first : c.row;
            Point p = c.point(along, across);
            reader.sample(p.x, p.z, c.height(p.x, p.z), sample);
            need(sample.owned, "the entire controlled route must remain owned");
            ground[i] = sample.height;
            wet[i] = !Double.isNaN(sample.water);
            if (wet[i]) need(sample.water == 0.0, "the real sea terminal must survive");
        }
        need(wet[steps - 1] && wet[0] == c.alternate, "the expected receiving terminals must be present");
        double crest = Double.POSITIVE_INFINITY;
        for (int i = 0; i < steps; i++) {
            crest = wet[i] ? 0.0 : Math.max(crest, ground[i]);
            spill[i] = crest;
        }
        crest = Double.POSITIVE_INFINITY;
        int closed = 0;
        for (int i = steps - 1; i >= 0; i--) {
            crest = wet[i] ? 0.0 : Math.max(crest, ground[i]);
            if (!wet[i] && Math.min(crest, spill[i]) - ground[i] > 0.5) closed++;
        }
        return closed;
    }

    private static HydrologyInput input(Corridor c, TerraceDrainage.BlockBase base) {
        int size = c.width * c.height;
        var elevation = new float[size];
        Arrays.fill(elevation, 30.0f);
        var kind = new byte[size];
        Arrays.fill(kind, HydrologyInput.LAND);
        var owned = new byte[size];
        Arrays.fill(owned, (byte) 1);
        var driver = new float[size];
        Arrays.fill(driver, 1.0f);
        return new HydrologyInput(c.originX, c.originZ, 1, c.width, c.height, 0, elevation,
            kind, owned, driver, driver, ErosionParameters.builder().set("threads", "2").build(),
            new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE).withBlockBase(base);
    }

    private enum Shape { NONE, BELT, TERRACE }

    private static StoredForm form(Corridor c, Shape shape) {
        var read = new ReadParameters().set("floorDetailKeep", "1").set("floorHollowDepth", "100").set("riserWidth", "0.5");
        var h = new StoredForm.Header(c.originX, c.originZ, 1, c.width, c.height, 0, read);
        var tiles = new StoredForm.Tile[h.tilesX * h.tilesZ];
        Point p = c.sill();
        int x = p.x - c.originX, z = p.z - c.originZ;
        int tile = StoredForm.TILE;
        var owned = new byte[RASTER];
        Arrays.fill(owned, (byte) StoredForm.OWNED);
        var flat = new short[RASTER];
        for (int tz = 0; tz < h.tilesZ; tz++) {
            for (int tx = 0; tx < h.tilesX; tx++) {
                short[] belt = null, finalHeight = null;
                byte[] shapes = null;
                byte[] flags = owned;
                if (shape != Shape.NONE && tx == x / tile && tz == z / tile) {
                    int q = (z % tile + StoredForm.APRON_LO) * StoredForm.EDGE + x % tile + StoredForm.APRON_LO;
                    shapes = new byte[RASTER];
                    if (shape == Shape.BELT) {
                        belt = new short[RASTER];
                        belt[q] = 448;
                        shapes[q] = (byte) StoredForm.ENTRENCHED;
                    } else {
                        flags = owned.clone();
                        flags[q] |= StoredForm.FLOODPLAIN;
                        shapes[q] = 1;
                        finalHeight = new short[RASTER];
                        finalHeight[q] = (short) (22 / StoredForm.Z_QUANTUM);
                    }
                }
                tiles[tz * h.tilesX + tx] = new StoredForm.Tile(tx, tz, flat, finalHeight, flags,
                    null, null, null, shapes, null, belt);
            }
        }
        float[] f = new float[0];
        int[] i = new int[0];
        var vectors = ChannelVectors.of(new int[]{0}, f, f, f, f, f, i, i, new byte[0], f, i,
            c.originX, c.originZ, 1, 1, new int[2], i);
        return new StoredForm(h, tiles, vectors);
    }

    private static FluvialReader reader(StoredForm form) {
        return new FluvialReader(form.header, form.source(), form.vectors);
    }

    private static double height(FluvialReader reader, Corridor c, Point p) {
        var sample = new BlockSample();
        reader.sample(p.x, p.z, c.height(p.x, p.z), sample);
        return sample.height;
    }

    private static void need(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private record Point(int x, int z) {}

    private record Corridor(int originX, int originZ, int width, int height, int row, int corner,
                            boolean vertical, boolean alternate) implements TerraceDrainage.HeightSource {
        Point point(int along, int across) {
            return vertical ? new Point(originX + across, originZ + along) : new Point(originX + along, originZ + across);
        }

        Point sill() {
            return corner < 0 ? point(517, row) : point(corner, 517);
        }

        @Override
        public float height(int x, int z) {
            int dx = x - originX, dz = z - originZ;
            if (dx < 0 || dx >= width || dz < 0 || dz >= height) return Float.NaN;
            int along = vertical ? dz : dx, across = vertical ? dx : dz;
            if (corner < 0) {
                if (across == row && along >= 502 && along <= 526) {
                    return along == 526 || alternate && along == 502 ? -1.0f : 10.0f;
                }
            } else if (across == row && along >= 502 && along <= corner
                || along == corner && across >= row && across <= 526) {
                return across == 526 ? -1.0f : 10.0f;
            }
            return 30.0f;
        }
    }
}
