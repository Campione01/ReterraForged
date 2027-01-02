package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

/**
 * Solves the groups of the joint projection on all lanes, several groups and several windows of a group side by side. In
 * a round every window whose corrections have changed is tried. One lane at a time enters the outcomes of a group in the
 * order of the windows, and after the last one it finds the next corrections. No group reads what another one finds.
 *
 * <p>All they hold at once shares one room. A window begins with its scratch, claims its panel when it is prepared and its
 * outcome when a trial has counted the demands. The most that one panel and one outcome of the windows at work can take
 * stays free, so they can end one after the other. For a scratch is larger than any outcome of its window. One window at
 * a time may begin uncovered, without that, and waits for the others if it has to. The first step that finds no room
 * keeps the later ones from taking it. When no lane is at work, kept panels give way to it, and only what it lacks even
 * then is borrowed.
 */
class ValleyGroups {
    static final class Job {
        final ValleyGroup group;
        final ValleyPanel[] panels;
        /** What each panel takes and the most its outcome can take, or a bound until the window has been prepared. */
        final long[] bytes, outcome;
        // Bytes of the outcomes that are not entered.
        final long[] given;
        final boolean[] tried;
        // The next window of this round, the first one whose outcome is missing, the first one whose outcome is not
        // entered, and how many are at work.
        int next, ready, entered, running;
        // Whether a lane enters outcomes.
        boolean judged;
        // Bytes of the kept panels, and what the rows need to go on.
        long stored, lacking;
        RuntimeException failure;
        int failed;

        Job(ValleyGroup group) {
            this.group = group;
            int count = group.windows.length;
            panels = new ValleyPanel[count];
            tried = new boolean[count];
            bytes = new long[count];
            outcome = new long[count];
            given = new long[count];
            for (int j = 0; j < count; j++) {
                long size = ValleyGroups.columns(group.windows[j].radius);
                outcome[j] = ValleyPanel.Trial.bytes(size);
                bytes[j] = ValleyPanel.most(size) - outcome[j];
            }
        }

        boolean complete() { return next == panels.length && running == 0; }

        void skip() {
            while (next < panels.length && !group.wanted(next)) next++;
            while (ready < panels.length && (tried[ready] || !group.wanted(ready))) ready++;
        }

        void nextRound() {
            Arrays.fill(tried, false);
            next = ready = 0;
            skip();
            entered = ready;
        }

        long columns() {
            long sum = 0;
            for (var window : group.windows) sum += ValleyGroups.columns(window.radius);
            return sum;
        }
    }

    enum Step { OPEN, SAMPLE, NATIVE, COMPOSED, TRY, DEMAND }

    /** A window at work. Any lane may sample a strip of it, a single lane does the rest. */
    static final class Visit {
        final Job job;
        final int index;
        final ValleyGroup.Window window;
        ValleyWindow scratch;
        ValleyPanel panel;
        Step step;
        int strips, next, missing, failed;
        RuntimeException failure;
        /** Whether what it may still claim stays free, and whether its panel has its room. */
        boolean covered, held;
        /** What the panel takes when this visit has prepared it, and the most that the outcome of a trial can take. */
        long bytes, outcome;
        ValleyPanel.Trial trial;
        /** Columns of the panel. */
        int cells;

        Visit(Job job, int index) {
            this.job = job;
            this.index = index;
            window = job.group.windows[index];
            panel = job.panels[index];
            held = panel != null;
            step = held ? Step.TRY : Step.OPEN;
        }

        // What it claims before its next step, once it is prepared.
        long need() { return step == Step.TRY ? bytes : trial.bytes(); }
    }

    final class Lane {
        final int number;
        final ValleyGroup.Lens lens;
        // While the lane has work, one of these is set.
        Visit visit;
        Job judged;
        boolean more;
        int strip;
        // Up to which window it enters outcomes, and whether that ends the round.
        int end;
        boolean last;

        Lane(int number) {
            this.number = number;
            lens = new ValleyGroup.Lens(section, stats.inputs, widest);
        }
    }

    private final ReliefCrew crew;
    private final ValleySection section;
    private final ValleyGradeProjection.Counts stats;
    private final int h;
    private final Lane[] lanes;
    private int narrowest = Integer.MAX_VALUE, widest;
    // Groups not begun yet, and those at work in the order they were begun.
    private final ArrayDeque<Job> waiting = new ArrayDeque<>();
    private final List<Job> begun = new ArrayList<>();
    // Windows at work whose outcome has no room yet, those of them whose strips any lane may take, those that wait for
    // room, and scratch nobody uses.
    private final List<Visit> owing = new ArrayList<>(), shared = new ArrayList<>(), parked = new ArrayList<>();
    private final ArrayDeque<ValleyWindow> idle = new ArrayDeque<>();
    private int working;
    // Bytes borrowed for the groups, those of them that nothing holds, those of the kept panels with their limit, and
    // what the first step lacks when nothing can go on.
    private long borrowed, free, stored, loan;
    private final long limit;
    private int runs, prepared, dropped, most;
    private long columns, cells, cellBytes, trialBytes;
    // Each window counts when it has been prepared for the first time and when its group is closed. The coordinator reads
    // this without the lock.
    private volatile int settled;

