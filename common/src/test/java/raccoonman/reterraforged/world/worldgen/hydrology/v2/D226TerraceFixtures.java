package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.LinkedHashMap;

/** A single low corridor crosses both historical frame offsets before a tread covers its outlet. */
public final class D226TerraceFixtures {
    private static final int RASTER = StoredForm.EDGE * StoredForm.EDGE;
    private static final int LOW = 200, HIGH = 526, SILL = 517, ROW = 50;

    /** With a wide outlet the low ground is three columns across from 511 to 523 and the tread covers 515 to 519. */
    private record Corridor(int x0, int z0, boolean vertical, boolean alternate, boolean wide)
            implements TerraceDrainage.HeightSource {
        int x(int along) { return x0 + (vertical ? ROW : along); }
        int z(int along) { return z0 + (vertical ? along : ROW); }
        int width() { return vertical ? 128 : 1025; }
        int height() { return vertical ? 1025 : 128; }

        @Override
        public float height(int x, int z) {
            int dx = x - x0, dz = z - z0;
            if (dx < 0 || dz < 0 || dx >= width() || dz >= height()) return Float.NaN;
            int along = vertical ? dz : dx, across = vertical ? dx : dz;
            boolean low = across == ROW || wide && Math.abs(across - ROW) == 1 && along >= 511 && along <= 523;
            if (!low || along < LOW || along > HIGH) return 30.0f;
            return across == ROW && (along == HIGH || alternate && along == LOW) ? -1.0f : 10.0f;
        }
    }

    public static void main(String[] args) {
        check(new Corridor(0, 0, false, false, false), "T2");
        check(new Corridor(-93, -611, true, false, false), "translated T2");
        check(new Corridor(0, 0, false, true, false), "genuine alternate outlet");
        softened();
        floorBehindRim();
    }

    /** A pool that drains east through a channel three columns wide to the sea. */
    private static final TerraceDrainage.HeightSource POOL = (x, z) -> {
        if (x < 0 || z < 0 || x >= 128 || z >= 128) return Float.NaN;
        if (x >= 40 && x <= 70 && z >= 56 && z <= 72) return 10.0f;
        if (z >= 63 && z <= 65 && x > 70 && x <= 92) return x > 90 ? -1.0f : 10.0f;
        return 30.0f;
    };

