package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;

/**
 * Finds the windows of all seeds of the joint solve. A seed whose low lies in the hollow of an earlier accepted window is
 * covered and has none. Every window is searched on the frozen coefficients, so many are searched at once, some in vain.
 * A seed is decided as soon as no earlier one can cover it any more, which gives what a loop over the seeds gives.
 */
class ValleyDiscovery {
    static final int MAX_RADIUS = 384;
    // Room for what the lanes find before the coordinator can claim it. At half of it they begin no other window.
    private static final long RESULTS = 4L << 20;
    private static final byte OPEN = 0, TAKEN = 1, FOUND = 2, KEPT = 3, COVERED = 4;

    /** The window of one seed. Without a hollow the seed is native ground. */
    static final class Find {
        final int radius;
        /** Whether a hollow leaves the window, whether the rim alone proved it empty, whether a hollow is deep. */
        final boolean truncated, proven, deep;
        /** Columns of the hollows, row by row in a window of this radius. Null when the memo knew the window. */
        final BitSet hot;
        /** See {@link ValleyWindow#cells}. Null when the memo knew the window. */
        final int[] cells;
        final ValleyReceipts.Panel known;
        /** What the search has thrown. It counts only for a seed that is not covered. */
        final RuntimeException failure;
        private String notes;
        private long cpu;

        Find(int radius, boolean truncated, boolean proven, boolean deep, BitSet hot, int[] cells,
             ValleyReceipts.Panel known, RuntimeException failure) {
            this.radius = radius;
            this.truncated = truncated;
            this.proven = proven;
            this.deep = deep;
            this.hot = hot;
            this.cells = cells;
            this.known = known;
            this.failure = failure;
        }

        private static Find of(ValleyWindow window) {
            var find = new Find(window.radius, window.cut(), false, window.deep(), window.hot(), window.cells(), null, null);
            find.notes = window.notes();
            return find;
        }

        static Find empty(int radius, boolean proven, RuntimeException failure) {
            return new Find(radius, false, proven, false, new BitSet(), new int[0], null, failure);
        }

        /** Without a hollow the seed is native ground. */
        boolean hollow() { return !(known == null ? hot.isEmpty() : known.hot().isEmpty()); }

        /** Whether a column of the window, counted from its corner, lies in a hollow. */
        boolean hollow(int x, int z) {
            return ValleyComponent.within(known == null ? hot::get : known.hot()::get, 2 * radius + 1, x, z);
        }

        /** The hollows of a known window belong to the memo. */
        long bytes() { return 256 + (known != null ? 0 : hot.size() / 8 + 4L * cells.length); }

        /** CPU time of the search with the narrower windows before it, in nanoseconds. Zero without a log. */
        long cpu() { return cpu; }

        void print() { if (notes != null) System.err.print(notes); }
    }

    private final ReliefCrew crew;
    private final ValleySection section;
    private final ValleyGradeProjection.Counts stats;
    private final ErosionState state;
    private final boolean sections;
    private final int h, width, narrow, n;
    // For each seed: its node, the radius searched next, how many earlier seeds may still cover it, and how many of
    // them are likely to.
    private final int[] seeds, radius, waits, likely;
    private final long[] lows;
    private final byte[] states;
    private final Find[] finds;
    // Without sections a seed is covered by the anchor of an accepted window near by.
    private final TreeSet<Integer> anchors = new TreeSet<>();
    private final int[] ready;
    private final BitSet queued;
    private int readyCount, undecided, first, narrowOpen, working;
    private Lane[] lanes;
    // Windows whose strips any lane may take, and scratch nobody uses.
    private final List<Job> shared = new ArrayList<>();
    private final ArrayDeque<ValleyWindow> idle = new ArrayDeque<>();
    // Narrow scratch not made yet, room for other scratch, and the bytes of what was found since the last claim.
    private int spares;
    private long free, kept;
    private int runs, tested, searched, widened, dropped;
    private long columns;

