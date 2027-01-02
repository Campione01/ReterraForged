package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** How the lanes share the windows and the rounds of several groups, with invented windows. */
class ValleyGroupsTest {
    private static final int H = 8, WIDTH = 130, MOST_GROUPS = 200;

    /** Strips a window has, and how often each was sampled since it was opened. */
    private static AtomicIntegerArray strips(int radius) { return new AtomicIntegerArray(1 + radius / 40); }

    // Every column of a window is kept and demands something. With its panel such an outcome is larger than the scratch.
    private static int kept(int radius) { return (2 * radius + 1) * (2 * radius + 1); }
    private static long panelBytes(int radius) { return 12L * kept(radius); }
    private static long outcomeBytes(int radius) { return ValleyPanel.Trial.bytes(kept(radius)); }

    /** Groups on flat ground. A lane that works on them reports here. */
    private static class Groups extends ValleyGroups {
        private final List<ValleyGroup> groups = new ArrayList<>();
        private final List<AtomicIntegerArray[]> sampled = new ArrayList<>();
        private final List<AtomicIntegerArray> tried = new ArrayList<>();
        final AtomicIntegerArray rounds = new AtomicIntegerArray(MOST_GROUPS);
        // Trials on a kept panel, and kept panels that were gone when their window came again.
        final AtomicInteger again = new AtomicInteger(), gone = new AtomicInteger();
        private final List<AtomicIntegerArray> stored = new ArrayList<>();
        private final ValleyGradeProjection.Counts stats;

        Groups(ReliefCrew crew, ValleySection section, ValleyGradeProjection.Counts stats) {
            super(crew, section, stats);
            this.stats = stats;
        }

        ValleyGroup add(int... radii) {
            var windows = new ValleyGroup.Window[radii.length];
            for (int j = 0; j < radii.length; j++) {
                var find = new ValleyDiscovery.Find(radii[j], false, false, false, new BitSet(), new int[0], null, null);
                windows[j] = new ValleyGroup.Window(WIDTH * WIDTH / 2 + j, find, 0, WIDTH, H);
            }
            var group = new ValleyGroup(stats, windows);
            groups.add(group);
            sampled.add(new AtomicIntegerArray[radii.length]);
            tried.add(new AtomicIntegerArray(radii.length));
            stored.add(new AtomicIntegerArray(radii.length));
            add(group);
            return group;
        }

        @Override void work(Lane at, Visit visit) {
            int g = groups.indexOf(visit.job.group), radius = visit.window.radius;
            var strips = sampled.get(g);
            enter(g, visit.index, visit.step, at.strip);
            switch (visit.step) {
                case OPEN -> {
                    assertNull(visit.panel, "a kept panel is prepared again");
                    gone.addAndGet(stored.get(g).get(visit.index));
                    strips[visit.index] = strips(radius);
                    visit.strips = visit.missing = strips[visit.index].length();
                }
                case SAMPLE -> assertEquals(1, strips[visit.index].incrementAndGet(at.strip), "a strip twice");
                case NATIVE, COMPOSED -> {
                    var each = strips[visit.index];
                    for (int s = 0; s < each.length(); s++) assertEquals(1, each.get(s), "a strip is missing");
                    visit.bytes = panelBytes(radius);
                    visit.outcome = outcomeBytes(radius);
                }
                case TRY -> {
                    if (visit.panel != null) again.incrementAndGet();
                    else visit.panel = new ValleyPanel(new ValleyWindow(1, stats, SolveControl.NONE), 0);
                    visit.trial = new ValleyPanel.Trial();
                    visit.trial.count = kept(radius);
                }
                case DEMAND -> {
                    int times = tried.get(g).incrementAndGet(visit.index);
                    assertEquals(rounds.get(g) + 1, times, "a window twice in a round");
                }
            }
        }

        @Override boolean enter(Job job, int end, ValleyGroup.Lens lens) {
            int g = groups.indexOf(job.group);
            int round = rounds.get(g) + 1;
            for (int j = 0; j < end; j++) assertEquals(round, tried.get(g).get(j), "entered before its trial");
            return true;
        }