    /**
     * A floor tread at 14 covers the pool and the head of its channel, and a rim tread at 22 stands across
     * the channel below it. The first round keeps the floor and softens the rim down to it. The riser of
     * the softened rim takes the floor beside it down as well, so that floor is closed again and the
     * second round softens the route to the old spill level. A third measure confirms it.
     */
    private static void floorBehindRim() {
        var read = new ReadParameters().set("floorDetailKeep", "1").set("floorHollowDepth", "100").set("riserWidth", "2");
        var h = new StoredForm.Header(0, 0, 1, 128, 128, 0, read);
        var flags = new byte[RASTER];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var terraces = new byte[RASTER];
        var finalHeight = new short[RASTER];
        for (int z = 0; z < 128; z++) {
            for (int x = 0; x < 128; x++) {
                boolean floor = x >= 40 && x <= 70 && z >= 56 && z <= 72 || z >= 63 && z <= 65 && x > 70 && x <= 74;
                boolean rim = z >= 63 && z <= 65 && x >= 75 && x <= 79;
                if (!floor && !rim) continue;
                int q = (z + StoredForm.APRON_LO) * StoredForm.EDGE + x + StoredForm.APRON_LO;
                flags[q] |= StoredForm.FLOODPLAIN;
                terraces[q] = 1;
                finalHeight[q] = (short) ((floor ? 14 : 22) / StoredForm.Z_QUANTUM);
            }
        }
        var tiles = new StoredForm.Tile[]{new StoredForm.Tile(0, 0, new short[RASTER], finalHeight, flags, null, null, null,
            terraces, null)};
        var f = new float[0];
        var i = new int[0];
        var input = new StoredForm(h, tiles, ChannelVectors.of(new int[]{0}, f, f, f, f, f, i, i, new byte[0], f, i,
            0, 0, 1, 1, new int[2], i));
        var bare = poolSurface(input, false);
        require(closedBy(bare, poolSurface(input, true)) > 300, "the rim tread must close the floor tread behind it");

        var report = new LinkedHashMap<String, Object>();
        var certified = TerraceDrainage.certify(input, new TerraceDrainage.BlockBase(0, 0, POOL), 1, null, SolveControl.NONE,
            null, null, report);
        int residual = closedBy(bare, poolSurface(certified, true));
        var drainage = certified.header.terraceDrainage;
        require(residual == 0 && (int) report.get("left") == 0 && !(boolean) report.get("treadsCleared"),
            "the softened treads leave a hollow | residual=" + residual + " " + report);
        require((int) report.get("rounds") >= 3 && (int) report.get("removedFor") == 0,
            "the floor beside the softened rim needs a second round | " + report);
        // The rim is gone on the route, and the floor stands where the rounds did not reach.
        boolean open = false;
        for (int z = 63; z <= 65; z++) open |= drainage.strength(77, z) == 0.0;
        require(open && drainage.strength(50, 64) == 1.0, "the rim opens on the route and the floor stays | " + report);

        // Without any tread the form reads as it does without its terraces.
        var none = TerraceDrainage.withoutTreads(input);
        var reader = new FluvialReader(input.header, input.source(), input.vectors);
        var plain = new FluvialReader(none.header, none.source(), none.vectors);
        var a = new BlockSample();
        var b = new BlockSample();
        for (int z = 0; z < 128; z++) {
            for (int x = 0; x < 128; x++) {
                reader.sampleWithoutTerraces(x, z, POOL.height(x, z), a);
                plain.sample(x, z, POOL.height(x, z), b);
                require(a.height == b.height && Double.compare(a.water, b.water) == 0 && a.owned == b.owned,
                    "the form without treads must read as the form without its terraces | " + x + "," + z);
            }
        }
        // What the softening took, in 255ths of a tread, over all columns.
        int lost = 0;
        for (int z = 0; z < 128; z++) {
            for (int x = 0; x < 128; x++) lost += 255 - (int) Math.round(drainage.strength(x, z) * 255);
        }
        // The rounds soften 42 columns by 3152 in all. Scaling a strength that the same round has already
        // lowered would take more.
        require(lost == 3152 && (int) report.get("adjustedColumns") == 42,
            "a softening scales the strength a column had when its round began | strength lost=" + lost + " " + report);
        System.out.println("PASS D238 a floor tread behind a softened rim is measured again | rounds=" + report.get("rounds")
            + " adjusted=" + report.get("adjustedColumns") + " strength lost=" + lost
            + " residual=0, and the form without treads reads plain");
    }

    private static SpillCases.Terrain poolSurface(StoredForm form, boolean terraces) {
        var reader = new FluvialReader(form.header, form.source(), form.vectors);
        var out = new SpillCases.Terrain(new RegionalSpill.Grid(0, 0, 127, 1, 1), 0);
        var block = new BlockSample();
        for (int z = 0; z < 128; z++) {
            for (int x = 0; x < 128; x++) {
                if (terraces) reader.sample(x, z, POOL.height(x, z), block);
                else reader.sampleWithoutTerraces(x, z, POOL.height(x, z), block);
                if (Double.isNaN(block.water)) out.dry(out.at(x, z), (float) block.height);
                else out.wet(out.at(x, z), (float) block.height, (float) block.water);
            }
        }
        return out;
    }

