package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Which seeds get a window of their own, with invented windows, against a plain loop over the seeds. */
class ValleyDiscoveryTest {
    private static final int WIDEST = ValleyDiscovery.MAX_RADIUS, STEPS = ValleyDiscovery.Step.values().length;

    /** What the search of one seed finds with one radius. At the failing step it throws instead. */
    private record Window(boolean proven, boolean cut, boolean deep, BitSet hot, int[] cells, int failing) {}

    @Test void inventedWindowsAreDecidedAsInALoop() {
        int covered = 0, failed = 0, known = 0;
        for (long seed = 0; seed < 60; seed++) {
            var plan = Plan.random(seed);
            var expected = plan.loop(null);
            assertEquals(expected, plan.search(8, null), "seed " + seed);
            covered += (int) expected.stream().filter("covered"::equals).count();
            if (expected.getLast() instanceof String text && !text.equals("covered")) failed++;
            // The memo knows its windows from the beginning, so many of them are found before their predecessors.
            var memo = new ValleyGradeProjection.Memo(null, plan.state, plan.flow, new ReadParameters());
            expected = plan.loop(memo);
            assertEquals(expected, plan.search(1, memo), "with a memo, seed " + seed);
            known += (int) expected.stream().filter(entry -> entry instanceof List<?> list && list.size() == 3).count();
        }
        assertTrue(covered > 100 && failed > 5 && known > 100,
            covered + " covered, " + failed + " failed, " + known + " known");
    }

    /** Two lanes search at once. What the later seed throws counts for nothing, because the first window covers it. */
    @Test void aFailureUnderAnEarlierWindowStaysSilent() {
        int first = 30 * 60 + 30, second = first + 1;
        var failing = new CountDownLatch(1);
        var plan = new Plan(0, 8, 60, 1, true) {
            @Override Window window(int anchor, int radius) {
                var hot = new BitSet();
                hot.set(place(first, radius, second));
                return new Window(false, false, false, hot, new int[0], anchor == second ? 0 : -1);
            }

            @Override void enter(int anchor, ValleyDiscovery.Step step) {
                if (step != ValleyDiscovery.Step.RIM) return;
                if (anchor == second) failing.countDown();
                else {
                    try {
                        assertTrue(failing.await(30, TimeUnit.SECONDS), "nobody searches ahead");
                    } catch (InterruptedException stop) {
                        throw new AssertionError(stop);
                    }
                }
            }
        };
        plan.add(first, 0, 0);
        plan.add(second, 0, 0);
        assertEquals(plan.loop(null), plan.search(2, null));
    }

    /** Flat ground with basins in patches, and seeds on it. */
    static class Plan {
        final int h, width;
        final boolean sections;
        final ErosionState state;
        final FlowRouting flow;
        private final TreeSet<Integer> seeds = new TreeSet<>(), wide = new TreeSet<>();
        private final TreeMap<Integer, Long> lows = new TreeMap<>();
        private final Map<List<Integer>, Window> windows = new ConcurrentHashMap<>();
        private final long seed;
        private double grows, holds, fails;
        /** Bytes that other steps leave for the search. */
        private long rest = Long.MAX_VALUE;

        Plan(long seed, int h, int width, int patch, boolean sections) {
            this.seed = seed;
            this.h = h;
            this.width = width;
            this.sections = sections;
            var grid = new Lattice(width, width, h);
            float[] ground = new float[grid.size];
            byte[] flags = new byte[grid.size];
            Arrays.fill(ground, 140);
            Arrays.fill(flags, (byte) StoredForm.OWNED);
            state = new ErosionState(grid, ground, flags, ground, ground, 62);
            flow = new FlowRouting(grid);
            Arrays.fill(flow.receiver, -1);
            var mask = state.epochWriteMask = new EpochWriteMask(grid.size);
            mask.begin(grid.size);
            mask.land().set(0, grid.size);
            mask.commit();
            int[] basins = new int[grid.size];
            for (int i = 0; i < basins.length; i++) {
                basins[i] = patch < 2 ? 1 : 1 + (i % width / patch + i / width / patch) % 2;
            }
            mask.finish(basins);
        }

