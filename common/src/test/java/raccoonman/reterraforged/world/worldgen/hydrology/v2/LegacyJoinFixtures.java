package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Map;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCases.Terrain;

/** Synthetic checks of block-base streaming and the join's fill of new dry closures. */
public final class LegacyJoinFixtures {
    private static final int X = 42, Z = 42;
    private static int passed, failed;

    public static void main(String[] args) {
        test("bulk frame retains the shared-edge spill height", LegacyJoinFixtures::sharedEdge);
        test("wet spill starts at the water surface", LegacyJoinFixtures::wetSurface);
        test("flood carries the fractional saddle crest", LegacyJoinFixtures::fractionalCrest);
        test("equal crests fill to the lower rim without a raster choice", LegacyJoinFixtures::equalCrests);
        test("reference spill distinguishes a new closure from an old one", LegacyJoinFixtures::referenceSpill);
        test("a raised outlet fills every column it closes", LegacyJoinFixtures::raisedOutlet);
        test("an old hollow inside a new closure fills with it", LegacyJoinFixtures::enclosedHollow);
        System.out.printf("%d passed, %d failed%n", passed, failed);
        if (failed != 0) System.exit(1);
    }

    private static void sharedEdge() {
        int baseX = 53, baseZ = -77;
        int x0 = baseX + 512 + 500, z0 = baseZ - 512 + 24;
        int width = 13, height = 9;
        int pitX = x0 + width - 2, pitZ = z0 + 4;
        int cells = StoredForm.EDGE * StoredForm.EDGE;
        var flags = new byte[cells];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var dz = new short[cells];
        int apron = StoredForm.APRON_LO;
        // At an integer node the cubic centre weight is 2/3 and the neighbour weight is 1/6.
        // A -9 block coefficient gives the centre height 12 and its far-edge neighbour height 15.
        dz[(pitZ - z0 + apron) * StoredForm.EDGE + pitX - x0 + apron] = -9 * 32;
        var read = new ReadParameters();
        var header = new StoredForm.Header(x0, z0, 1, width, height, 0, read);
        var vectors = emptyVectors();
        var before = new StoredForm(header, new StoredForm.Tile[]{
            new StoredForm.Tile(0, 0, new short[cells], null, flags, null)
        }, vectors);
        var after = new StoredForm(header, new StoredForm.Tile[]{
            new StoredForm.Tile(0, 0, dz, null, flags, null)
        }, vectors);
        var source = new TerraceDrainage.BlockBase(baseX, baseZ, (x, z) ->
            x >= x0 && x < x0 + width && z >= z0 && z < z0 + height ? 16.0f : Float.NaN);
        var elevations = new float[width * height];
        var kind = new byte[elevations.length];
        var owned = new byte[elevations.length];
        var driver = new float[elevations.length];
        Arrays.fill(elevations, 16.0f);
        Arrays.fill(kind, HydrologyInput.LAND);
        Arrays.fill(owned, (byte) 1);
        Arrays.fill(driver, 1.0f);
        var input = new HydrologyInput(x0, z0, 1, width, height, 0, elevations, kind, owned, driver, driver,
            ErosionParameters.builder().build(), new ChannelNetwork.Parameters(), read, SolveControl.NONE).withBlockBase(source);

        var formed = new FluvialReader(header, after.source(), vectors);
        var sample = new BlockSample();
        formed.sample(pitX, pitZ, 16, sample);
        need(sample.owned && sample.height == 12.0, "the unjoined interior column is 12");
        formed.sample(pitX + 1, pitZ, 16, sample);
        need(sample.owned && sample.height == 15.0, "the shared edge is 15");
        var joined = DrainageJoins.certify(before, after, input);
        var reader = new FluvialReader(joined.header, joined.source(), joined.vectors);
        reader.sample(pitX, pitZ, 16, sample);
        need(sample.owned && sample.absolute && sample.height == 15.0,
            "packed join should lift the translated interior column to 15, got " + sample.height);
        var joins = joined.header.drainageJoins;
        need(joins != null && joins.dryLifts == 1 && joins.dryCuts == 0 && joins.outlets == 0,
            "the sole finishing change is the lift beside the shared edge");
    }

    private static ChannelVectors emptyVectors() {
        float[] f = new float[0];
        int[] i = new int[0];
        return ChannelVectors.of(new int[]{0}, f, f, f, f, f, i, i, new byte[0], f, i,
            0, 0, 1, 1, new int[2], i);
    }

    private static void wetSurface() {
        var c = new Case();
        c.dry(0, 0, 13, 7);
        c.wet(1, 0, 2, 12.5f, 12.5f);
        c.expect(Map.of(key(0, 0), 12.5), 0);
    }

