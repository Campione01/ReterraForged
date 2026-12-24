package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.function.IntPredicate;

/** A common material projection for all overlapping local dry depressions.
 * The grid contains evidence, never overrides. Each physical coefficient has
 * one box constraint and one value, regardless of how many outlets use it. */
final class ValleyComponent {
    private static final long LATER_BYTES = 64;
    private final ErosionState state;
    private final ValleySection sampler;
    private final float[] dz, floor;
    private final BitSet blocked;
    private final SolveControl control;
    private final ReliefCrew crew;
    private final ValleyGradeProjection.Counts stats;
    private final int h, width;

    /** Works on the inputs of {@code stats}, which the sampler reads too. */
    ValleyComponent(ReliefCrew crew, ValleySection sampler, ValleyGradeProjection.Counts stats) {
        this.crew = crew;
        this.sampler = sampler;
        this.stats = stats;
        var in = stats.inputs;
        state = in.state();
        dz = in.dz();
        floor = in.floor();
        blocked = in.blocked();
        control = in.control();
        width = state.lattice.width;
        h = (int) state.lattice.spacing;
        groups = new ValleyGroups(crew, sampler, stats);
    }

    private final TreeMap<Integer, Integer> result = new TreeMap<>();
    // Windows whose group may still grow, and the group that is being collected.
    private final List<ValleyGroup.Window> windows = new ArrayList<>(), group = new ArrayList<>();
    private int nextFinish = Integer.MAX_VALUE;
    private final ValleyGroups groups;
    // What the walk over the seeds leaves to do once the groups are solved, in its order. The memo has little room, so
    // the order decides what it keeps. After a failure nothing follows.
    private final List<Runnable> later = new ArrayList<>();
    private boolean failed;

    void solve(TreeSet<Integer> seeds) {
        walk(seeds, new ValleyDiscovery(crew, sampler, stats, seeds).run());
        groups.run();
        for (var next : later) {
            control.check();
            next.run();
        }
        stats.workspace.release(LATER_BYTES * later.size());
        ValleyGradeProjection.saveProfiles(stats);
        control.check();
        for (var e : result.entrySet()) {
            int node = e.getKey(), ticks = e.getValue();
            dz[node] = (float) (dz[node] + ticks * ValleyRows.UNIT);
            floor[node] = (float) (floor[node] + ticks * ValleyRows.UNIT);
            if (blocked.get(node)) stats.guardedMoves++;
            stats.moved(state, sampler.origin(), node, ticks);
        }
    }

    private void later(Runnable next) {
        stats.workspace.claim(LATER_BYTES);
        later.add(next);
    }

    private void fail(RuntimeException failure) {
        later(() -> { throw failure; });
        failed = true;
    }

    private void walk(TreeSet<Integer> seeds, ValleyDiscovery.Find[] finds) {
        int k = 0;
        for (int i : seeds) {
            control.check();
            // Sorted seeds advance monotonically in z. No future window can
            // touch a retired group, including both spline halos. Do not
            // publish any coefficient until all receipt comparisons finish.
            int top = i / width * h - ValleyDiscovery.MAX_RADIUS;
            if (stats.sections && top > nextFinish) finish(top);
            var find = finds[k];
            finds[k++] = null;
            if (!failed && find != null && find.failure != null) fail(find.failure);
            if (failed) return;
            if (find == null) stats.covered++;
            else enter(i, find);
        }
        finish(Integer.MAX_VALUE);
    }

    private void enter(int i, ValleyDiscovery.Find find) {
        find.print();
        int expanded = find.known != null ? find.known.expansions() : ValleyDiscovery.expansions(h, find.radius);
        stats.expansions += expanded;
        if (find.known != null) stats.panelHits++;
        if (find.truncated) stats.unresolved++;
        if (find.proven) stats.proven++;
        if (find.hollow()) {
            stats.windows++;
            var window = new ValleyGroup.Window(i, find, expanded, width, h);
            windows.add(window);
            nextFinish = Math.min(nextFinish, end(window));
            return;
        }
        stats.nativeKept++;
        if (find.known == null && stats.capture != null) {
            int radius = find.radius;
            later(() -> stats.capture.book.deferCold(i, radius, stats.wide.contains(i), expanded));
        }
        stats.workspace.release(find.bytes());
    }

    private int end(ValleyGroup.Window window) { return window.top + 2 * window.radius + 4 * h; }

    private boolean touches(ValleyGroup.Window a, ValleyGroup.Window b) {
        int separation = a.radius + b.radius + 4 * h;
        return Math.abs(a.left + a.radius - b.left - b.radius) <= separation
            && Math.abs(a.top + a.radius - b.top - b.radius) <= separation;
    }