    ValleyGroups(ReliefCrew crew, ValleySection section, ValleyGradeProjection.Counts stats) {
        this.crew = crew;
        this.section = section;
        this.stats = stats;
        h = (int) stats.inputs.state().lattice.spacing;
        lanes = new Lane[crew.lanes];
        // A panel without room is prepared again for every trial, but without scratch there is no trial at all.
        limit = stats.groupRoom / 2;
    }

    private static long columns(int radius) { return (2L * radius + 1) * (2L * radius + 1); }

    private void borrow(long bytes) {
        crew.borrow(bytes);
        borrowed += bytes;
    }

    /** The most bytes that were booked for the groups at once. */
    long borrowed() { return borrowed; }

    /** Takes over a group to solve. */
    void add(ValleyGroup group) {
        borrow(group.rows.bytes());
        waiting.add(new Job(group));
        for (var window : group.windows) {
            narrowest = Math.min(narrowest, window.radius);
            widest = Math.max(widest, window.radius);
        }
    }

    /** Solves all groups. A group keeps what it has thrown. */
    void run() {
        if (waiting.isEmpty()) return;
        // The largest group first, since its rounds follow one another.
        var ordered = new ArrayList<>(waiting);
        ordered.sort((a, b) -> Long.compare(b.columns(), a.columns()));
        waiting.clear();
        waiting.addAll(ordered);
        long all = 0;
        int windows = 0;
        for (var job : waiting) {
            windows += job.panels.length;
            for (var window : job.group.windows) {
                all += ValleyWindow.bytes(window.radius) + ValleyPanel.most(columns(window.radius));
            }
        }
        long lenses = lanes.length * ValleyGroup.Lens.bytes(widest, h);
        long room = Math.min(stats.groupRoom - borrowed, ValleyRelief.laneRoom(h, crew.lanes) - stats.workspace.used());
        free = Math.clamp(room - lenses, 0, all);
        long reused = stats.workspace.take(idle, free);
        borrow(lenses + free);
        free -= reused;
        for (int lane = 0; lane < lanes.length; lane++) lanes[lane] = new Lane(lane);
        PublicationProgress.following(stats.inputs.control(), PublicationProgress.Step.GROUPS, () -> settled, 2 * windows, this::solveAll);
        assert stored == 0 && room() == borrowed - lenses : "Valley groups end with " + room() + " free bytes";
        idle.clear();
        Arrays.fill(lanes, null);
        crew.giveBack(borrowed);
        stats.prefilled += columns;
        if (stats.log) {
            System.err.println("RTF_PITS_PROJECTION origin=" + section.origin() + " lanes=" + lanes.length + " runs=" + runs
                + " prepared=" + prepared + " dropped=" + dropped + " atOnce=" + most + " columns=" + columns
                + " cells=" + cells + " cellBytes=" + cellBytes + " trialBytes=" + trialBytes + " borrowed=" + borrowed);
        }
    }

    private void solveAll() {
        while (!waiting.isEmpty() || !begun.isEmpty()) {
            borrow(loan);
            free += loan;
            loan = 0;
            runs++;
            int open = lanes.length;
            for (var job : waiting) open += job.panels.length;
            for (var job : begun) open += job.panels.length;
            // A lane ends its unit with every window it leaves, and a wide one has up to 25 strips. A unit that finds
            // nothing to do costs next to nothing.
            crew.run(lanes.length, 32 * open, (lane, unit) -> turn(lanes[lane]));
        }
    }

    // While the lanes run, all of the following up to them needs the lock of this object.

    private long room() {
        long bytes = free;
        for (var window : idle) bytes += ValleyWindow.bytes(window.radius);
        return bytes;
    }

    // The most that the panel of a covered window at work may still claim.
    private long panel() {
        long most = 0;
        for (var visit : owing) if (visit.covered && !visit.held) most = Math.max(most, visit.job.bytes[visit.index]);
        return most;
    }

    // The most that the outcome of a covered window at work may still claim.
    private long outcome() {
        long most = 0;
        for (var visit : owing) if (visit.covered) most = Math.max(most, visit.job.outcome[visit.index]);
        return most;
    }