        /** Some seeds are in reach of others, some just in reach of the widest window. */
        static Plan random(long seed) {
            var random = new Random(seed);
            int h = new int[]{1, 4, 8, 12, 16, 24, 40}[random.nextInt(7)];
            int width = Math.min(300, 8 + (500 + random.nextInt(700)) / h);
            var plan = new Plan(seed, h, width, random.nextInt(14), random.nextInt(5) != 0);
            plan.grows = random.nextInt(3) * 0.4;
            plan.holds = 0.2 + random.nextInt(3) * 0.4;
            plan.fails = random.nextInt(3) * 0.03;
            if ((seed & 1) == 1) plan.rest = 4 + random.nextInt(24) << 20;
            int count = 5 + random.nextInt(40), at = width * width / 2;
            while (plan.seeds.size() < count) {
                int reach = random.nextInt(6) == 0 ? WIDEST / h + 1 : 1 + random.nextInt(12);
                int x = at % width + random.nextInt(2 * reach + 1) - reach;
                int z = at / width + random.nextInt(2 * reach + 1) - reach;
                if (x < 3 || z < 3 || x >= width - 3 || z >= width - 3) {
                    x = 3 + random.nextInt(width - 6);
                    z = 3 + random.nextInt(width - 6);
                }
                plan.add(at = z * width + x, random.nextInt(h + 1) - h / 2, random.nextInt(h + 1) - h / 2);
                if (random.nextInt(6) == 0) plan.wide.add(at);
            }
            return plan;
        }

        /** The low lies up to half a spacing beside its seed. */
        void add(int i, int dx, int dz) {
            seeds.add(i);
            lows.put(i, (long) (i / width * h + dz) << 32 | Integer.toUnsignedLong(i % width * h + dx));
        }

        int first(int anchor) { return Math.min(WIDEST, (wide.contains(anchor) ? 24 : 12) * h); }

        /** Where the low of another seed lies in a window, or -1. */
        int place(int anchor, int radius, int other) {
            int x = (int) (long) lows.get(other) - anchor % width * h + radius;
            int z = (int) (lows.get(other) >> 32) - anchor / width * h + radius;
            return x < 0 || z < 0 || x > 2 * radius || z > 2 * radius ? -1 : z * (2 * radius + 1) + x;
        }

        Window window(int anchor, int radius) {
            return windows.computeIfAbsent(List.of(anchor, radius), key -> {
                var random = new Random(seed * 31 + anchor * 7919L + radius * 104729L);
                var hot = new BitSet();
                if (random.nextInt(4) > 0) {
                    hot.set(random.nextInt((2 * radius + 1) * (2 * radius + 1)));
                    for (int other : seeds) {
                        int p = place(anchor, radius, other);
                        if (p >= 0 && random.nextDouble() < holds) hot.set(p);
                    }
                }
                return new Window(random.nextInt(5) == 0, random.nextDouble() < grows, random.nextBoolean(), hot,
                    random.ints(random.nextInt(4), 0, 1000).toArray(),
                    random.nextDouble() < fails ? random.nextInt(STEPS) : -1);
            });
        }

        /** A lane is about to do this step. */
        void enter(int anchor, ValleyDiscovery.Step step) {}

        // Every strip of a failing window fails, the first one counts.
        private Window search(int anchor, int radius, ValleyDiscovery.Step step, int strip) {
            var window = window(anchor, radius);
            if (window.failing != step.ordinal()) return window;
            throw new IllegalStateException("seed " + anchor + " radius " + radius + " " + step
                + (step == ValleyDiscovery.Step.SAMPLE ? " " + strip : ""));
        }

        /** What each seed gets, up to the first failure. The memo is told two thirds of it. */
        List<Object> loop(ValleyGradeProjection.Memo memo) {
            var found = new ArrayList<>();
            var accepted = new TreeMap<Integer, Integer>();
            for (int i : seeds) {
                if (covered(i, accepted)) {
                    found.add("covered");
                    continue;
                }
                int radius = first(i);
                boolean proven = false;
                Window window;
                try {
                    while (true) {
                        window = search(i, radius, ValleyDiscovery.Step.RIM, 0);
                        if (proven = window.proven && radius == first(i)) break;
                        for (var step : ValleyDiscovery.Step.values()) search(i, radius, step, 0);
                        if (!window.cut || radius == WIDEST) break;
                        radius = Math.min(WIDEST, 2 * radius);
                    }
                } catch (IllegalStateException failure) {
                    found.add(failure.getMessage());
                    return found;
                }
                var hot = proven ? new BitSet() : window.hot;
                boolean cut = !proven && window.cut;
                if (memo != null && new Random(seed ^ i * 6701L).nextInt(3) > 0) {
                    memo.book.savePanel(inputs(),
                        new ValleyReceipts.Panel(i, radius, wide.contains(i), 0, cut, ValleyHollows.of(hot), null, null), null);
                    found.add(List.of(radius, cut, hot));
                } else {
                    int[] cells = proven ? new int[0] : window.cells;
                    found.add(List.of(radius, cut, hot, proven, !proven && window.deep, Arrays.toString(cells)));
                }
                if (!hot.isEmpty()) accepted.put(i, radius);
            }
            return found;
        }