    private void finish(int frontier) {
        nextFinish = Integer.MAX_VALUE;
        int comparisons = 0;
        for (var root : windows) {
            if (root.assigned) continue;
            root.assigned = true;
            group.add(root);
            int last = end(root);
            for (int k = 0; k < group.size(); k++) {
                var a = group.get(k);
                for (var b : windows) {
                    if ((comparisons++ & 4095) == 0) control.check();
                    if (!b.assigned && (!stats.sections || touches(a, b))) {
                        b.assigned = true;
                        group.add(b);
                        last = Math.max(last, end(b));
                    }
                }
            }
            if (last < frontier || frontier == Integer.MAX_VALUE) {
                retire(group.toArray(ValleyGroup.Window[]::new));
                if (failed) return;
                for (var window : group) window.retired = true;
            } else nextFinish = Math.min(nextFinish, last);
            group.clear();
        }
        windows.removeIf(window -> window.retired);
        for (var window : windows) window.assigned = false;
    }

    // Leaves a complete group to be solved, unless the memo knows it.
    private void retire(ValleyGroup.Window[] group) {
        int[] members = new int[group.length];
        var receipt = group[0].receipt;
        for (int j = 0; j < members.length; j++) {
            members[j] = group[j].anchor;
            if (group[j].receipt != receipt) receipt = null;
        }
        if (ValleyReceipts.sameGroup(receipt, members)) {
            var known = receipt;
            stats.groupHits++;
            stats.rows += known.rows();
            stats.rounds += known.rounds();
            later(() -> {
                report(group, known.moves(), 0, true);
                collect(known.moves());
                release(group);
            });
            return;
        }
        stats.groupMiss++;
        try {
            for (var window : group) {
                if (window.receipt == null) continue;
                var find = ValleyDiscovery.again(crew, sampler, stats, window.anchor, window.radius);
                find.print();
                window.take(find);
            }
        } catch (CancellationException stop) {
            throw stop;
        } catch (RuntimeException failure) {
            // An earlier group may fail as well, and then this one was never reached.
            fail(failure);
            return;
        }
        var job = new ValleyGroup(stats, group);
        if (job.rows.node.length > 0) groups.add(job);
        else job.close();
        later(() -> settle(members, job));
    }

    private void settle(int[] members, ValleyGroup job) {
        if (job.failure != null) throw job.failure;
        report(job.windows, job.moves, job.iterateNs, false);
        collect(job.moves);
        stats.rows += job.demands;
        stats.rounds += job.rounds;
        stats.tighter += job.tighter;
        if (stats.capture != null) {
            var book = stats.capture.book;
            var saved = book.saveGroup(members, job.moves, job.demands, job.rounds);
            if (saved != null) {
                for (var window : job.windows) {
                    book.savePanel(stats.inputs, new ValleyReceipts.Panel(window.anchor, window.radius,
                        stats.wide.contains(window.anchor), window.expansions, window.truncated,
                        ValleyHollows.of(window.hot), null, null), saved);
                }
            }
        }
        release(job.windows);
    }

    private void release(ValleyGroup.Window[] group) {
        for (var window : group) {
            stats.workspace.release(window.charge);
            window.hot = null;
            window.cells = null;
        }
    }

    private void collect(int[] moves) {
        for (int i = 0; i < moves.length; i += 2) {
            stats.workspace.claim(128);
            if (result.put(moves[i], moves[i + 1]) != null) throw new IllegalStateException("Overlapping projection groups");
        }
    }

    private void report(ValleyGroup.Window[] group, int[] moves, long iterate, boolean hit) {
        if (!stats.log) return;
        long units = 0;
        for (int j = 1; j < moves.length; j += 2) units += 2L * moves[j];
        System.err.println("RTF_PITS_GROUP origin=" + sampler.origin() + " root=" + group[0].anchor + " hit=" + hit
            + " windows=" + group.length + " moves=" + moves.length / 2 + " returnedUnits=" + units
            + " iterateNs=" + iterate);
        for (var window : group) report(window, group[0].anchor, moves, hit);
    }

    private void report(ValleyGroup.Window window, int root, int[] moves, boolean hit) {
        int moved = 0, edge = 2 * window.radius + 1;
        long units = 0;
        for (int j = 0; j < moves.length; j += 2) {
            int x = moves[j] % width * h - window.left, z = moves[j] / width * h - window.top;
            if (x <= -2 * h || x >= edge - 1 + 2 * h || z <= -2 * h || z >= edge - 1 + 2 * h) continue;
            moved++;
            units += 2L * moves[j + 1];
        }
        System.err.println("RTF_PITS_WINDOW origin=" + sampler.origin() + " anchor=" + window.anchor + " root=" + root
            + " radius=" + window.radius + " hit=" + hit + " surveyNs=" + window.surveyNs + " prepareNs=" + window.prepareNs
            + " trialNs=" + window.trialNs + " trials=" + window.trials + " visits=" + window.visits
            + " rebuilds=" + window.rebuilds + " supportMoves=" + moved + " supportUnits=" + units);
    }

    static boolean within(IntPredicate hot, int edge, int x, int z) {
        return x >= 0 && z >= 0 && x < edge && z < edge && hot.test(z * edge + x);
    }
}
