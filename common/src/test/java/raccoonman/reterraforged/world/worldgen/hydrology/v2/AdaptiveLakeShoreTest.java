package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShore.Verdict;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement.Site;

public class AdaptiveLakeShoreTest {
    private record Point(int x, int z) {}
    private record Start(Point at, int lake, boolean seen, long left) {}
    private record Read(Point at, long left) {}
    private record Member(Point at, int lake, double level, int size, Verdict decision) {}

    private static final class Trace implements SolveControl, AdaptiveLakeShore.Witness {
        final List<Start> starts = new ArrayList<>();
        final List<Read> reads = new ArrayList<>();
        final List<Member> members = new ArrayList<>();
        boolean started;
        int missing;

        @Override public boolean cancelled() { return false; }
        @Override public void progress(String stage, double fraction) {}
        @Override public void begin(FluvialReader reader, AdaptiveLakeShore.LatticeSupport support, long limit) {
            assertFalse(reader.hasRefinedShore());
            assertEquals(80, support.plane(0));
            started = true;
        }
        @Override public void candidate(int x, int z, int lake, boolean seen, long remaining) {
            starts.add(new Start(new Point(x, z), lake, seen, remaining));
        }
        @Override public void request(int x, int z, long remaining) {
            reads.add(new Read(new Point(x, z), remaining));
        }
        @Override public void observed(int x, int z, Site site, BlockSample sample) {
            if (site == null) {
                assertNull(sample);
                missing++;
            }
        }
        @Override public void member(int x, int z, int lake, double plane, int size, Verdict verdict) {
            members.add(new Member(new Point(x, z), lake, plane, size, verdict));
        }
    }

    @Test void planningDoesNotDebitEvenMissingStartsOrMoveTheFirstRefusal() {
        var form = GateFixtures.flatForm(0, new int[]{64, 64, 64, 64}, 72, 80);
        var support = new AdaptiveLakeShore.LatticeSupport() {
            @Override public int lakeAt(int i) { return i == 64 * form.header.width + 64 ? 0 : -1; }
            @Override public boolean holdsDry(int i) { return false; }
            @Override public double plane(int lake) { return 80; }
        };
        var order = List.of(new Point(512, 504), new Point(504, 512), new Point(520, 512), new Point(512, 520));
        var window = new LakeShoreRefinement.Window(504, 504, 17, 17);
        AdaptiveLakeShore.OwnedBase point = (x, z) -> x == 504 ? Double.NaN : 96;
        try (var reader = new FluvialReader(form)) {
            for (int limit : new int[]{4, 3}) {
                var direct = new Trace();
                var batch = new Trace();
                var seeds = new ArrayList<Point>();
                var plan = new AdaptiveLakeShore.SeedPlan() {
                    boolean rendered;
                    @Override public void seed(int x, int z, double plane) {
                        assertTrue(batch.started);
                        assertEquals(80, plane);
                        seeds.add(new Point(x, z));
                    }
                    @Override public void renderSeeds() {
                        assertEquals(order, seeds);
                        assertTrue(batch.reads.isEmpty() && batch.starts.isEmpty());
                        rendered = true;
                    }
                    @Override public double height(int x, int z) {
                        assertTrue(rendered);
                        return point.height(x, z);
                    }
                };
                if (limit == 4) {
                    var a = AdaptiveLakeShore.recoverFromLattice(reader, point, support, window, limit, direct);
                    var b = AdaptiveLakeShore.recoverFromLattice(reader, plan, support, window, limit, batch);
                    assertEquals(a.columns(), b.columns());
                } else {
                    var a = assertThrows(AdaptiveDrainage.Refusal.class,
                        () -> AdaptiveLakeShore.recoverFromLattice(reader, point, support, window, limit, direct));
                    var b = assertThrows(AdaptiveDrainage.Refusal.class,
                        () -> AdaptiveLakeShore.recoverFromLattice(reader, plan, support, window, limit, batch));
                    assertEquals(AdaptiveDrainage.Reason.NODE_LIMIT, b.reason());
                    assertEquals(a.getMessage(), b.getMessage());
                }
                assertEquals(direct.starts, batch.starts);
                assertEquals(direct.reads, batch.reads);
                assertEquals(1, batch.missing);
                assertEquals(4, batch.reads.size());
                for (int i = 0; i < order.size(); i++) assertEquals(new Read(order.get(i), limit - i), batch.reads.get(i));
            }
        }
    }