        @Override boolean judge(Job job, ValleyGroup.Lens lens) {
            int g = groups.indexOf(job.group);
            assertTrue(enter(job, job.panels.length, lens));
            for (int j = 0; j < job.panels.length; j++) stored.get(g).set(j, job.panels[j] == null ? 0 : 1);
            return rounds.incrementAndGet(g) < 1 + g % 4;
        }

        /** A lane is about to do this step. */
        void enter(int group, int window, Step step, int strip) {}
    }

    private interface Making { Groups on(ReliefCrew crew, ValleySection section, ValleyGradeProjection.Counts stats); }

    /** Solves the groups on several lanes and looks whether all room comes back. */
    private static Groups solve(int lanes, long room, Making making, int[]... radii) {
        return solve(lanes, room, SolveControl.NONE, making, radii);
    }

    private static Groups solve(int lanes, long room, SolveControl control, Making making, int[]... radii) {
        var ground = new ValleyDiscoveryTest.Plan(0, H, WIDTH, 1, true);
        var stats = new ValleyGradeProjection.Counts();
        var flatGround = ground.inputs();
        var in = stats.inputs = new ValleyGradeProjection.Inputs(flatGround.state(), flatGround.flow(), flatGround.dz(), flatGround.floor(),
            flatGround.flags(), flatGround.extra(), control, flatGround.blocked());
        stats.sections = true;
        stats.groupRoom = room;
        var flat = new TerraceDrainage.ParallelHeightSource() {
            @Override public float height(int x, int z) { return 140; }
            @Override public TerraceDrainage.HeightSource pointSampler() { return this; }
        };
        try (var pool = new RowParallel(lanes)) {
            stats.pool = pool;
            var section = new ValleySection(in.state(), 0, 0, in.dz(), in.floor(), in.flags(), in.extra(), new ReadParameters(), 0);
            var groups = making.on(new ReliefCrew(flat, in.control(), stats), section, stats);
            for (int[] group : radii) groups.add(group);
            groups.run();
            assertEquals(0, stats.workspace.used(), "claimed after the groups");
            return groups;
        }
    }

    /** Whatever the room, more is borrowed only when the largest step does not fit by itself. */
    @Test void everyRoundTriesItsWindowsOnceBeforeItIsJudgedAndTheRoomIsKept() {
        int[][] radii = {{384, 96, 192}, {96, 96}, {192, 192, 192, 384, 192, 192, 192, 192}, {48, 48, 48, 48, 96}, {96},
            {192, 192, 192}, {192, 384, 48, 384}, {384, 384, 96}};
        int again = 0, gone = 0;
        // A wide window takes its time, so that others end beside it.
        Making slow = (crew, section, stats) -> new Groups(crew, section, stats) {
            @Override void enter(int group, int window, Step step, int strip) {
                if (step == Step.NATIVE && radii[group][window] == 384) LockSupport.parkNanos(3_000_000);
            }
        };
        for (int lanes : new int[]{1, 6, 16}) {
            // The rows of an invented group are empty and take 1 KiB.
            long step = lanes * ValleyGroup.Lens.bytes(384, H) + 1024L * radii.length
                + ValleyWindow.bytes(384) + panelBytes(384) + outcomeBytes(384);
            for (long room : new long[]{0, 20L << 20, 48L << 20}) {
                var groups = solve(lanes, room, slow, radii);
                for (int g = 0; g < radii.length; g++) assertEquals(1 + g % 4, groups.rounds.get(g), "group " + g);
                assertTrue(groups.borrowed() <= Math.max(room, step),
                    lanes + " lanes in " + room + " bytes: borrowed " + groups.borrowed() + ", one step takes " + step);
                again += groups.again.get();
                gone += groups.gone.get();
            }
        }
        assertTrue(again > 0 && gone > 0, again + " trials on kept panels, " + gone + " kept panels have given way");
    }