    private static void fractionalCrest() {
        var c = new Case();
        c.dry(0, 0, 16.5f, 10);
        c.dry(1, 0, 15.25f, 15.25f);
        c.wet(2, 0, 3, 6.25f, 6.25f);
        c.expect(Map.of(key(0, 0), 15.25), 0);
    }

    private static void equalCrests() {
        var c = new Case();
        c.dry(0, 0, 13, 13);
        c.dry(0, -1, 11, 17);
        c.dry(0, 1, 11, 18);
        c.wet(0, -2, 4, 8, 8);
        c.wet(0, 2, 4, 8, 8);
        // Both reference rims spill at 11. The join cuts neither: the hollow fills to the lower formed rim.
        c.expect(Map.of(key(0, 0), 17.0), 0);
        // The stage that lifted the rims retracts the one that needs the smaller retraction.
        var caps = SpillCases.caps(c.old, c.formed, null, 0.5f);
        need(caps.limits().equals(Map.of(key(0, -1), 13.0f)), "the 17-block rim retracts to 13, got " + caps.limits());
    }

    private static void referenceSpill() {
        var c = new Case();
        c.dry(-2, 0, 13, 10);
        c.dry(2, 0, 10, 10);
        c.wet(-2, -1, 3, 8, 14);
        c.wet(2, -1, 3, 14, 14);
        // Both formed hollows spill at 14. The western hollow was open at 13 before shaping.
        c.expect(Map.of(key(-2, 0), 14.0), 0);
    }

    private static void raisedOutlet() {
        var c = new Case();
        c.dry(-2, 0, 15, 15);
        c.dry(-1, 0, 14, 14);
        c.dry(0, 0, 11.5f, 18);
        c.dry(1, 0, 10, 10);
        c.wet(2, 0, 4, 9, 9);
        c.expect(Map.of(key(-2, 0), 18.0, key(-1, 0), 18.0), 0);
    }

    private static void enclosedHollow() {
        var c = new Case();
        // An old hollow, one block deep behind a 12-block lip, in a corridor whose outlet rises to 16.
        c.dry(-3, 0, 11, 11);
        c.dry(-2, 0, 12, 12);
        c.dry(-1, 0, 12, 12);
        c.dry(0, 0, 11, 16);
        c.wet(1, 0, 4, 9, 9);
        c.expect(Map.of(key(-3, 0), 16.0, key(-2, 0), 16.0, key(-1, 0), 16.0), 1);
        // A rise of half a block or less leaves the old hollow as it was.
        var shallow = new Case();
        shallow.dry(-3, 0, 11, 11);
        shallow.dry(-2, 0, 12, 12);
        shallow.dry(-1, 0, 11.75f, 11.75f);
        shallow.dry(0, 0, 11, 12.5f);
        shallow.wet(1, 0, 4, 9, 9);
        // The column at 12 lies half a block below the level of the new closure beside it: its margin.
        shallow.expect(Map.of(key(-1, 0), 12.5, key(-2, 0), 12.5), 0);
    }

    /** High owned ground with a witness around the centre. */
    private static final class Case {
        final Terrain old = new Terrain(new RegionalSpill.Grid(0, 0, 512, 1, 1), 30), formed = old.copy();

        void dry(int x, int z, float before, float after) {
            old.dry(old.at(X + x, Z + z), before);
            formed.dry(formed.at(X + x, Z + z), after);
        }

        void wet(int x, int z, float bed, float before, float after) {
            old.wet(old.at(X + x, Z + z), bed, before);
            formed.wet(formed.at(X + x, Z + z), bed, after);
        }

        void expect(Map<Long, Double> heights, int deepened) {
            var plan = SpillCases.plan(old, formed, null, 1);
            need(plan.heights().equals(heights) && plan.deepened() == deepened,
                "expected " + heights + " with " + deepened + " deepened, got " + plan.heights() + " with " + plan.deepened());
            float[] before = SpillCases.oracle(old);
            int[] residual = SpillCases.residual(old, before, formed.with(plan.heights()));
            need(residual[0] == 0 && residual[1] == 0, "the fill leaves a new or deepened closure");
        }
    }

    private static long key(int x, int z) {
        return DrainageJoins.key(X + x, Z + z);
    }

    private static void test(String name, Runnable action) {
        try {
            action.run();
            passed++;
            System.out.println("PASS " + name);
        } catch (AssertionError failure) {
            failed++;
            System.out.println("FAIL " + name + "  [" + failure.getMessage() + "]");
        }
    }

    private static void need(boolean ok, String claim) {
        if (!ok) throw new AssertionError(claim);
    }
}