    // The window at work that has begun without cover, or null.
    private Visit uncovered() {
        for (var visit : owing) if (!visit.covered) return visit;
        return null;
    }

    // Takes room that is free or held by idle scratch. There must be so much.
    private void claim(long bytes) {
        while (free < bytes) free += ValleyWindow.bytes(idle.removeFirst().radius);
        free -= bytes;
    }

    // Idle scratch of this size, or null.
    private ValleyWindow reuse(int radius) {
        for (var it = idle.descendingIterator(); it.hasNext();) {
            var window = it.next();
            if (window.radius != radius) continue;
            it.remove();
            return window;
        }
        return null;
    }

    // Makes room for the first step when no lane is at work: a window that waits, or else the rows or the next window of
    // the first group. Kept panels give way to it, those first that are tried again last. When all of them would not be
    // enough, they stay and what it lacks comes back.
    private long lacking() {
        ValleyPanel used = null;
        long need, own = 0;
        if (!parked.isEmpty()) {
            var visit = parked.getFirst();
            need = visit.need();
            used = visit.job.panels[visit.index];
            if (used != null) own = visit.job.bytes[visit.index];
        } else {
            var first = begun.isEmpty() ? waiting.getFirst() : begun.getFirst();
            need = first.lacking;
            if (need == 0) {
                need = ValleyWindow.bytes(first.group.windows[first.next].radius);
                used = first.panels[first.next];
                if (used != null) own = first.bytes[first.next];
            }
        }
        long more = need + own - room() - stored;
        if (more > 0) return more;
        for (int g = begun.size() - 1; need > room(); g--) {
            var job = begun.get(g);
            for (int d = job.panels.length - 1; d >= 0 && need > room(); d--) {
                int j = (job.next + d) % job.panels.length;
                if (job.panels[j] == null || job.panels[j] == used) continue;
                job.panels[j] = null;
                job.stored -= job.bytes[j];
                stored -= job.bytes[j];
                free += job.bytes[j];
                dropped++;
            }
        }
        return 0;
    }

    private Visit open(Job job) {
        if (!parked.isEmpty()) return null;
        var visit = new Visit(job, job.next);
        long scratch = ValleyWindow.bytes(visit.window.radius);
        long left = room() - scratch, panel = panel(), outcome = outcome();
        if (left < panel + outcome) return null;
        if (!visit.held) panel = Math.max(panel, job.bytes[visit.index]);
        visit.covered = left >= panel + Math.max(outcome, job.outcome[visit.index]);
        if (!visit.covered && uncovered() != null) return null;
        visit.scratch = reuse(visit.window.radius);
        if (visit.scratch == null) claim(scratch);
        owing.add(visit);
        job.next++;
        job.running++;
        job.skip();
        return visit;
    }

    // Outcomes that can be entered come first, their group waits for them. Then windows of groups at work, the wide ones
    // with the help of all lanes, and only then another group.
    private boolean pick(Lane at) {
        for (var job : begun) {
            if (job.judged || job.failure != null || !job.complete() && job.ready == job.entered) continue;
            if (job.lacking > 0 && !growable(job)) continue;
            job.judged = true;
            at.judged = job;
            at.end = job.ready;
            at.last = job.complete();
            return true;
        }
        if (join(at, narrowest + 1)) return true;
        for (var visit : parked) {
            if (!goOn(visit)) continue;
            parked.remove(visit);
            at.visit = visit;
            return true;
        }
        var bare = uncovered();
        for (var job : begun) {
            // Outcomes behind an uncovered window could not be entered and would take the room it waits for.
            if (job.lacking == 0 && (job.next == job.panels.length || bare != null && bare.job == job)) continue;
            return job.lacking == 0 && (at.visit = open(job)) != null || join(at, 0);
        }
        if (join(at, 0)) return true;
        if (waiting.isEmpty() || (at.visit = open(waiting.getFirst())) == null) return false;
        begun.add(waiting.removeFirst());
        most = Math.max(most, begun.size());
        return true;
    }

    private boolean join(Lane at, int least) {
        for (var visit : shared) {
            if (visit.next == visit.strips || visit.window.radius < least) continue;
            at.visit = visit;
            at.strip = visit.next++;
            return true;
        }
        return false;
    }

    // Waits for the other lanes while they may leave something to do, but never longer than a turn may take.
    private synchronized boolean begin(Lane at) {
        while (!pick(at)) {
            if (working == 0) {
                if (begun.isEmpty() && waiting.isEmpty() || (loan = lacking()) > 0) return false;
                if (pick(at)) break;
                throw new IllegalStateException("No valley window takes the room that was made for it");
            }
            if (crew.late(at.number)) return false;
            try {
                wait(5);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                throw new CancellationException("valley groups interrupted");
            }
        }
        working++;
        return true;
    }