    /** The coordinator, who only waits, can see at any time how far the groups are. Nothing is asked behind them. */
    @Test void theCountOfSettledWindowsRisesWhileTheLanesWorkAndEndsAtItsTotal() {
        class Waiting implements SolveControl, PublicationProgress {
            IntSupplier count;
            int total, last;
            final List<Integer> seen = new ArrayList<>();

            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
            @Override public void publication(Step step, int completed, int total) {}
            @Override public void follow(Step step, IntSupplier completed, int total) {
                assertEquals(Step.GROUPS, step);
                if (completed == null) last = count.getAsInt();
                count = completed;
                this.total = total;
            }

            synchronized void look() { seen.add(count.getAsInt()); }
        }
        int[][] radii = {{384, 96, 192}, {96, 96}, {48, 48, 48}, {192}};
        for (int lanes : new int[]{1, 6}) {
            var coordinator = new Waiting();
            // Without room for panels the windows of later rounds are prepared again, and that does not count twice.
            solve(lanes, 0, coordinator, (crew, section, stats) -> new Groups(crew, section, stats) {
                @Override void enter(int group, int window, Step step, int strip) { coordinator.look(); }
            }, radii);
            assertNull(coordinator.count, "still asked behind the groups");
            assertEquals(2 * 9, coordinator.total);
            assertEquals(coordinator.total, coordinator.last);
            assertEquals(0, coordinator.seen.getFirst());
            for (int i = 1; i < coordinator.seen.size(); i++) assertTrue(coordinator.seen.get(i) >= coordinator.seen.get(i - 1), "the count fell");
            // One lane looks after each window it has prepared. Several may prepare some between two looks.
            assertTrue(coordinator.seen.stream().distinct().count() > (lanes == 1 ? 9 : 2), lanes + " lanes: " + coordinator.seen);
        }
    }

    /** A kept panel leaves the windows at work the room they still claim. Without it none of them could go on. */
    @Test void keptPanelsLeaveTheRoomOfTheWindowsAtWork() {
        int[][] radii = new int[MOST_GROUPS][];
        Arrays.fill(radii, new int[]{192, 192, 192, 192});
        var groups = solve(16, 48L << 20, (crew, section, stats) -> new Groups(crew, section, stats) {
            @Override void enter(int group, int window, Step step, int strip) {
                // The outcomes of the other windows wait for the first one and hold their room.
                if (window == 0 && step == Step.NATIVE) LockSupport.parkNanos(2_000_000);
            }
        }, radii);
        assertEquals(48L << 20, groups.borrowed());
        assertTrue(groups.again.get() > 0, "no panel was kept");
    }

    /** A window is tried again exactly when a changed control changes one of its heights. */
    @Test void aChangedControlReachesTheWindowsWhoseHeightsItChanges() {
        var ground = new ValleyDiscoveryTest.Plan(0, H, WIDTH, 1, true);
        byte[] flags = new byte[WIDTH * WIDTH], extra = new byte[flags.length];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
        var stats = new ValleyGradeProjection.Counts();
        var in = stats.inputs = new ValleyGradeProjection.Inputs(ground.state, ground.flow, new float[flags.length],
            ground.state.z, flags, extra, SolveControl.NONE, new BitSet());
        stats.sections = true;
        var section = new ValleySection(in.state(), 0, 0, in.dz(), in.floor(), flags, extra, new ReadParameters(), 0);
        int control = WIDTH / 2 * WIDTH + WIDTH / 2, span = 5;
        var windows = new ArrayList<ValleyGroup.Window>();
        // Two radii, so that the edge lies in a different place between two controls.
        for (int radius : new int[]{17, 20}) {
            for (int z = -span; z <= span; z++) {
                for (int x = -span; x <= span; x++) {
                    var find = new ValleyDiscovery.Find(radius, false, false, false, new BitSet(), new int[0], null, null);
                    windows.add(new ValleyGroup.Window(control + z * WIDTH + x, find, 0, WIDTH, H));
                }
            }
        }
        var group = new ValleyGroup(stats, windows.toArray(ValleyGroup.Window[]::new));
        group.rows = new ValleyRows(new int[]{control}, new double[]{4});
        group.rows.grow(1);
        for (int j = 0; j < windows.size(); j++) group.tried(j, new ValleyPanel.Trial(), 0);
        group.rows.open();
        group.rows.add(0, 1, false);
        group.rows.close(1, 2, 1);
        group.rows.merge();
        assertTrue(group.next(SolveControl.NONE), "the demand raises the control");
        assertEquals(1 / ValleyRows.UNIT, group.rows.ticks[0]);
        var lens = new ValleyGroup.Lens(section, in, 20);
        int reached = 0;
        for (int j = 0; j < windows.size(); j++) {
            var window = windows.get(j);
            lens.aim(window, group.rows);
            boolean changes = false;
            for (int p = 0; p < (2 * window.radius + 1) * (2 * window.radius + 1); p++) {
                int x = window.x(p), z = window.z(p);
                changes |= lens.section.sample(x, z, null) != section.sample(x, z, null);
            }
            assertEquals(changes, group.wanted(j), "window " + j);
            if (changes) reached++;
        }
        assertTrue(reached > 0 && reached < windows.size(), reached + " windows reached");
    }

