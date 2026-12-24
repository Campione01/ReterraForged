package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Map;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCases.Terrain;

public final class JoinFixtures {
    private static int passed, failed;

    public static void main(String[] args) {
        test("restored rim keeps tributary grade", JoinFixtures::throughRim);
        test("fresh hollow reaches its escape level", JoinFixtures::escapeLevel);
        test("join-free tile reader identity", JoinFixtures::tileIdentity);
        System.out.printf("%d passed, %d failed%n", passed, failed);
        if (failed != 0) System.exit(1);
    }

    private static void test(String name, Runnable test) {
        try {
            test.run();
            passed++;
            System.out.println("PASS " + name);
        } catch (Throwable failure) {
            failed++;
            System.out.println("FAIL " + name + " [" + failure + "]");
        }
    }

    private static Terrain flat(float level) {
        return new Terrain(new RegionalSpill.Grid(0, 0, 512, 1, 1), level);
    }

    /**
     * A rise-only stage lifts the rim on the old tributary route from 11 to 17. The stage keeps the route
     * open at the hollow's own floor. Left alone, the join fills the hollow to the rim and cuts nothing.
     */
    private static void throughRim() {
        var old = flat(20);
        int source = old.at(42, 42), rim = source + 1, toe = source + 2, river = source + 3;
        old.dry(source, 13);
        old.dry(rim, 11);
        old.dry(toe, 9);
        old.wet(river, 9, 8);
        var formed = old.copy();
        formed.dry(rim, 17);
        var caps = SpillCases.caps(old, formed, null, 0.5f);
        need(caps.limits().equals(Map.of(DrainageJoins.key(43, 42), 13.0f)) && caps.retained() == 1 && caps.unresolved() == 0,
            "the lifted rim retracts to the hollow's floor at 13, got " + caps.limits());
        var plan = SpillCases.plan(old, formed, null, 1);
        need(plan.heights().equals(Map.of(DrainageJoins.key(42, 42), 17.0)) && plan.fresh() == 1,
            "the unretracted hollow fills to the rim at 17, got " + plan.heights());
        var capped = formed.copy();
        capped.dry(rim, 13);
        need(SpillCases.plan(old, capped, null, 1).heights().isEmpty(), "the retracted rim leaves no fill");
    }

    private static void escapeLevel() {
        var old = flat(16);
        var formed = old.copy();
        formed.dry(formed.at(90, 170), 10);
        var plan = SpillCases.plan(old, formed, null, 1);
        need(plan.heights().equals(Map.of(DrainageJoins.key(90, 170), 16.0)) && plan.fresh() == 1 && plan.deepened() == 0,
            "six blocks to the escape grade, got " + plan.heights());
    }

    private static void tileIdentity() {
        var header = new StoredForm.Header(0, 0, 1, 256, 128, 62, new ReadParameters());
        int n = StoredForm.EDGE * StoredForm.EDGE;
        var flags = new byte[n];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var west = new StoredForm.Tile(0, 0, new short[n], null, flags, null);
        var east = new StoredForm.Tile(1, 0, new short[n], null, flags, null);
        float[] f = new float[0];
        int[] i = new int[0];
        var vectors = ChannelVectors.of(new int[]{0}, f, f, f, f, f, i, i, new byte[0], f, i,
            0, 0, 1, 1, new int[2], i);
        var before = new StoredForm(header, new StoredForm.Tile[]{west, east}, vectors);
        var packed = DrainageTile.pack(before, Map.of(DrainageJoins.key(48, 64), 74.0));
        var after = new StoredForm(header, packed, vectors);
        need(packed[0] != west && packed[0].joins != null && packed[1] == east && east.joins == null, "pack one tile");
        var a = new BlockSample();
        var b = new BlockSample();
        var unchanged = new FluvialReader(header, before.source(), vectors);
        var reader = new FluvialReader(header, after.source(), vectors);
        unchanged.sample(192, 64, 80, a);
        reader.sample(192, 64, 80, b);
        need(a.owned && a.height == 80 && b.height == 80 && a.owned == b.owned && a.absolute == b.absolute
            && a.landform == b.landform && equal(a.water,b.water) && equal(a.bed,b.bed)
            && equal(a.relative,b.relative) && equal(a.floor,b.floor) && equal(a.correction,b.correction), "untouched tile sample");
        reader.sample(48, 64, 80, b);
        need(b.height == 74 && b.correction == -6 && b.absolute && Double.isNaN(b.water), "joined dry sample");
    }

    private static boolean equal(double a, double b) {
        return Double.doubleToLongBits(a) == Double.doubleToLongBits(b);
    }

    private static void need(boolean ok, String claim) {
        if (!ok) throw new AssertionError(claim);
    }
}