    // Claims what a window needs for its next step. A panel leaves the room of the outcomes free, and when its window is
    // not covered that of the other panels too. An outcome may take all of it, for the scratch comes back next.
    private boolean goOn(Visit visit) {
        long left = room() - visit.need();
        if (left < 0) return false;
        if (visit.held) owing.remove(visit);
        else {
            long panel = panel(), outcome = outcome();
            visit.covered |= left >= panel + Math.max(outcome, visit.outcome);
            if (left < outcome + (visit.covered ? 0 : panel)) return false;
            visit.held = true;
        }
        claim(visit.need());
        return true;
    }

    // The old rows are given back as soon as the new ones are there.
    private boolean growable(Job job) {
        long left = room() - job.lacking;
        return left >= 0 && left + job.group.outgrown() >= panel() + outcome();
    }

    private synchronized boolean grow(Job job) {
        job.lacking = job.group.room();
        if (!growable(job)) return false;
        claim(job.lacking);
        job.lacking = 0;
        return true;
    }

    private synchronized void release(long bytes) { free += bytes; }

    // The unit ends when the lane leaves a window or a group, or when there is nothing to do, a turn after a step or when
    // it is late.
    private boolean turn(Lane at) {
        if (at.visit == null && at.judged == null && !begin(at)) return true;
        while (true) {
            crew.control.check();
            long start = stats.log ? ValleyGradeProjection.cpu() : 0;
            RuntimeException thrown = null;
            try {
                if (at.judged == null) work(at, at.visit);
                else if (at.last) at.more = judge(at.judged, at.lens);
                else enter(at.judged, at.end, at.lens);
            } catch (CancellationException stop) {
                throw stop;
            } catch (RuntimeException failure) {
                // It counts only when no strip, window or group before has failed.
                thrown = failure;
            }
            long cpu = stats.log ? ValleyGradeProjection.cpu() - start : 0;
            if (at.judged != null ? judged(at, thrown, cpu) : advance(at, thrown, cpu)) return true;
            if (crew.late(at.number)) return false;
        }
    }

    /**
     * Enters the outcomes of the windows before {@code end}, without the lock. False when the rows find no room, then the
     * group goes on from there later.
     */
    boolean enter(Job job, int end, ValleyGroup.Lens lens) {
        var group = job.group;
        while (!group.enter(lens, end)) {
            if (!grow(job)) return false;
            long outgrown = group.outgrown();
            group.grow();
            release(outgrown);
        }
        return true;
    }

    /** Enters what is left of a round and finds the next corrections, without the lock. False at the end of the group. */
    boolean judge(Job job, ValleyGroup.Lens lens) {
        return !enter(job, job.panels.length, lens) || job.group.next(crew.control);
    }

    private synchronized boolean judged(Lane at, RuntimeException thrown, long cpu) {
        var job = at.judged;
        at.judged = null;
        job.judged = false;
        working--;
        job.group.iterateNs += cpu;
        stats.iterateNs += cpu;
        if (thrown != null) {
            // A loop over the windows would have met it before any that has failed.
            job.failure = thrown;
            job.failed = -1;
            job.next = job.panels.length;
        } else {
            for (int end = job.lacking > 0 ? job.group.entered() : at.end; job.entered < end; job.entered++) {
                free += job.given[job.entered];
                job.given[job.entered] = 0;
            }
            if (at.last && !at.more) finish(job);
            else if (at.last && job.lacking == 0) job.nextRound();
        }
        if (job.failure != null && job.running == 0) finish(job);
        notifyAll();
        return true;
    }

    /** Runs one step on a window without the lock. */
    void work(Lane at, Visit visit) {
        var group = visit.job.group;
        switch (visit.step) {
            case OPEN -> {
                if (visit.scratch == null) visit.scratch = new ValleyWindow(visit.window.radius, stats, crew.control);
                visit.scratch.open(visit.window.anchor);
                visit.strips = visit.missing = visit.scratch.strips(at.lens.section);
            }
            case SAMPLE -> visit.scratch.sample(at.strip, at.lens.frozen(), crew.terrain(at.number));
            case NATIVE -> visit.scratch.label(false);
            case COMPOSED -> {
                visit.scratch.label(true);
                visit.bytes = visit.scratch.reduce(visit.window.hot, group.rows.node, crew.terrain(at.number) != null);
                visit.outcome = ValleyPanel.Trial.bytes(visit.scratch.candidates);
                visit.cells = visit.scratch.columns;
            }
            case TRY -> {
                if (visit.scratch == null) visit.scratch = new ValleyWindow(visit.window.radius, stats, crew.control);
                if (visit.panel == null) visit.panel = new ValleyPanel(visit.scratch, visit.window.anchor);
                at.lens.aim(visit.window, group.rows);
                visit.trial = group.attempt(visit.index, visit.panel, visit.scratch, at.lens);
                visit.cells = visit.panel.count();
            }
            case DEMAND -> group.demand(visit.index, visit.panel, visit.scratch, visit.trial);
        }
    }