    ValleyDiscovery(ReliefCrew crew, ValleySection section, ValleyGradeProjection.Counts stats, TreeSet<Integer> seeds) {
        this.crew = crew;
        this.section = section;
        this.stats = stats;
        state = stats.inputs.state();
        sections = stats.sections;
        h = (int) state.lattice.spacing;
        width = state.lattice.width;
        narrow = narrow(h);
        n = seeds.size();
        stats.workspace.claim(bytes(n));
        this.seeds = new int[n];
        radius = new int[n];
        waits = new int[n];
        likely = new int[n];
        lows = new long[n];
        states = new byte[n];
        finds = new Find[n];
        ready = new int[n];
        queued = new BitSet(n);
        int k = 0;
        for (int i : seeds) {
            this.seeds[k] = i;
            if (sections) lows[k] = stats.lows.get(i);
            radius[k++] = first(i);
        }
    }

    private static long bytes(int n) { return 4096 + 48L * n; }

    private static int narrow(int h) { return Math.min(12 * h, MAX_RADIUS); }

    private static int wider(int radius) { return Math.min(MAX_RADIUS, 2 * radius); }

    private int first(int seed) { return stats.wide.contains(seed) ? wider(narrow) : narrow; }

    /** How many steps a window of this radius is wider than the narrowest one. */
    static int expansions(int h, int radius) {
        int count = 0;
        for (int r = narrow(h); r < radius; r = wider(r)) count++;
        return count;
    }

    /**
     * One entry for each seed in order, null for a covered one. The bytes of every entry are claimed, the caller
     * releases them with the entry.
     */
    Find[] run() {
        var control = stats.inputs.control();
        undecided = n;
        for (int k = 0; k < n; k++) {
            control.check();
            var known = stats.previous == null ? null
                : stats.previous.book.panel(stats.inputs, seeds[k], stats.wide.contains(seeds[k]));
            if (known != null) {
                finds[k] = new Find(known.radius(), known.truncated(), false, false, null, null, known, null);
                states[k] = FOUND;
            } else if (radius[k] == narrow) narrowOpen++;
        }
        for (int k = 0; k < n; k++) {
            if ((k & 63) == 0) control.check();
            count(k, 1);
        }
        for (int k = 0; k < n; k++) offer(k);
        decide();
        long claimed = undecided > 0 ? search() : 0, found = 0;
        for (var find : finds) if (find != null) found += find.bytes();
        stats.workspace.claim(found);
        stats.workspace.release(claimed + bytes(n));
        return finds;
    }

    // Returns the bytes it has claimed for everything that was found.
    private long search() {
        int open = 0;
        for (byte s : states) if (s == OPEN) open++;
        long small = ValleyWindow.bytes(narrow), widest = ValleyWindow.bytes(MAX_RADIUS);
        long each = small + ValleyRim.bytes(h) + ValleySection.readerBytes();
        long room = ValleyRelief.laneRoom(h, crew.lanes) - stats.workspace.used() - RESULTS;
        int count = spares = (int) Math.clamp(room / each, 1, Math.min(crew.lanes, open));
        // Wide windows share what is left, and at the end also the scratch of all narrow ones. One of the widest must fit.
        free = Math.max(Math.max(0, widest - count * small), Math.min(room - count * each, count * widest));
        long borrowed = RESULTS + count * each + free, claimed = 0, scratch = free + count * small;
        crew.borrow(borrowed);
        lanes = new Lane[count];
        while (undecided > 0) {
            runs++;
            int wide = 0;
            for (int k = 0; k < n; k++) if (states[k] == OPEN && radius[k] > narrow) wide++;
            // A lane ends its unit with every window it leaves, a wide one has up to 25 strips. A unit that finds
            // nothing to do costs next to nothing. The coordinator comes back a few times to say how far it is.
            int units = Math.min(narrowOpen + 32 * (wide + count), Math.max(32 * count, Math.ceilDiv(n, 4)));
            crew.run(count, units, (lane, unit) -> turn(lane));
            stats.workspace.claim(kept);
            claimed += kept;
            kept = 0;
            PublicationProgress.report(stats.inputs.control(), PublicationProgress.Step.DISCOVER, n - undecided, n);
        }
        lanes = null;
        for (var window : idle) free += ValleyWindow.bytes(window.radius);
        assert free + spares * small == scratch : "The search ends with " + free + " free bytes";
        crew.giveBack(borrowed);
        stats.workspace.offer(idle);
        stats.prefilled += columns;
        if (stats.log) {
            System.err.println("RTF_PITS_DISCOVERY origin=" + section.origin() + " seeds=" + n + " lanes=" + count
                + " runs=" + runs + " proven=" + tested + " searched=" + searched + " widened=" + widened
                + " dropped=" + dropped + " columns=" + columns + " foundBytes=" + claimed);
        }
        return claimed;
    }

