package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Part 1 acceptance fixtures for the floor record, the two classes, and their stored and composed surfaces. */
public final class TerraceFixtures {
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        settings();
        flume();
        merge();
        forcing();
        classes();
        stored();
        reader();
        water();
        offPin();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void check(String name, boolean ok, String evidence) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + (evidence.isEmpty() ? "" : "  [" + evidence + "]"));
        if (ok) passed++;
        else failed++;
    }

    private static boolean close(double a, double b) {
        return Math.abs(a - b) <= 1.0e-9;
    }

    private static boolean same(double a, double b) {
        return Double.doubleToLongBits(a) == Double.doubleToLongBits(b);
    }

    private static void settings() {
        ErosionParameters off = ErosionParameters.builder().build();
        ErosionParameters on = ErosionParameters.builder().set("terraces", "true").build();
        check("terraces setting defaults off and is optional", !off.terraces && !off.asMap().containsKey("terraces")
            && on.terraces && Boolean.TRUE.equals(on.asMap().get("terraces")), "");
        ReadParameters r = new ReadParameters();
        check("default riser is 5 and omitted from the header", r.riserWidth == 5.0 && !r.asMap().containsKey("riserWidth"), "");
        r.set("riserWidth", "9");
        check("custom riser width survives the header copy", Double.valueOf(9.0).equals(r.asMap().get("riserWidth"))
            && r.copy().riserWidth == 9.0, "");
        int refused = 0;
        for (String value : new String[] {"0", "-1", "NaN", "Infinity"}) {
            try {
                r.set("riserWidth", value);
            } catch (IllegalArgumentException expected) {
                refused++;
            }
        }
        check("riser width rejects invalid values", refused == 4, "refused " + refused);
        FloorRecord small = new FloorRecord(1, 255);
        FloorRecord wide = new FloorRecord(1, 300);
        check("floor record zero means unwritten", small.step(0) == 0 && wide.step(0) == 0, "");
        small.put(0, 96f, 0, 255);
        wide.put(0, 96f, 0, 300);
        check("floor step byte is unsigned", small.step(0) == 255, "step " + small.step(0));
        check("floor step above 255 is stored without wrap", wide.step(0) == 300, "step " + wide.step(0));
    }

    private static final class Valley {
        final Lattice grid = new Lattice(32, 26, 8);
        final ErosionState state;
        final FlowRouting routing = new FlowRouting(grid);

        Valley(float elevation, int steps) {
            float[] base = new float[grid.size];
            float[] unit = new float[grid.size];
            byte[] land = new byte[grid.size];
            Arrays.fill(base, elevation);
            Arrays.fill(unit, 1f);
            Arrays.fill(land, (byte) 1);
            state = new ErosionState(grid, base, land, unit, unit, 40.0);
            state.floorRecord = new FloorRecord(grid.size, steps);
            Arrays.fill(routing.receiver, -1);
            Arrays.fill(routing.direction, (byte) -1);
        }

        int at(int x, int z) {
            return z * grid.width + x;
        }

        void west(int x, int z, float area) {
            int i = at(x, z);
            routing.receiver[i] = i - 1;
            routing.direction[i] = 4;
            routing.area[i] = area;
            routing.stack[routing.stackSize++] = i;
        }

        void grade(int row, float datum, float slope) {
            state.makeFixedOutlet(at(0, row), datum);
            state.z0[at(0, row)] = datum;
            for (int x = 1; x < grid.width - 1; x++) state.z[at(x, row)] = datum + slope * x;
        }

        void river(int row, float datum, float slope, float area) {
            grade(row, datum, slope);
            for (int x = 1; x < grid.width - 1; x++) west(x, row, area);
            routing.chunkCount = 1;
            routing.chunkStart[1] = routing.stackSize;
        }

        TerraceClasses classes(double widthCoefficient) {
            ChannelNetwork.Parameters p = new ChannelNetwork.Parameters();
            p.areaChannel = 100.0;
            p.widthCoefficient = widthCoefficient;
            p.wiggle = p.meanderAmplitudeWavelengths = 0.0;
            return ChannelNetwork.extract(state, routing, p, 0.0, 0.0).terraces;
        }

        void floor(int x, int row, int sourceRow, int sourceX, int age, float recorded, float surviving) {
            int i = at(x, row);
            state.flags[i] |= NodeFlags.FLOODPLAIN;
            state.z[i] = surviving;
            state.floorRecord.put(i, recorded, at(sourceX, sourceRow), age);
        }

        void strip(int row, int firstX, int length, int sourceRow, int step, float recorded, float surviving) {
            for (int x = firstX; x < firstX + length; x++) {
                float bank = state.z[at(x, sourceRow)];
                floor(x, row, sourceRow, x, step, bank + recorded, bank + surviving);
            }
        }
    }

    private static ErosionParameters planation(double reach) {
        return ErosionParameters.builder().set("channelWidthCoefficient", "0.016").set("floodplainWidthFactor", "1")
            .set("floodplainWidthVariation", "0").set("floodplainRise", "0").set("bluffMarginNodes", "0")
            .set("alluvialSlope", "0.125").set("lateralPerStep", "0.01").set("reachHeight", Double.toString(reach)).build();
    }

    private static void makeBanks(Valley v, int row, float datum) {
        for (int x = 1; x < v.grid.width - 1; x++) v.state.z[v.at(x, row)] = datum + 0.125f * x + 0.75f;
    }

    private static void flume() {
        Valley v = new Valley(160f, 22);
        v.river(7, 104f, 0.125f, 1_000_000f);
        makeBanks(v, 8, 104f);
        makeBanks(v, 9, 104f);
        int near = v.at(8, 8), far = v.at(8, 9);
        FloorRecord r = v.state.floorRecord;
        LateralPlanation plane = new LateralPlanation(v.grid, true);
        ErosionParameters p = planation(2.0);
        LateralPlanation.Report report = new LateralPlanation.Report();
        float firstHeight;
        try (RowParallel parallel = new RowParallel(1)) {
            for (int s = 1; s <= 10; s++) plane.apply(v.state, v.routing, p, report, parallel, s);
            firstHeight = v.state.z[far];
            check("flume records its actual last planed height", same(r.floorZ[far], firstHeight) && firstHeight > v.state.z[v.at(8, 7)],
                "floor " + r.floorZ[far] + ", surface " + firstHeight);
            check("flume names the source whose ring reached the floor", r.floorSource[far] == v.at(8, 7)
                && r.floorSource[near] == v.at(7, 7), "sources " + r.floorSource[near] + "/" + r.floorSource[far]);
            v.grade(7, 100f, 0.125f);
            makeBanks(v, 8, 100f);
            for (int s = 11; s <= 16; s++) plane.apply(v.state, v.routing, p, report, parallel, s);
            v.grade(7, 96f, 0.125f);
            for (int s = 17; s <= 22; s++) plane.apply(v.state, v.routing, p, report, parallel, s);
        }
        check("flume old floor keeps its last step after a drop", r.step(far) == 10 && same(r.floorZ[far], firstHeight), "step " + r.step(far));
        check("flume revisited floor replaces its old step and height", r.step(near) == 16 && r.floorZ[near] < firstHeight
            && same(r.floorZ[near], v.state.z[near]), "step " + r.step(near) + ", floor " + r.floorZ[near]);
        TerraceClasses c = v.classes(0.016);
        check("two cuts leave a younger lower tread and an older higher tread", level(c, near) == 1 && level(c, far) == 2
            && v.state.z[near] < v.state.z[far], "levels " + level(c, near) + "/" + level(c, far));
    }

    private static void merge() {
        Valley v = new Valley(100f, 4);
        int north = v.at(8, 6), south = v.at(8, 10), floor = v.at(8, 8);
        v.west(8, 10, 1_000_000f);
        v.west(8, 6, 1_000_000f);
        v.routing.chunkCount = 2;
        v.routing.chunkStart[1] = 1;
        v.routing.chunkStart[2] = 2;
        v.state.makeFixedOutlet(south - 1, 99.5f);
        v.state.makeFixedOutlet(north - 1, 99.5f);
        LateralPlanation plane = new LateralPlanation(v.grid, true);
        try (RowParallel parallel = new RowParallel(2)) {
            v.state.z[north] = 99.75f;
            ErosionParameters p = planation(0.5);
            plane.apply(v.state, v.routing, p, new LateralPlanation.Report(), parallel, 1);
            check("overlapping rings name the lowest target across chunks", v.state.floorRecord.floorSource[floor] == north, "");
            v.state.z[north] = 100f;
            plane.apply(v.state, v.routing, p, new LateralPlanation.Report(), parallel, 2);
            check("equal ring targets prefer the lower source index", v.state.floorRecord.floorSource[floor] == north
                && v.state.floorRecord.step(floor) == 2, "");
            v.state.z[north] = 99.75f;
            v.state.z[floor] = 100.75f;
            LateralPlanation.Report knobs = new LateralPlanation.Report();
            plane.apply(v.state, v.routing, p, knobs, parallel, 3);
            check("a filled knob names its lowest contributing source", knobs.knobsFilled > 0 && v.state.floorRecord.step(floor) == 3
                && v.state.floorRecord.floorSource[floor] == north, "knobs " + knobs.knobsFilled);
        }
    }

    private static void forcing() {
        for (boolean additive : new boolean[] {true, false}) {
            Valley v = new Valley(80f, 12);
            int i = v.at(8, 8), source = v.at(8, 7), unwritten = v.at(9, 8);
            FloorRecord record = v.state.floorRecord;
            record.put(i, 85f, source, 9);
            float[] rtf = new float[v.grid.size];
            Arrays.fill(rtf, 120f);
            ErosionParameters p = ErosionParameters.builder().set("upliftAdditive", Boolean.toString(additive)).build();
            ErosionSolver.rescale(v.state, p, rtf, rtf, new boolean[v.grid.size], 0.5, 0.75, new ErosionSolver.Result());
            double expected = additive ? 105.0 : 107.5;
            check((additive ? "additive" : "multiplicative") + " forcing moves only recorded heights with the datum",
                same(record.floorZ[i], expected) && record.step(i) == 9 && record.floorSource[i] == source
                    && record.step(unwritten) == 0 && record.floorZ[unwritten] == 0f, "height " + record.floorZ[i]);
        }
    }

    private static int level(TerraceClasses c, int i) {
        return c.levels == null ? 0 : c.levels[i];
    }

    private static boolean strip(Valley v, TerraceClasses c, int row, int first, int length, int expected) {
        for (int x = first; x < first + length; x++) if (level(c, v.at(x, row)) != expected) return false;
        return true;
    }

    private static void classes() {
        Valley v = new Valley(160f, 30);
        v.river(6, 104f, 0.25f, 144f);
        v.river(12, 96f, 0.25f, 121f);
        v.river(20, 88f, 0.25f, 144f);
        v.strip(8, 2, 3, 6, 25, 2f, 2f);
        v.strip(9, 2, 3, 6, 15, 5f, 5f);
        v.strip(9, 7, 3, 6, 8, 8f, 8f);
        v.strip(8, 7, 3, 6, 26, 6f, 6f);
        v.strip(14, 2, 3, 12, 10, 7f, 7f);
        v.strip(9, 12, 3, 6, 9, 5f, 1.75f);
        v.strip(9, 17, 3, 6, 9, 1.75f, 5f);
        for (int x = 22; x <= 24; x++) {
            float ground = v.state.z[v.at(x, 6)] + 1.75f;
            v.floor(x, 10, 6, 2, 25, ground, ground);
        }
        v.strip(8, 14, 1, 6, 25, 5f, 5f);
        v.strip(8, 26, 2, 6, 25, 5f, 5f);
        v.strip(17, 5, 2, 6, 25, 5f, 5f);
        v.strip(17, 7, 1, 20, 25, 5f, 5f);
        v.strip(17, 11, 2, 20, 25, 5f, 5f);
        v.strip(17, 13, 1, 20, 15, 5f, 5f);
        for (int d = 0; d < 3; d++) v.strip(16 + d, 16 + d, 1, 20, 25, 5f, 5f);
        v.strip(23, 2, 3, 22, 25, 5f, 5f);
        v.strip(23, 8, 3, 20, 25, 5f, 5f);
        v.strip(23, 13, 3, 20, 25, 5f, 5f);
        v.strip(23, 17, 3, 20, 25, 5f, 5f);
        v.strip(23, 22, 3, 20, 25, 5f, 5f);
        for (int d = 0; d < 3; d++) {
            v.state.flags[v.at(8 + d, 23)] |= NodeFlags.LAKE;
            v.state.flags[v.at(13 + d, 23)] |= NodeFlags.LAKE_OUTLET;
            v.state.flags[v.at(17 + d, 23)] |= NodeFlags.BASE;
            v.state.flags[v.at(22 + d, 23)] &= ~NodeFlags.FLOODPLAIN;
            int x = 12 + d;
            float ground = v.state.z[v.at(x, 6)];
            v.floor(x, 6, 20, x, 25, ground, ground);
        }
        TerraceClasses c = v.classes(1.0);
        check("exact width 12 height 2 and age 5 qualify", strip(v, c, 8, 2, 3, 1), "");
        check("third age joins the older class", strip(v, c, 9, 2, 3, 2) && strip(v, c, 9, 7, 3, 2), "");
        check("recently reached floors do not qualify", strip(v, c, 8, 7, 3, 0), "");
        check("river width below 12 rejects its floor", strip(v, c, 14, 2, 3, 0), "");
        check("current surface must clear bank top by two", strip(v, c, 9, 12, 3, 0), "");
        check("recorded floor must clear bank top by two", strip(v, c, 9, 17, 3, 0), "");
        check("bank top is taken at the nearest node of the named river", strip(v, c, 10, 22, 3, 0), "");
        check("one or two connected cells are dropped", strip(v, c, 8, 14, 1, 0) && strip(v, c, 8, 26, 2, 0), "");
        check("adjacent cells from different rivers do not join", strip(v, c, 17, 5, 3, 0), "");
        check("adjacent cells at different levels do not join", strip(v, c, 17, 11, 3, 0), "");
        check("diagonal cells do not count as an axial set", level(c, v.at(16, 16)) == 0 && level(c, v.at(17, 17)) == 0
            && level(c, v.at(18, 18)) == 0, "");
        check("floor with no surviving name is detached", strip(v, c, 23, 2, 3, 0) && c.detachedFloors == 3,
            "detached " + c.detachedFloors);
        check("lake outlet and base do not become terraces", strip(v, c, 23, 8, 3, 0) && strip(v, c, 23, 13, 3, 0)
            && strip(v, c, 23, 17, 3, 0), "");
        check("a current channel is never a terrace", strip(v, c, 6, 12, 3, 0), "");
        check("floor record still needs a present floodplain", strip(v, c, 23, 22, 3, 0), "");
    }

    private static StoredForm form(int lower, int upper, double riser, boolean wet) {
        int width = 32, size = width * width;
        ReadParameters read = new ReadParameters().set("riserWidth", Double.toString(riser));
        StoredForm.Header header = new StoredForm.Header(0.0, 0.0, 12.0, width, width, 40.0, read);
        float[] finalZ = new float[size], laid = new float[size];
        byte[] flags = new byte[size], flags2 = new byte[size], deposit = new byte[size];
        short[] lakes = new short[size];
        int lakeNodes = 0;
        for (int j = 0, i = 0; j < width; j++) {
            for (int x = 0; x < width; x++, i++) {
                boolean low = j >= 5 && j <= 11;
                boolean high = j >= 12 && j <= 18;
                finalZ[i] = (low ? 118f : high ? 130f : 94f) + 0.25f * x;
                flags[i] = StoredForm.OWNED;
                flags2[i] = (byte) (low ? lower : high ? upper : 0);
                if (!wet) continue;
                if (low || high) flags[i] |= StoredForm.FLOODPLAIN;
                if (low) {
                    flags2[i] |= StoredForm.DEPOSIT | StoredForm.RAISED | StoredForm.CORRIDOR;
                    deposit[i] = 8;
                    laid[i] = 1.5f;
                }
                if (j >= 16 && j <= 18 && x >= 21 && x <= 23) {
                    flags[i] = StoredForm.OWNED | StoredForm.LAKE;
                    finalZ[i] = 110f;
                    lakes[i] = 1;
                    lakeNodes++;
                }
                if (j >= 23) {
                    flags[i] = StoredForm.OWNED | StoredForm.OCEAN;
                    finalZ[i] = 36f;
                    flags2[i] = (byte) upper;
                }
            }
        }
        StoredForm.Tile[] tiles = StoredForm.buildTiles(header, new float[size], finalZ, flags, lakes, new byte[size], deposit, flags2, laid);
        float[] lakeLevel = wet ? new float[]{126f} : new float[0];
        int[] lakeCount = wet ? new int[]{lakeNodes} : new int[0];
        ChannelVectors empty = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], lakeLevel, lakeCount, 0.0, 0.0, 1, 1, new int[2], new int[0]);
        StoredForm form = new StoredForm(header, tiles, empty);
        if (!wet) return form;
        GateFixtures.Drawn river = new GateFixtures.Drawn().at(336, 60, 100.0, 12).to(24, 60, 93.5, 12, 4);
        GateFixtures.Drawn oxbow = new GateFixtures.Drawn().at(180, 204, 105.0, 12).to(24, 204, 105.0, 12, 4);
        GateFixtures.Drawn groove = new GateFixtures.Drawn().at(180, 180, 105.0, 12).to(24, 180, 105.0, 12, 4);
        byte[] kind = {ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_OXBOW, ChannelVectors.KIND_PALEOCHANNEL};
        return new StoredForm(header, tiles, RelictFixtures.vectors(form, kind, new int[]{-1, 0, 0}, river, oxbow, groove));
    }

    private static void stored() {
        StoredForm off = form(0, 0, 5, false);
        StoredForm on = form(1, 2, 5, false);
        check("no terrace bits means no second flags or floor payload", off.tiles[0].flags2 == null && off.tiles[0].zFinal == null, "");
        check("terrace bits keep zFinal and stored version 5", on.tiles[0].zFinal != null && on.header.version == 5, "");
        StoredForm.Tile t = form(1, 2, 5, true).tiles[0];
        int q = (8 + StoredForm.APRON_LO) * StoredForm.EDGE + 10 + StoredForm.APRON_LO;
        check("terrace low bits coexist with deposit raised and corridor bits", t.flags2[q] ==
            (StoredForm.DEPOSIT | StoredForm.RAISED | StoredForm.CORRIDOR | 1), "flags2 " + t.flags2[q]);
        check("two terrace runs differing only by class hash differently",
            !ContentHash.of(on).equals(ContentHash.of(form(1, 1, 5, false))), "");
    }

    private static FluvialReader reader(StoredForm form) {
        return new FluvialReader(form.header, form.source(), form.vectors);
    }

    private static BlockSample at(FluvialReader reader, int x, int z, double base) {
        BlockSample out = new BlockSample();
        reader.sample(x, z, base, out);
        return out;
    }

    private static void reader() {
        double gradient = 1.0 / 12.0;
        double low = TerraceRiser.riser(0.5 - 2.5 * gradient, gradient, 5.0);
        double high = TerraceRiser.riser(0.5 + 2.5 * gradient, gradient, 5.0);
        check("riser runs five blocks around the half weight", close(low, 0.0) && close(high, 1.0)
            && close(TerraceRiser.riser(0.5, gradient, 5.0), 0.5)
            && TerraceRiser.riser(0.5 - 2 * gradient, gradient, 5.0) > 0.0
            && TerraceRiser.riser(0.5 + 2 * gradient, gradient, 5.0) < 1.0, "edges " + low + "/" + high);
        FluvialReader a = reader(form(1, 2, 5, false));
        FluvialReader b = reader(form(1, 2, 9, false));
        BlockSample p = at(a, 48, 96, 90.0), q = at(a, 180, 96, 90.0);
        double w0 = 93.0 + 48.0 / 48.0, w1 = 93.0 + 180.0 / 48.0;
        check("treads use their own heights and keep the river grade", close(p.height, 119.0) && close(q.height, 121.75)
            && Math.abs((q.height - p.height) / (w1 - w0) - 1.0) <= 0.2
            && p.landform == BlockSample.TERRACE && q.terraceLevel == 1, "height " + p.height + " to " + q.height);
        double hollow = 0.0;
        for (int x = 48; x <= 180; x++) {
            BlockSample s = at(a, x, 96, 85.0 + 3.0 * Math.sin(x));
            hollow = Math.max(hollow, 118.0 + x / 48.0 - s.height);
        }
        check("tread hollows are at most half a block", hollow <= 0.5, "worst " + hollow);
        check("overlapping level membership changes class at the centre", at(a, 120, 137, 92).terraceLevel == 1
            && at(a, 120, 138, 92).terraceLevel == 2 && at(a, 120, 139, 92).terraceLevel == 2, "");
        double normal = at(a, 120, 223, 92).height, wide = at(b, 120, 223, 92).height;
        check("configured riser width reaches the composed surface", wide > normal, "5 blocks " + normal + ", 9 blocks " + wide);
        FluvialReader wet = reader(form(1, 2, 5, true));
        BlockSample bare = new BlockSample();
        wet.sampleBare(120, 96, 88.0, bare);
        BlockSample laid = at(wet, 120, 96, 88.0);
        check("bare tread removes its own surviving deposit", bare.terraceLevel == 1 && laid.terraceLevel == 1
            && close(laid.height - bare.height, 1.5), "laid " + laid.height + ", bare " + bare.height);
    }

    private static void expectPrecedence(FluvialReader off, FluvialReader on, BlockSample reused, int x, int z,
                                         double base, byte expected, String name) {
        on.sample(120, 96, 88.0, reused);
        boolean fresh = reused.terraceLevel == 1;
        BlockSample original = at(off, x, z, base);
        on.sample(x, z, base, reused);
        check(name, fresh && original.landform == expected && reused.landform == expected && reused.terraceLevel == 0
            && same(original.height, reused.height) && same(original.water, reused.water) && same(original.bed, reused.bed),
            "landform " + original.landform + "/" + reused.landform + ", terrace " + reused.terraceLevel);
    }

    private static void water() {
        FluvialReader off = reader(form(0, 0, 5, true));
        FluvialReader on = reader(form(1, 2, 5, true));
        BlockSample reused = new BlockSample();
        expectPrecedence(off, on, reused, 120, 60, 92.0, BlockSample.CHANNEL, "active channel keeps water and bed");
        expectPrecedence(off, on, reused, 264, 204, 92.0, BlockSample.LAKE, "lake keeps water and bed");
        expectPrecedence(off, on, reused, 120, 204, 92.0, BlockSample.OXBOW, "wet relict keeps water and bed");
        expectPrecedence(off, on, reused, 120, 312, 36.0, BlockSample.SEA, "sea keeps water and bed");
        expectPrecedence(off, on, reused, 120, 67, 92.0, BlockSample.BANK, "bank floor takes precedence");
        expectPrecedence(off, on, reused, 120, 180, 92.0, BlockSample.PALEOCHANNEL, "dry relict groove takes precedence");
        on.sample(120, 96, 88.0, reused);
        boolean onTread = reused.terraceLevel == 1;
        on.sample(-12, 96, 88.0, reused);
        check("outside sample clears the reused class field", onTread && !reused.owned && reused.terraceLevel == 0, "");
    }

    private static void offPin() {
        SyntheticIsland island = new SyntheticIsland(7, GateFixtures.SEA, 3072.0, 3072.0, 2700.0);
        HydrologyInput in = GateFixtures.input(island, 1, false, null, null);
        in.read.set("riserWidth", "9");
        HydrologySolver.Detailed d = HydrologySolver.solveDetailed(in);
        check("terraces off reproduces the pinned flat fixture", GateFixtures.PINNED_ISLAND.equals(d.result.contentHash)
            && d.state.floorRecord == null && d.network.terraces == null
            && d.result.stored.header.read.riserWidth == 5.0, d.result.contentHash);
    }
}