    /**
     * One synthetic lake, two FULL cores. The first three eligible cells cross x=32.
     * A separate pocket at x=36 has a protected dry bank and an existing wet anchor.
     * Use the production lattice walk and canonical shore encoding in both arms.
     */
    public static byte[] syntheticShore(AdaptiveLakeShore.SeedPlan plan, long limit, SolveControl control) {
        int width = 64, depth = 24, n = width * depth;
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 1, width, depth, 62, new ReadParameters());
        var flags = new byte[n];
        var lake = new short[n];
        var elevation = new float[n];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(elevation, 96);
        int wet = 0;
        for (int i = 0; i < n; i++) {
            int x = i % width, z = i / width;
            if ((z == 9 && x >= 28 && x <= 39) || (x == 35 && (z == 10 || z == 11)) || (x == 36 && z == 11)) {
                flags[i] |= StoredForm.LAKE;
                lake[i] = 1;
                elevation[i] = 72;
                wet++;
            }
        }
        var tiles = StoredForm.buildTiles(header, new float[n], elevation, flags, lake, new byte[n]);
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0],
            new float[0], new int[0], new int[0], new byte[0], new float[]{80}, new int[]{wet},
            0, 0, 1, 1, new int[2], new int[0]);
        var form = new StoredForm(header, tiles, vectors);
        var support = new AdaptiveLakeShore.LatticeSupport() {
            @Override public int lakeAt(int i) { return lake[i] - 1; }
            @Override public double plane(int id) { return vectors.lakeLevel[id]; }
            @Override public boolean holdsDry(int i) {
                int x = i % width;
                return lake[i] == 0 && !(i / width == 10 && (x >= 30 && x <= 32 || x == 36 || x == 38));
            }
        };
        try (var reader = new FluvialReader(form)) {
            var result = AdaptiveLakeShore.recoverFromLattice(reader, plan, support, null, limit, control);
            assertEquals(1, result.size());
            assertEquals(36, result.columns().getFirst().x());
            assertEquals(10, result.columns().getFirst().z());
            return form.withAdaptiveFacts(result, List.of()).adaptiveFacts().encode();
        }
    }

    /**
     * Water around four seeds, one in each of the tiles (0,0), (3,0), (0,3) and (3,3) of 32 blocks. Between two lake nodes
     * the component of tile (0,0) grows into (1,0), (0,1) and (1,1), where no seed lies. The other three close and are certified.
     */
    public static LakeShoreRefinement wanderingShore(AdaptiveLakeShore.SeedPlan plan, long limit, SolveControl control) {
        int width = 17, n = width * width;
        var read = new ReadParameters();
        read.lakeShoreReach = 14;
        read.lakeStrip = 2;
        read.lakeShoreFall = 0;
        var header = new StoredForm.Header(StoredForm.VERSION, -4, -4, 8, width, width, 62, read);
        var flags = new byte[n];
        var lake = new short[n];
        var elevation = new float[n];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(elevation, 96);
        int[][] wet = {{4, 3}, {3, 4}, {13, 1}, {1, 13}, {13, 13}};
        var open = new java.util.BitSet(n);
        for (int[] node : wet) {
            int i = node[1] * width + node[0];
            flags[i] |= StoredForm.LAKE;
            lake[i] = 1;
            elevation[i] = 72;
            if (node[0] == 1 || node[0] == 13) open.set(i + 1);
        }
        for (int row = 4; row <= 5; row++) open.set(row * width + 4, row * width + 6);
        var tiles = StoredForm.buildTiles(header, new float[n], elevation, flags, lake, new byte[n]);
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0],
            new float[0], new int[0], new int[0], new byte[0], new float[]{80}, new int[]{wet.length},
            0, 0, 1, 1, new int[2], new int[0]);
        var support = new AdaptiveLakeShore.LatticeSupport() {
            @Override public int lakeAt(int i) { return lake[i] - 1; }
            @Override public double plane(int id) { return vectors.lakeLevel[id]; }
            @Override public boolean holdsDry(int i) { return lake[i] == 0 && !open.get(i); }
        };
        try (var reader = new FluvialReader(new StoredForm(header, tiles, vectors))) {
            return AdaptiveLakeShore.recoverFromLattice(reader, plan, support, null, limit, control);
        }
    }

    // Controlled support, not a reconstruction of missing historical epoch masks.
    @Test void lateLowerWaterRejectsTheEntireComponentAndRetreatRechecksTheDisk() {
        var form = GateFixtures.flatForm(0, null, 0, 0, "lakeStrip", "2");
        try (var reader = new FluvialReader(form)) {
            for (int lake : new int[]{19, 39}) {
                int left = lake == 19 ? 127 : -1;
                var rejected = new Trace();
                var before = line(reader, rejected, left, lake, 80);
                assertTrue(before.columns().isEmpty());
                assertEquals(3, rejected.members.size());
                for (int i = 0; i < 3; i++) {
                    assertEquals(new Member(new Point(left + i, 0), lake, 80, 3, Verdict.OPEN), rejected.members.get(i));
                }
                assertEquals(List.of(new Start(new Point(left, 0), lake, false, 23),
                    new Start(new Point(left + 2, 0), lake, true, 0)), rejected.starts);
                assertEquals(23, rejected.reads.size());
                assertEquals(23, rejected.reads.stream().map(Read::at).distinct().count());
                assertEquals(List.of(new Point(left, 0), new Point(left + 1, 0), new Point(left - 1, 0),
                    new Point(left, 1), new Point(left, -1)), rejected.reads.stream().limit(5).map(Read::at).toList());
                assertEquals(new Read(new Point(left + 2, 2), 1), rejected.reads.getLast());

                var after = new Trace();
                var wet = line(reader, after, left, lake, 79.5);
                assertEquals(rejected.reads, after.reads);
                assertEquals(3, wet.size());
                for (int i = 0; i < 3; i++) {
                    assertEquals(new Member(new Point(left + i, 0), lake, 79.5, 3, Verdict.CLOSED), after.members.get(i));
                    assertEquals(new LakeShoreRefinement.WetColumn(left + i, 0, 79, 78.5, 79.5, lake), wet.columns().get(i));
                }
            }
        }
    }

    private static LakeShoreRefinement line(FluvialReader reader, Trace trace, int left, int lake, double plane) {
        var survey = new LakeShoreRefinement.Survey(reader, (x, z, cell) -> {
            boolean candidate = x >= left && x <= left + 2 && z == 0;
            boolean anchor = x == left - 1 && z == 0;
            boolean lower = x == left + 2 && z == 2;
            cell.owned = true;
            cell.height = cell.relative = candidate ? 79 : 90;
            cell.lake = anchor ? lake : -1;
            cell.landform = anchor ? BlockSample.LAKE : lower ? BlockSample.CHANNEL : BlockSample.NONE;
            cell.water = anchor ? plane : lower ? 78.75 : Double.NaN;
            return new Site(cell.height, candidate ? lake : -1, false);
        }, 23, trace);
        survey.include(left, 0, lake);
        survey.include(left + 2, 0, lake);
        return survey.finish();
    }
}