    /** Searches a window of the memo again on the calling thread. The bytes of the result are claimed. */
    static Find again(ReliefCrew crew, ValleySection section, ValleyGradeProjection.Counts stats, int anchor, int radius) {
        long bytes = ValleyWindow.bytes(radius) + ValleySection.readerBytes();
        crew.borrow(bytes);
        var window = new ValleyWindow(radius, stats, crew.control);
        var reader = section.reader();
        window.open(anchor);
        for (int strip = window.strips(reader) - 1; strip >= 0; strip--) {
            crew.control.check();
            window.sample(strip, reader, crew.terrain(0));
        }
        window.label(false);
        window.label(true);
        window.search(reader);
        var find = Find.of(window);
        crew.giveBack(bytes);
        stats.workspace.claim(find.bytes());
        return find;
    }

    // While the lanes run, all of the following up to them needs the lock of this object.

    // Whether the window of an earlier seed can cover a later one at all.
    private boolean near(int k, int j) {
        int a = seeds[k], b = seeds[j];
        if (!sections) return Math.abs(a % width - b % width) <= 3 && b / width - a / width <= 3;
        return distance(k, j) <= MAX_RADIUS && state.sameEpochBasin(b, a);
    }

    // The end of the later seeds that can be near.
    private int horizon(int k) {
        int rows = seeds[k] / width + Math.max(3, MAX_RADIUS / h + 1), j = k + 1;
        while (j < n && seeds[j] / width <= rows) j++;
        return j;
    }

    // From the anchor of the first seed to the low of the second one, along the longer axis.
    private int distance(int k, int j) {
        return Math.max(Math.abs((int) lows[j] - seeds[k] % width * h), Math.abs((int) (lows[j] >> 32) - seeds[k] / width * h));
    }

    // Whether a window that was found will cover a later seed near by, if it is not covered itself.
    private boolean holds(int k, int j) {
        var find = finds[k];
        if (!sections) return find.hollow();
        int r = find.radius;
        return find.hollow((int) lows[j] - seeds[k] % width * h + r, (int) (lows[j] >> 32) - seeds[k] / width * h + r);
    }

    // Enters or removes what an undecided seed can still do to the later ones.
    private void count(int k, int sign) {
        if (states[k] > FOUND) return;
        for (int j = k + 1, end = horizon(k); j < end; j++) {
            if (states[j] > FOUND || !near(k, j) || states[k] == FOUND && !holds(k, j)) continue;
            waits[j] += sign;
            if (states[k] == FOUND || !sections || distance(k, j) <= radius[k]) likely[j] += sign;
            if (sign < 0) offer(j);
        }
    }

    // Without sections it is known before the search whether a seed is covered.
    private boolean decidable(int j) { return waits[j] == 0 && (states[j] == FOUND || !sections && states[j] < FOUND); }

    // In the middle of a change a seed may look free, so this is asked again before it is decided.
    private void offer(int j) {
        if (!decidable(j) || queued.get(j)) return;
        queued.set(j);
        ready[readyCount++] = j;
    }

    private void change(int k, byte to, Find find, int next) {
        count(k, -1);
        states[k] = to;
        finds[k] = find;
        radius[k] = next;
        count(k, 1);
    }

    private void decide() {
        while (readyCount > 0) {
            int k = ready[--readyCount];
            queued.clear(k);
            if (!decidable(k)) continue;
            if (!sections && anchored(seeds[k])) {
                cover(k);
                continue;
            }
            if (states[k] != FOUND) continue;
            if (finds[k].hollow()) {
                if (!sections) anchors.add(seeds[k]);
                else {
                    for (int j = k + 1, end = horizon(k); j < end; j++) {
                        if (states[j] <= FOUND && near(k, j) && holds(k, j)) cover(j);
                    }
                }
            }
            change(k, KEPT, finds[k], radius[k]);
            undecided--;
        }
    }

    private void cover(int j) {
        if (states[j] == OPEN && radius[j] == narrow) narrowOpen--;
        change(j, COVERED, null, radius[j]);
        undecided--;
    }