    /** Two windows of one group and two groups are at work at the same time. */
    @Test void lanesShareAGroupAndTheGroups() {
        var windows = new CyclicBarrier(2);
        var both = new CyclicBarrier(2);
        solve(2, 48L << 20, (crew, section, stats) -> new Groups(crew, section, stats) {
            @Override void enter(int group, int window, Step step, int strip) {
                if (step == Step.TRY && rounds.get(group) == 0) meet(group == 0 ? windows : both);
            }
        }, new int[]{96, 96}, new int[]{48}, new int[]{48});
    }

    /** Waits until all others are here too. */
    static void meet(CyclicBarrier others) {
        try {
            others.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException | BrokenBarrierException | TimeoutException alone) {
            throw new AssertionError("a lane is missing", alone);
        }
    }

    /** A window fails while another lane enters the outcome of an earlier one. The group ends only when both are done. */
    @Test void aGroupThatFailsWaitsForTheLaneThatEntersItsOutcomes() {
        var entering = new CountDownLatch(1);
        var failing = new CountDownLatch(1);
        var kept = new ArrayList<ValleyGroup>();
        solve(2, 48L << 20, (crew, section, stats) -> new Groups(crew, section, stats) {
            @Override ValleyGroup add(int... radii) {
                kept.add(super.add(radii));
                return kept.getLast();
            }

            @Override void enter(int group, int window, Step step, int strip) {
                if (window != 1 || step != Step.NATIVE) return;
                await(entering, "nobody enters the first outcome before the last trial");
                failing.countDown();
                throw new IllegalStateException("window 1");
            }

            @Override boolean enter(Job job, int end, ValleyGroup.Lens lens) {
                entering.countDown();
                await(failing, "the other window has not failed");
                // Long enough for the other lane to leave its window.
                LockSupport.parkNanos(20_000_000);
                assertNotNull(job.group.rows, "closed while a lane was at work on it");
                return super.enter(job, end, lens);
            }
        }, new int[]{96, 96});
        assertEquals("window 1", kept.getFirst().failure.getMessage());
    }

    private static void await(CountDownLatch other, String missing) {
        try {
            assertTrue(other.await(30, TimeUnit.SECONDS), missing);
        } catch (InterruptedException stop) {
            throw new AssertionError(stop);
        }
    }

    /** A later window fails first, but the group keeps the failure a loop over its windows would have met. */
    @Test void theFirstWindowThatFailsCounts() {
        var later = new CountDownLatch(1);
        var kept = new ArrayList<ValleyGroup>();
        var groups = solve(4, 48L << 20, (crew, section, stats) -> new Groups(crew, section, stats) {
            @Override ValleyGroup add(int... radii) {
                kept.add(super.add(radii));
                return kept.getLast();
            }

            @Override void enter(int group, int window, Step step, int strip) {
                if (group > 0 || step != Step.SAMPLE || window == 0 || window == 1 && strip == 0) return;
                if (window == 2) later.countDown();
                else await(later, "the last window is not at work");
                throw new IllegalStateException("window " + window + " strip " + strip);
            }
        }, new int[]{96, 96, 96}, new int[]{96, 48});
        assertEquals("window 1 strip 1", kept.getFirst().failure.getMessage());
        assertEquals(0, groups.rounds.get(0));
        assertNull(kept.getLast().failure);
        assertEquals(2, groups.rounds.get(1));
    }
}
