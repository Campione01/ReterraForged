package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.IntConsumer;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;

import static org.junit.jupiter.api.Assertions.*;

/** The section stage of one compile, with the finiteness reads in order against the same reads answered out of order. */
public class SectionRaysTest {
    private static final int SIDE = 128;
    private static final Round6Contracts.Quantizer LEVELS = new Round6Contracts.Quantizer() {
        @Override public int solidTopY(double ground) { return (int) Math.floor(ground); }
        @Override public int waterTopY(double water) { return (int) Math.floor(water); }
    };

    private record Outcome(List<BlockFacts.Column> columns, String refusal) {}

    @Test
    void provedRowsKeepExtentsAndEveryOtherReadKeepsItsPlace() {
        var sequential = new Survey(Set.of(), null);
        var expected = compile(sequential, SolveControl.NONE);
        assertNull(expected.refusal);
        var sections = expected.columns.stream().filter(c -> c.section() != null).toList();
        assertTrue(sections.size() > 40, "sections " + sections.size());
        assertTrue(sections.stream().mapToDouble(c -> c.section().leftExtent()).distinct().count() > 5);
        assertTrue(sequential.reads.stream().anyMatch(SectionRaysTest::gap), "a ray must stop at a gap");
        for (int threads : new int[]{1, 16}) {
            try (var rows = new RowParallel(threads)) {
                var survey = new Survey(Set.of(), rows);
                assertEquals(expected, compile(survey, SolveControl.NONE));
                assertTrue(survey.proved > 0 && !survey.reads.isEmpty());
                assertEquals(sequential.reads.size(), survey.proved + survey.reads.size());
                assertInOrder(sequential.reads, survey.reads);
                assertEquals(1, survey.closed);
            }
        }
    }

    @Test
    void theFirstRefusalInStationOrderWins() {
        var all = new Survey(Set.of(), null);
        compile(all, SolveControl.NONE);
        int size = all.reads.size();
        // Both columns are refused, and the later one is met first by the workers that start behind it.
        for (var refused : List.of(Set.of(all.reads.get(size / 3), all.reads.get(2 * size / 3)), Set.of(all.reads.getLast()))) {
            var sequential = new Survey(refused, null);
            var expected = compile(sequential, SolveControl.NONE);
            assertNotNull(expected.refusal);
            for (int threads : new int[]{1, 16}) {
                try (var rows = new RowParallel(threads)) {
                    var survey = new Survey(refused, rows);
                    assertEquals(expected, compile(survey, SolveControl.NONE));
                    assertEquals(sequential.reads.getLast(), survey.reads.getLast());
                    assertInOrder(sequential.reads, survey.reads);
                    assertEquals(1, survey.closed);
                }
            }
        }
    }

    @Test
    void aCancelledSolveStopsAndReturnsTheEvidence() {
        for (int threads : new int[]{1, 16}) {
            try (var rows = new RowParallel(threads)) {
                var survey = new Survey(Set.of(), rows);
                var control = new SolveControl() {
                    @Override public boolean cancelled() { return survey.settled > 0; }
                    @Override public void progress(String stage, double fraction) {}
                };
                assertThrows(CancellationException.class, () -> compile(survey, control));
                assertEquals(1, survey.closed);
            }
        }
    }

    @Test
    void aBlockWithoutStorageIsWalkedInOrder() {
        var sequential = new Survey(Set.of(), null);
        var expected = compile(sequential, SolveControl.NONE);
        try (var rows = new RowParallel(4)) {
            var survey = new Survey(Set.of(), rows);
            survey.ready = false;
            assertEquals(expected, compile(survey, SolveControl.NONE));
            assertEquals(sequential.reads, survey.reads);
            assertEquals(1, survey.closed);
        }
    }

    @Test
    void anOrderedReadThatNeedsTheRoomEndsTheEvidenceAndTheRestIsWalkedInOrder() {
        var sequential = new Survey(Set.of(), null);
        var expected = compile(sequential, SolveControl.NONE);
        try (var rows = new RowParallel(4)) {
            var whole = new Survey(Set.of(), rows);
            compile(whole, SolveControl.NONE);
            for (int read : new int[]{1, whole.reads.size() / 2, whole.reads.size()}) {
                var survey = new Survey(Set.of(), rows);
                survey.withdrawAt = read;
                assertEquals(expected, compile(survey, SolveControl.NONE));
                assertEquals(1, survey.closed);
                assertInOrder(sequential.reads, survey.reads);
                var rest = survey.reads.subList(read - 1, survey.reads.size());
                int all = sequential.reads.size();
                assertEquals(sequential.reads.subList(all - rest.size(), all), rest, "every read from the withdrawal on");
                if (read < whole.reads.size()) assertTrue(survey.reads.size() > whole.reads.size());
            }
        }
    }