        private boolean covered(int i, TreeMap<Integer, Integer> accepted) {
            if (sections) {
                for (var e : accepted.entrySet()) {
                    int p = place(e.getKey(), e.getValue(), i);
                    if (p < 0 || !window(e.getKey(), e.getValue()).hot.get(p)) continue;
                    if (state.sameEpochBasin(i, e.getKey())) return true;
                }
                return false;
            }
            for (int row = -3; row <= 0; row++) {
                Integer at = accepted.ceilingKey(i + row * width - 3);
                if (at != null && at <= i + row * width + 3 && state.sameEpochBasin(i, at)) return true;
            }
            return false;
        }

        ValleyGradeProjection.Inputs inputs() {
            int n = state.lattice.size;
            return new ValleyGradeProjection.Inputs(state, flow, new float[n], state.z, state.flags, new byte[n],
                SolveControl.NONE, new BitSet());
        }

        /** The answers of the search in the form of the loop, up to the first failure. */
        List<Object> search(int workers, ValleyGradeProjection.Memo memo) {
            var stats = new ValleyGradeProjection.Counts();
            stats.sections = sections;
            stats.wide.addAll(wide);
            stats.lows.putAll(lows);
            stats.previous = memo;
            long held = Math.max(0, ValleyRelief.laneRoom(h, workers) - rest);
            stats.workspace.claim(held);
            var in = stats.inputs = inputs();
            var flat = new TerraceDrainage.ParallelHeightSource() {
                @Override public float height(int x, int z) { return 140; }
                @Override public TerraceDrainage.HeightSource pointSampler() { return this; }
            };
            ValleyDiscovery.Find[] finds;
            try (var pool = workers == 1 ? null : new RowParallel(workers)) {
                stats.pool = pool;
                var section = new ValleySection(state, 0, 0, in.dz(), in.floor(), in.flags(), in.extra(), new ReadParameters(), 0);
                finds = new ValleyDiscovery(new ReliefCrew(flat, in.control(), stats), section, stats, seeds) {
                    @Override Find work(Lane at, Job job) {
                        enter(job.anchor, at.step);
                        // Long enough for other lanes to want a wide window too.
                        boolean broad = at.step == Step.RIM && job.radius > 12 * h;
                        if (held > 0 && workers > 1 && broad) LockSupport.parkNanos(200_000);
                        var window = Plan.this.search(job.anchor, job.radius, at.step, at.strip);
                        if (at.step == Step.SEARCH) {
                            return new Find(job.radius, window.cut, false, window.deep, window.hot, window.cells, null, null);
                        }
                        if (at.step != Step.RIM) return null;
                        if (window.proven && job.radius == first(job.anchor)) return Find.empty(job.radius, true, null);
                        job.strips = job.missing = 1 + job.radius / 40;
                        return null;
                    }
                }.run();
            }
            var found = new ArrayList<>();
            long kept = 0;
            for (var find : finds) if (find != null) kept += find.bytes();
            assertEquals(held + kept, stats.workspace.used(), "claimed after the search");
            for (var find : finds) {
                if (find == null) found.add("covered");
                else if (find.failure != null) {
                    found.add(find.failure.getMessage());
                    return found;
                } else if (find.known != null) found.add(List.of(find.radius, find.truncated, LegacyJoint.columns(find.known)));
                else {
                    String cells = Arrays.toString(find.cells);
                    found.add(List.of(find.radius, find.truncated, find.hot, find.proven, find.deep, cells));
                }
            }
            return found;
        }
    }
}