    // Enters what the last step has given and chooses the next one. True when the lane is done with the window.
    private synchronized boolean advance(Lane at, RuntimeException thrown, long cpu) {
        var visit = at.visit;
        if (visit.step.compareTo(Step.TRY) < 0) visit.window.prepareNs += cpu;
        else visit.window.trialNs += cpu;
        // Strips begin in order, so the first one that fails is among those that were begun.
        if (thrown != null && (visit.failure == null || at.strip < visit.failed)) {
            visit.failure = thrown;
            visit.failed = at.strip;
        }
        boolean over = visit.failure != null;
        if (visit.step == Step.SAMPLE) {
            visit.missing--;
            if (over) {
                visit.missing -= visit.strips - visit.next;
                visit.next = visit.strips;
            }
            if (visit.missing > 0) {
                if (visit.next == visit.strips) return leave(at);
                at.strip = visit.next++;
                return false;
            }
            shared.remove(visit);
        }
        if (over || visit.step == Step.DEMAND) {
            finish(visit);
            return leave(at);
        }
        switch (visit.step) {
            case OPEN -> {
                visit.step = Step.SAMPLE;
                at.strip = visit.next++;
                shared.add(visit);
                notifyAll();
            }
            case SAMPLE -> visit.step = Step.NATIVE;
            case NATIVE -> visit.step = Step.COMPOSED;
            case COMPOSED -> {
                visit.step = Step.TRY;
                prepared++;
                if (visit.window.trials == 0) settled++;
                columns += columns(visit.window.radius);
                cells += visit.cells;
                cellBytes += visit.bytes;
                trialBytes += visit.outcome;
                visit.job.bytes[visit.index] = visit.bytes;
                visit.job.outcome[visit.index] = visit.outcome;
            }
            case TRY -> visit.step = Step.DEMAND;
            case DEMAND -> throw new IllegalStateException("A window has no step after its demands");
        }
        if (visit.step.compareTo(Step.TRY) < 0) return false;
        // Others may begin now that less has to stay free.
        notifyAll();
        if (goOn(visit)) return false;
        parked.add(visit);
        return leave(at);
    }

    private boolean leave(Lane at) {
        at.visit = null;
        working--;
        notifyAll();
        return true;
    }

    private void finish(Visit visit) {
        var job = visit.job;
        job.running--;
        if (visit.scratch == null) free += ValleyWindow.bytes(visit.window.radius);
        else idle.add(visit.scratch);
        if (visit.held) free += visit.bytes;
        if (visit.step == Step.DEMAND) job.given[visit.index] = visit.trial.bytes();
        else owing.remove(visit);
        if (visit.failure == null) {
            job.tried[visit.index] = true;
            job.skip();
            job.group.tried(visit.index, visit.trial, visit.cells);
            stats.trialFloods++;
            stats.visits += visit.cells;
            stats.fullVisits += columns(visit.window.radius);
            if (job.panels[visit.index] == null) keep(visit);
        } else {
            if (job.failure == null || visit.index < job.failed) {
                job.failure = visit.failure;
                job.failed = visit.index;
            }
            job.next = job.panels.length;
        }
        if (job.failure != null && job.running == 0 && !job.judged) finish(job);
    }

    private void keep(Visit visit) {
        if (visit.window.trials > 1) {
            visit.window.rebuilds++;
            stats.rebuilds++;
        }
        if (stored + visit.bytes > limit || room() - visit.bytes < panel() + outcome()) return;
        visit.job.panels[visit.index] = visit.panel;
        visit.job.stored += visit.bytes;
        stored += visit.bytes;
        free -= visit.bytes;
        stats.compact++;
        stats.residentPeak = Math.max(stats.residentPeak, stored);
    }

    private void finish(Job job) {
        begun.remove(job);
        settled += job.panels.length;
        for (long bytes : job.given) free += bytes;
        free += job.stored + job.group.rows.bytes();
        stored -= job.stored;
        job.group.failure = job.failure;
        job.group.close();
    }
}