    /** The reader of an owned 128-block square around the origin with one certified lake column. */
    public static FluvialReader lakeShoreReader(int x, int z) {
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        var channels = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0],
            new float[0], new int[0], new int[0], new byte[0], new float[]{76}, new int[]{1}, -64, -64, 4, 4, new int[17], new int[0]);
        var form = new StoredForm(new StoredForm.Header(StoredForm.VERSION, -64, -64, 1, 128, 128, 63, new ReadParameters()),
            new StoredForm.Tile[]{tile}, channels);
        return new FluvialReader(form.withAdaptiveFacts(
            new LakeShoreRefinement(List.of(new LakeShoreRefinement.WetColumn(x, z, 75, 74, 76, 0))), List.of()));
    }

    /**
     * The published columns of the fixture. Without rows every section is measured in order. Otherwise the watch gets 1 when
     * a worker enters a row and -1 when it leaves it.
     */
    public static List<BlockFacts.Column> columns(RowParallel rows, SolveControl control, IntConsumer watch) {
        var survey = new Survey(Set.of(), rows);
        survey.watch = watch;
        var outcome = compile(survey, control);
        assertNull(outcome.refusal);
        return outcome.columns;
    }

    private static void assertInOrder(List<Long> all, List<Long> some) {
        int at = 0;
        for (long key : some) {
            while (at < all.size() && all.get(at) != key) at++;
            assertTrue(at++ < all.size(), "extra or displaced read at " + BlockWindow.x(key) + ", " + BlockWindow.z(key));
        }
    }

    private static boolean gap(long key) {
        return Math.floorMod(BlockWindow.x(key) * 31 + BlockWindow.z(key) * 17, 97) == 0;
    }

    private static final class Survey implements PublicationSurvey {
        final Set<Long> refused;
        final RowParallel rows;
        final List<Long> reads = new ArrayList<>();
        IntConsumer watch = ignored -> {};
        boolean ready = true;
        /** The number of the ordered read that takes the evidence back. */
        int withdrawAt;
        private Evidence open;
        private Runnable withdrawn;
        long proved;
        int closed;
        volatile int settled;

        Survey(Set<Long> refused, RowParallel rows) {
            this.refused = refused;
            this.rows = rows;
        }

        @Override public double height(int x, int z) { return 96; }
        @Override public boolean reserve(long bytes) { return true; }
        @Override public void request(int x, int z) {}
        @Override public void prepare() {}
        @Override public void stage(String name) {}

        @Override public boolean finiteHeight(int x, int z) {
            long key = BlockWindow.key(x, z);
            reads.add(key);
            if (reads.size() == withdrawAt) {
                withdrawn.run();
                open.close();
            }
            if (refused.contains(key)) throw new IllegalStateException("refused at " + x + ", " + z);
            return !gap(key);
        }

        @Override public RayEvidence rayEvidence(long fixedBytes, long laneBytes, Runnable withdrawn) {
            assertTrue(fixedBytes > 0 && laneBytes > 0);
            this.withdrawn = withdrawn;
            return open = rows == null ? null : new Evidence();
        }

        private final class Evidence implements RayEvidence {
            final Set<Long> known = new HashSet<>();
            final List<Set<Long>> demand = new ArrayList<>();
            final long[] row = new long[rows.threads()], finished = new long[rows.threads()];
            final AtomicReferenceArray<Thread> holders = new AtomicReferenceArray<>(rows.threads());

            Evidence() { for (int i = 0; i < rows.threads(); i++) demand.add(new HashSet<>()); }
            @Override public RowParallel rows() { return rows; }
            @Override public int lanes() { return rows.threads(); }
            @Override public boolean ready() {
                assertEquals(0, closed);
                return ready;
            }

            @Override public Finite probe(int lane, int x, int z) {
                assertEquals(0, closed);
                if (holders.compareAndSet(lane, null, Thread.currentThread())) watch.accept(1);
                assertSame(Thread.currentThread(), holders.get(lane), "a lane serves one worker at a time");
                long key = BlockWindow.key(x, z);
                if (!known.contains(key)) {
                    demand.get(lane).add(key);
                    return Finite.UNKNOWN;
                }
                int place = Math.floorMod(x * 7 + z * 13, 211);
                // A worker's failure belongs to the ordered walk of the same row.
                if (place == 0) throw new IllegalStateException("speculative");
                if (place < 3 || gap(key) || refused.contains(key)) return Finite.UNPROVEN;
                row[lane]++;
                return Finite.PROVED;
            }

            @Override public void row(int lane, boolean complete) {
                if (holders.getAndSet(lane, null) != null) watch.accept(-1);
                if (complete) finished[lane] += row[lane];
                row[lane] = 0;
            }

            @Override public void settle() {
                for (var lane : demand) {
                    known.addAll(lane);
                    lane.clear();
                }
                settled++;
            }

            @Override public void close() {
                closed++;
                proved = Arrays.stream(finished).sum();
            }
        }
    }

    private static Outcome compile(Survey survey, SolveControl control) {
        try {
            return new Outcome(columns(survey, control), null);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (IllegalStateException refusal) {
            return new Outcome(null, refusal.getMessage());
        }
    }

    static List<BlockFacts.Column> columns(PublicationSurvey survey, SolveControl control) {
        var lattice = new Lattice(SIDE, SIDE, 1);
        float[] heights = new float[lattice.size];
        byte[] land = new byte[lattice.size];
        Arrays.fill(heights, 96);
        Arrays.fill(land, (byte) 1);
        var state = new ErosionState(lattice, heights, land, heights, heights, 63);
        return BlockCompositionAssembly.compile(form(), state, survey, LEVELS, control).facts().columns();
    }

    /** One reach with a bend. Two of its own valley runs overlap there, under a wider run of another reach. */
    private static StoredForm form() {
        var read = new ReadParameters();
        read.c4Hydraulics = true;
        read.sideReach = 0;
        read.freeboard = 2;
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 1, SIDE, SIDE, 63, read);
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        byte[] cover = new byte[flags.length];
        Arrays.fill(cover, (byte) 8);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null, null, cover, null);
        float[] x = {24, 70, 104}, z = {40, 40, 74};
        int cells = SIDE / ChannelVectors.INDEX_CELL;
        int[] starts = new int[cells * cells + 1], segments = new int[2 * cells * cells];
        for (int i = 0; i < cells * cells; i++) {
            starts[i + 1] = 2 * (i + 1);
            segments[2 * i + 1] = 1;
        }
        var vectors = ChannelVectors.of(new int[]{0, 3}, x, z, new float[]{80, 80, 80}, new float[]{4, 4, 4},
            new float[]{1, 1, 1}, new int[]{1}, new int[]{-1}, new byte[]{ChannelVectors.END_JOIN}, new float[0], new int[0],
            0, 0, cells, cells, starts, segments);
        double bend = 46, end = bend + Math.hypot(34, 34);
        var active = List.of(new LandformFacts.ActivePiece(0, 0, 0, 0, 0, 0, 1, 0, bend),
            new LandformFacts.ActivePiece(0, 0, 0, 0, 1, 0, 1, bend, end));
        var runs = List.of(new LandformFacts.ValleyRun(0, 0, 0, 0, bend, Round6Contracts.Valley.CANYON),
            new LandformFacts.ValleyRun(1, 0, 0, bend, end, Round6Contracts.Valley.CANYON),
            new LandformFacts.ValleyRun(2, 3, 0, 0, end, Round6Contracts.Valley.CANYON));
        var entries = List.of(
            new PointMembershipIndex.Entry(Membership.VALLEY, 0, 0, new PointMembershipIndex.Band(x[0], z[0], x[1], z[1], 12, 20)),
            new PointMembershipIndex.Entry(Membership.VALLEY, 1, 0, new PointMembershipIndex.Band(x[1], z[1], x[2], z[2], 20, 9)),
            new PointMembershipIndex.Entry(Membership.VALLEY, 2, 0, new PointMembershipIndex.Band(x[0], z[0], x[2], z[2], 30, 30)));
        return new StoredForm(header, new StoredForm.Tile[]{tile}, vectors)
            .withLandformFacts(LandformFacts.of(List.of(), runs, entries, active));
    }
}