    // Only the first anchor of a strip is asked for its basin. A later seed without a neighbour may be an anchor already.
    private boolean anchored(int i) {
        for (int row = -3; row <= 0; row++) {
            Integer at = anchors.ceiling(i + row * width - 3);
            if (at != null && at < i && at <= i + row * width + 3 && state.sameEpochBasin(i, at)) return true;
        }
        return false;
    }

    // Wide windows first, they take longest and others wait for them. Then the seeds whose window is needed for certain,
    // then those that are probably not covered. The rest is a guess, which only a narrow window is worth.
    private int pick() {
        while (first < n && states[first] != OPEN) first++;
        if (first == n || kept >= RESULTS / 2) return -1;
        if (lanes.length == 1) return first;
        int best = -1, rank = 4;
        for (int j = first; j < n && rank > 0; j++) {
            if (states[j] != OPEN) continue;
            boolean guess = waits[j] > 0 && likely[j] > 0, wide = radius[j] > narrow;
            int r = wide ? guess ? 4 : 0 : guess ? 3 : waits[j] == 0 ? 1 : 2;
            if (r >= rank || !room(radius[j])) continue;
            best = j;
            rank = r;
        }
        return best;
    }

    // While there are narrow windows to open, their scratch stays.
    private boolean room(int size) {
        if (size == narrow && spares > 0) return true;
        long have = free + (narrowOpen > 0 ? 0 : spares * ValleyWindow.bytes(narrow));
        for (var window : idle) {
            if (window.radius == size) return true;
            if (window.radius != narrow || narrowOpen == 0) have += ValleyWindow.bytes(window.radius);
        }
        return have >= ValleyWindow.bytes(size);
    }

    // Idle scratch, or null when there is room to make it. Narrow scratch gives way last.
    private ValleyWindow take(int size) {
        for (var it = idle.descendingIterator(); it.hasNext();) {
            var window = it.next();
            if (window.radius != size) continue;
            it.remove();
            return window;
        }
        if (size == narrow && spares > 0) {
            spares--;
            return null;
        }
        long need = ValleyWindow.bytes(size);
        for (int pass = 0; pass < 2; pass++) {
            for (var it = idle.iterator(); free < need && it.hasNext();) {
                var window = it.next();
                if (window.radius == narrow && pass == 0) continue;
                free += ValleyWindow.bytes(window.radius);
                it.remove();
            }
        }
        for (; free < need; spares--) free += ValleyWindow.bytes(narrow);
        free -= need;
        assert spares >= 0 : "A window without room";
        return null;
    }

    /** A window at work. Any lane may sample a strip of it, a single lane does the rest. */
    static final class Job {
        final int seed, anchor, radius;
        ValleyWindow window;
        int strips, next, missing, failed;
        RuntimeException failure;
        long cpu;

        Job(int seed, int anchor, int radius) {
            this.seed = seed;
            this.anchor = anchor;
            this.radius = radius;
        }
    }

    enum Step { RIM, SAMPLE, NATIVE, COMPOSED, SEARCH }

    final class Lane {
        final int number;
        final ValleySection reader = section.reader();
        final ValleyRim rim = new ValleyRim(h, sections, crew.control);
        Job job;
        int strip;
        Step step;

        Lane(int number) { this.number = number; }
    }

    // The unit ends with the window or when there is nothing to do, a turn after a step or when it is late.
    private boolean turn(int number) {
        if (lanes[number] == null) lanes[number] = new Lane(number);
        var at = lanes[number];
        if (at.job == null && !begin(at)) return true;
        while (true) {
            crew.control.check();
            long start = stats.log ? ValleyGradeProjection.cpu() : 0;
            Find find = null;
            RuntimeException thrown = null;
            try {
                if (states[at.job.seed] != COVERED) find = work(at, at.job);
            } catch (CancellationException stop) {
                throw stop;
            } catch (RuntimeException failure) {
                // An earlier seed may still cover this one, and then nobody would have searched here.
                thrown = failure;
            }
            if (advance(at, find, thrown, stats.log ? ValleyGradeProjection.cpu() - start : 0)) return true;
            if (crew.late(number)) return false;
        }
    }