    /** Dry columns that the later surface closes by more than half a block and the earlier one did not. */
    private static int closedBy(SpillCases.Terrain before, SpillCases.Terrain after) {
        float[] old = SpillCases.oracle(before), now = SpillCases.oracle(after);
        int count = 0;
        for (int p = 0; p < now.length; p++) {
            if (SpillCases.closed(after, now, p) && !SpillCases.closed(before, old, p)) count++;
        }
        return count;
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    private static void check(Corridor c, String name) {
        var input = form(c, 0.5);
        var reader = new FluvialReader(input.header, input.source(), input.vectors);
        int created = closed(reader, c);
        int expected = c.alternate ? 0 : 317;
        if (created != expected) throw new AssertionError("Incorrect T2 witness geometry | " + name + " | " + created);
        var attenuated = TerraceDrainage.certify(input, new TerraceDrainage.BlockBase(c.x0, c.z0, c), SolveControl.NONE);
        var result = new FluvialReader(attenuated.header, attenuated.source(), attenuated.vectors);
        int residual = closed(result, c);
        if (residual != 0) throw new AssertionError("T2 terrace spill crosses a frame edge | " + name + " | residual=" + residual);
        var drainage = attenuated.header.terraceDrainage;
        if (c.alternate && drainage != null)
            throw new AssertionError("T2 real alternate outlet must retain the tread");
        // The pool of 317 columns drains by retracting the one tread column on its route.
        if (!c.alternate && (drainage.adjustedColumns() != 1 || drainage.strength(c.x(SILL), c.z(SILL)) != 0.0))
            throw new AssertionError("T2 retraction is not minimal | " + name + " | columns=" + drainage.adjustedColumns());
        System.out.printf("PASS D226 %s | formed=%d residual=%d retracted=%d%n", name, created, residual,
            drainage == null ? 0 : drainage.adjustedColumns());
    }

    /**
     * A tread five columns long across a three-column outlet, with a riser five blocks wide. The bilinear
     * tread is lowest along the far row, so the route crosses there and the outlet widens over the riser.
     */
    private static void softened() {
        var c = new Corridor(0, 0, false, false, true);
        var input = form(c, 5.0);
        int created = closedArea(new FluvialReader(input.header, input.source(), input.vectors), c);
        if (created < 317) throw new AssertionError("The wide tread must close the corridor | " + created);
        var attenuated = TerraceDrainage.certify(input, new TerraceDrainage.BlockBase(c.x0, c.z0, c), SolveControl.NONE);
        var result = new FluvialReader(attenuated.header, attenuated.source(), attenuated.vectors);
        int residual = closedArea(result, c);
        if (residual != 0) throw new AssertionError("The softened outlet stays closed | residual=" + residual);
        var drainage = attenuated.header.terraceDrainage;
        double route = drainage.strength(517, ROW + 1), beside = drainage.strength(517, ROW);
        double far = drainage.strength(517, ROW - 1);
        // One and two columns from the route out of a radius of five: 255 * smoothstep(0.2) and (0.4) round to 27 and 90.
        if (route != 0.0 || beside != 27 / 255.0 || far != 90 / 255.0 || drainage.adjustedColumns() != 15)
            throw new AssertionError("The outlet through the tread must widen over the riser | route=" + route
                + " beside=" + beside + " far=" + far + " columns=" + drainage.adjustedColumns());
        var block = new BlockSample();
        result.sample(517, ROW, c.height(517, ROW), block);
        if (!(block.height > 10.0 && block.height < 12.0))
            throw new AssertionError("The column beside the route keeps a tenth of its lift | " + block.height);
        System.out.printf("PASS D227 softened terrace outlet | formed=%d residual=0 retracted=%d strengths 0, 27/255, 90/255%n",
            created, drainage.adjustedColumns());
    }

    /** Closed dry columns of the low ground and its surroundings by the whole-rectangle oracle. */
    private static int closedArea(FluvialReader reader, Corridor c) {
        var area = new SpillCases.Terrain(new RegionalSpill.Grid(190, 40, 20, 17, 1), 30);
        var block = new BlockSample();
        for (int z = 0; z < area.grid.height(); z++) {
            for (int x = 0; x < area.grid.width(); x++) {
                int wx = area.grid.x0() + x, wz = area.grid.z0() + z;
                reader.sample(wx, wz, c.height(wx, wz), block);
                if (!block.owned) throw new AssertionError("Lost ownership near the outlet");
                if (Double.isNaN(block.water)) area.dry(area.at(x, z), (float) block.height);
                else area.wet(area.at(x, z), (float) block.height, (float) block.water);
            }
        }
        float[] level = SpillCases.oracle(area);
        int count = 0;
        for (int p = 0; p < level.length; p++) {
            if (SpillCases.closed(area, level, p)) count++;
        }
        return count;
    }

    /** Both reachable real terminals are in the low route. Every lateral exit costs at least 30. */
    private static int closed(FluvialReader reader, Corridor c) {
        int n = HIGH - LOW + 1;
        var ground = new double[n];
        var fromLeft = new double[n];
        var wet = new boolean[n];
        var block = new BlockSample();
        double left = 30;
        for (int i = 0; i < n; i++) {
            int along = LOW + i;
            int x = c.x(along), z = c.z(along);
            reader.sample(x, z, c.height(x, z), block);
            if (!block.owned) throw new AssertionError("Lost T2 route ownership");
            wet[i] = !Double.isNaN(block.water);
            if (wet[i] != (along == HIGH || c.alternate && along == LOW))
                throw new AssertionError("Changed T2 outlet");
            ground[i] = block.height;
            left = wet[i] ? block.water : Math.max(left, block.height);
            fromLeft[i] = left;
        }
        int count = 0;
        double right = 30;
        for (int i = n - 1; i >= 0; i--) {
            right = wet[i] ? 0 : Math.max(right, ground[i]);
            if (!wet[i] && Math.min(right, fromLeft[i]) - ground[i] > 0.5) count++;
        }
        return count;
    }

    private static StoredForm form(Corridor c, double riser) {
        var read = new ReadParameters().set("floorDetailKeep", "1").set("floorHollowDepth", "100")
            .set("riserWidth", Double.toString(riser));
        var h = new StoredForm.Header(c.x0, c.z0, 1, c.width(), c.height(), 0, read);
        var tiles = new StoredForm.Tile[h.tilesX * h.tilesZ];
        var owned = new byte[RASTER];
        Arrays.fill(owned, (byte) StoredForm.OWNED);
        var dz = new short[RASTER];
        int tile = StoredForm.TILE;
        for (int tz = 0; tz < h.tilesZ; tz++) {
            for (int tx = 0; tx < h.tilesX; tx++) {
                short[] finalHeight = null;
                byte[] flags = owned;
                byte[] terraces = null;
                // Tile rasters carry an apron, so a tread node is written to every tile that holds it.
                for (int along = c.wide ? SILL - 2 : SILL; along <= (c.wide ? SILL + 2 : SILL); along++) {
                    for (int across = c.wide ? ROW - 1 : ROW; across <= (c.wide ? ROW + 1 : ROW); across++) {
                        int x = (c.vertical ? across : along) - tx * tile + StoredForm.APRON_LO;
                        int z = (c.vertical ? along : across) - tz * tile + StoredForm.APRON_LO;
                        if (x < 0 || z < 0 || x >= StoredForm.EDGE || z >= StoredForm.EDGE) continue;
                        if (terraces == null) {
                            flags = owned.clone();
                            terraces = new byte[RASTER];
                            finalHeight = new short[RASTER];
                        }
                        int q = z * StoredForm.EDGE + x;
                        flags[q] |= StoredForm.FLOODPLAIN;
                        terraces[q] = 1;
                        finalHeight[q] = (short) (22 / StoredForm.Z_QUANTUM);
                    }
                }
                tiles[tz * h.tilesX + tx] = new StoredForm.Tile(tx, tz, dz, finalHeight, flags, null,
                    null, null, terraces, null);
            }
        }
        var f = new float[0];
        var i = new int[0];
        var vectors = ChannelVectors.of(new int[]{0}, f, f, f, f, f, i, i, new byte[0], f, i,
            c.x0, c.z0, 1, 1, new int[2], i);
        return new StoredForm(h, tiles, vectors);
    }
}