    // Waits for the other lanes while they may leave something to do, but never longer than a turn may take.
    private synchronized boolean begin(Lane at) {
        while (undecided > 0) {
            if (join(at, narrow + 1)) return true;
            int k = pick();
            if (k >= 0) {
                if (radius[k] == narrow) narrowOpen--;
                states[k] = TAKEN;
                working++;
                at.job = new Job(k, seeds[k], radius[k]);
                at.job.window = take(radius[k]);
                at.step = Step.RIM;
                return true;
            }
            if (join(at, 0)) return true;
            if (working == 0 || crew.late(at.number)) return false;
            try {
                wait(5);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                throw new CancellationException("valley discovery interrupted");
            }
        }
        return false;
    }

    private boolean join(Lane at, int least) {
        for (var job : shared) {
            if (job.next == job.strips || job.radius < least) continue;
            at.job = job;
            at.strip = job.next++;
            at.step = Step.SAMPLE;
            return true;
        }
        return false;
    }

    /** Runs one step on a window without the lock. The first one tells the number of strips, the last one the result. */
    Find work(Lane at, Job job) {
        var terrain = crew.terrain(at.number);
        int seed = job.anchor;
        switch (at.step) {
            case RIM -> {
                // A wider window than the first one has a hollow, so its rim proves nothing.
                if (job.radius == first(seed)
                        && at.rim.empty(seed % width * h, seed / width * h, job.radius, at.reader, terrain)) {
                    return Find.empty(job.radius, true, null);
                }
                if (job.window == null) job.window = new ValleyWindow(job.radius, stats, crew.control);
                job.window.open(seed);
                job.strips = job.missing = job.window.strips(at.reader);
            }
            case SAMPLE -> job.window.sample(at.strip, at.reader, terrain);
            case NATIVE -> job.window.label(false);
            case COMPOSED -> job.window.label(true);
            case SEARCH -> {
                job.window.search(at.reader);
                return Find.of(job.window);
            }
        }
        return null;
    }

    // Enters what the last step has given and chooses the next one. True when the lane is done with the window.
    private synchronized boolean advance(Lane at, Find find, RuntimeException thrown, long cpu) {
        var job = at.job;
        job.cpu += cpu;
        // Strips begin in order, so the first one that fails is among those that were begun.
        if (thrown != null && (job.failure == null || at.strip < job.failed)) {
            job.failure = thrown;
            job.failed = at.strip;
        }
        boolean over = job.failure != null || states[job.seed] == COVERED;
        if (at.step == Step.SAMPLE) {
            job.missing--;
            if (over) {
                job.missing -= job.strips - job.next;
                job.next = job.strips;
            }
            if (job.missing > 0) {
                if (job.next < job.strips) {
                    at.strip = job.next++;
                    return false;
                }
                at.job = null;
                return true;
            }
            shared.remove(job);
        }
        if (over || find != null) {
            at.job = null;
            finish(job, job.failure == null ? find : Find.empty(job.radius, false, job.failure));
            return true;
        }
        switch (at.step) {
            case RIM -> {
                at.step = Step.SAMPLE;
                at.strip = job.next++;
                shared.add(job);
                notifyAll();
            }
            case SAMPLE -> at.step = Step.NATIVE;
            case NATIVE -> at.step = Step.COMPOSED;
            case COMPOSED -> at.step = Step.SEARCH;
            case SEARCH -> throw new IllegalStateException("A search without a result");
        }
        return false;
    }

    private void finish(Job job, Find find) {
        int k = job.seed;
        working--;
        if (job.window == null) free += ValleyWindow.bytes(job.radius);
        else idle.add(job.window);
        if (job.strips > 0) columns += (2L * job.radius + 1) * (2L * job.radius + 1);
        if (states[k] == COVERED) dropped++;
        else {
            find.cpu = job.cpu;
            if (finds[k] != null) {
                find.cpu += finds[k].cpu;
                if (finds[k].notes != null) find.notes = finds[k].notes + (find.notes == null ? "" : find.notes);
            }
            kept += find.bytes();
            if (find.proven) tested++;
            else searched++;
            if (find.truncated && find.radius < MAX_RADIUS) {
                widened++;
                first = Math.min(first, k);
                change(k, OPEN, find, wider(find.radius));
            } else {
                change(k, FOUND, find, find.radius);
                offer(k);
                decide();
            }
        }
        notifyAll();
    }
}
