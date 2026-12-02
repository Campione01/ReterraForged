package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeMap;

/**
 * Retain old drainage through a rise-only stage. Paths may cross any panel. A cap is
 * only a retraction of this stage's lift, and both field boundaries come from the
 * regional spill. Neither the frame edge nor a geometric straight line is an outlet.
 */
final class StitchedRaiseCaps {
    private static final byte MISSING = RegionalSpill.MISSING, WET = RegionalSpill.WET, DRY = RegionalSpill.DRY;
    private static final int[] DX = {-1, 1, 0, 0}, DZ = {0, 0, -1, 1};
    private static final int CACHED_PANELS = 8;

    /**
     * The limits, the origins for which no route was found, every origin with its old spill level, and the
     * origins that the stage lowered below their old spill level, for which no rim can be retracted.
     */
    record Result(Map<Long, Float> limits, int retained, int unresolved, RegionalSpill.Counts panels, List<Long> open,
                  Map<Long, Float> origins, List<Long> sunken) {}

    /**
     * The lift of one stage as its rounds lower it. Each call returns the panels that read differently
     * since the formed surface was last asked for.
     */
    interface Lift {
        /** The formed surface as it reads now. */
        RegionalSpill.Surface formed();

        /** Retracts the lift to these limits. A whole retraction takes all lift from the supports of the limits. */
        boolean[] retract(Map<Long, Float> limits, boolean whole);

        /** Takes all lift from the surroundings of these columns. */
        boolean[] remove(Collection<Long> columns);

        /** Gives up what the stage did on the supports of these columns, which it lowered below their old spill level. */
        default boolean[] release(Collection<Long> columns) {
            throw new UnsupportedOperationException("this stage releases no column");
        }

        /** Takes all lift, so the formed surface equals the earlier one. */
        boolean[] clear();
    }

    /**
     * Measures made, routes and limits over all of them, and how the rounds ended: the measures that were
     * followed by a whole retraction, the columns whose surroundings lost all lift, the sunken columns that
     * were released, whether all lift went, and the origins the last measure still found. The last is zero
     * unless a stage breaks its contract.
     */
    record Outcome(int rounds, int panels, int routes, int unresolved, int columns, int whole, int removedFor,
                   int released, boolean cleared, int left) {}

    private record Origins(long[] columns, float[] crests, float[] ceilings) {}

    private StitchedRaiseCaps() {}

    static Result measure(RegionalSpill.Grid grid, RegionalSpill.Surface earlier, RegionalSpill.Surface formed,
                          boolean[] changed, float depth, RegionalSpill.Workers workers) {
        return measure(grid, earlier, formed, changed, depth, workers, null, false);
    }

    /** With a cache, its plates stand for the earlier or the formed surface. */
    static Result measure(RegionalSpill.Grid grid, RegionalSpill.Surface earlier, RegionalSpill.Surface formed,
                          boolean[] changed, float depth, RegionalSpill.Workers workers,
                          RegionalSpill.Cache cache, boolean earlierIsBase) {
        return plan(RegionalSpill.measure(grid, earlier, formed, changed, workers, cache, earlierIsBase), depth, true,
            workers, null, false);
    }

    /**
     * Measures of one stage whose lift is retracted between them. The first keeps a lifted floor. A
     * column that is still an origin afterwards lost its floor to a retraction beside it, so the later
     * measures retract its route to the old spill level, which holds whatever the floor does.
     */
    static final class Rounds {
        private final RegionalSpill.Grid grid;
        private final RegionalSpill.Surface earlier;
        private final boolean[] changed;
        private final float depth;
        private final RegionalSpill.Workers workers;
        private final RegionalSpill.Cache cache;
        private final boolean earlierIsBase;
        private RegionalSpill spill;
        private Result last;
        private boolean releasing;

        /** With a cache, its plates stand for the earlier surface. */
        Rounds(RegionalSpill.Grid grid, RegionalSpill.Surface earlier, boolean[] changed, float depth,
               RegionalSpill.Workers workers, RegionalSpill.Cache cache) {
            this(grid, earlier, changed, depth, workers, cache, true);
        }

        /** With a cache, its plates stand for the earlier or the formed surface. */
        Rounds(RegionalSpill.Grid grid, RegionalSpill.Surface earlier, boolean[] changed, float depth,
               RegionalSpill.Workers workers, RegionalSpill.Cache cache, boolean earlierIsBase) {
            this.grid = grid;
            this.earlier = earlier;
            this.changed = changed;
            this.depth = depth;
            this.workers = workers;
            this.cache = cache;
            this.earlierIsBase = earlierIsBase;
        }

        /**
         * The stage can lower a column as well as lift a rim, and gives up its work on a column that it
         * lowered into a hollow below its old spill level ({@link Lift#release}).
         */
        Rounds releasing() {
            releasing = true;
            return this;
        }

        Result first(RegionalSpill.Surface formed) {
            spill = RegionalSpill.measure(grid, earlier, formed, changed, workers, cache, earlierIsBase);
            return last = plan(spill, depth, true, workers, null, releasing);
        }

        /**
         * The formed surface reads differently from the last one on the stale panels only. A renewed
         * measure visits only the panels whose read or levels changed, so the origins of the last
         * measure in the panels that stand as they stood are taken over.
         */
        Result next(RegionalSpill.Surface formed, boolean[] stale) {
            RegionalSpill renewed = spill.again(formed, stale);
            spill = renewed != null ? renewed
                : RegionalSpill.measure(grid, earlier, formed, changed, workers, cache, earlierIsBase);
            return last = plan(spill, depth, false, workers, renewed != null ? last : null, releasing);
        }

        /**
         * Measures and retracts until a measure finds no origin. The last measure always confirms the
         * surface that is left.
         *
         * A retraction can leave a new origin beside its route, and its shares can shrink in ever smaller
         * steps, so the ordinary rounds have no bound of their own. From the measure numbered {@code whole}
         * on, a retraction takes all lift from the supports of its limits, so every such round ends the
         * lift of at least one support for good. A sunken origin is released in every round. A round that
         * cannot retract (its origins have no route), or whose retraction and release change nothing, takes
         * all lift from the surroundings of what is left. When
         * that changes nothing either, or at the measure numbered {@code bound}, all lift goes. The formed
         * surface is then the earlier one, which has no origin, and one more measure confirms it.
         */
        Outcome run(Lift lift, int whole, int bound) {
            Result plan = first(lift.formed());
            int rounds = 0, panels = 0, routes = 0, unresolved = 0, columns = 0, wholeRounds = 0, removedFor = 0, released = 0;
            boolean cleared = false;
            while (true) {
                rounds++;
                panels = Math.max(panels, plan.panels().read());
                routes += plan.retained();
                unresolved += plan.unresolved();
                columns += plan.limits().size();
                int left = plan.origins().size();
                if (left == 0 || cleared)
                    return new Outcome(rounds, panels, routes, unresolved, columns, wholeRounds, removedFor, released, cleared, left);
                boolean[] stale = null;
                if (rounds < bound) {
                    if (!plan.limits().isEmpty()) {
                        if (rounds >= whole) wholeRounds++;
                        stale = lift.retract(plan.limits(), rounds >= whole);
                    }
                    if (!plan.sunken().isEmpty()) {
                        released += plan.sunken().size();
                        // The panels of the retraction above are in this answer too.
                        stale = lift.release(plan.sunken());
                    }
                    if (!any(stale)) {
                        var around = new ArrayList<Long>(plan.limits().keySet());
                        around.addAll(plan.open());
                        around.addAll(plan.sunken());
                        removedFor += around.size();
                        stale = lift.remove(around);
                    }
                }
                if (!any(stale)) {
                    stale = lift.clear();
                    cleared = true;
                    // Nothing moved, so the origins of this measure all stand.
                    if (!any(stale))
                        return new Outcome(rounds, panels, routes, unresolved, columns, wholeRounds, removedFor, released, true, left);
                }
                plan = next(lift.formed(), stale);
            }
        }

        private static boolean any(boolean[] stale) {
            if (stale == null) return false;
            for (boolean panel : stale) {
                if (panel) return true;
            }
            return false;
        }
    }

    /**
     * With the measure before, its origins in panels that stand as at that measure are planned again. A sunken
     * origin has no ceiling (NaN): it is not routed.
     */
    private static Result plan(RegionalSpill spill, float depth, boolean keepFloor, RegionalSpill.Workers workers,
                               Result before, boolean releasing) {
        var origins = new ArrayList<Origins>();
        spill.recover(panel -> origins(panel, depth, keepFloor, releasing), origins::add);
        if (before != null && !before.origins().isEmpty()) {
            var grid = spill.grid();
            var low = new HashSet<>(before.sunken());
            var kept = new TreeMap<Long, Float>();
            for (var origin : before.origins().entrySet()) {
                int tx = Math.min(grid.tilesX() - 1, (x(origin.getKey()) - grid.x0()) / grid.stride());
                int tz = Math.min(grid.tilesZ() - 1, (z(origin.getKey()) - grid.z0()) / grid.stride());
                if (spill.unchanged(tx, tz)) kept.put(origin.getKey(), origin.getValue());
            }
            if (!kept.isEmpty()) {
                long[] columns = new long[kept.size()];
                float[] crests = new float[columns.length], ceilings = new float[columns.length];
                int n = 0;
                for (var origin : kept.entrySet()) {
                    columns[n] = origin.getKey();
                    crests[n] = origin.getValue();
                    // After the first measure the ceiling of an origin is its old spill level.
                    ceilings[n++] = low.contains(origin.getKey()) ? Float.NaN : origin.getValue();
                }
                origins.add(new Origins(columns, crests, ceilings));
            }
        }
        var all = new HashMap<Long, Float>();
        for (Origins part : origins) {
            for (int i = 0; i < part.columns.length; i++) all.put(part.columns[i], part.crests[i]);
        }
        var passes = new Passes(spill);
        var limits = new HashMap<Long, Float>();
        var known = new HashMap<Long, Float>();
        var open = new ArrayList<Long>();
        var sunken = new ArrayList<Long>();
        int retained = 0, unresolved = 0;
        workers.phase("routes");
        for (Origins part : origins) {
            workers.control().check();
            for (int i = 0; i < part.columns.length; i++) {
                long origin = part.columns[i];
                float ceiling = part.ceilings[i];
                if (Float.isNaN(ceiling)) {
                    sunken.add(origin);
                    continue;
                }
                if (known.getOrDefault(origin, Float.POSITIVE_INFINITY) <= ceiling) continue;
                if (retain(origin, part.crests[i], ceiling, passes, known, limits, workers.control())) {
                    retained++;
                } else {
                    unresolved++;
                    open.add(origin);
                }
            }
        }
        passes.release();
        workers.phase(null);
        return new Result(limits, retained, unresolved, spill.counts(), open, all, sunken);
    }

    /**
     * Columns that the stage closed by more than the depth: old open columns, and old hollows that it
     * deepened by more than the closure depth. A column that was not dry before had no hollow, so it counts
     * as an open one, as the join counts it. Where the spill level did not rise above the old one, the
     * stage lowered the column itself. Such a column is an origin only for a stage that releases.
     */
    private static Origins origins(RegionalSpill.Panel p, float depth, boolean keepFloor, boolean releasing) {
        long[] columns = new long[16];
        float[] crests = new float[16], ceilings = new float[16];
        int n = 0;
        for (int j = 0; j < p.nz; j++) {
            for (int i = 0; i < p.nx; i++) {
                int k = j * p.edge + i;
                float oldCrest = p.oldLevel[k];
                if (p.type[k] != DRY) continue;
                float before = p.oldType[k] == DRY ? oldCrest - p.oldGround[k] : 0f, after = p.level[k] - p.ground[k];
                if (after <= depth || before > SpillClosure.CLOSED_DEPTH && after - before <= SpillClosure.CLOSED_DEPTH)
                    continue;
                // If the stage lifted the pocket floor as well as its rim, keep its
                // new floor. Only the extra height blocking that floor needs retraction.
                float ceiling = keepFloor ? Math.max(oldCrest, p.ground[k]) : oldCrest;
                if (p.level[k] <= ceiling) {
                    if (!releasing) continue;
                    ceiling = Float.NaN;
                }
                if (n == columns.length) {
                    columns = Arrays.copyOf(columns, 2 * n);
                    crests = Arrays.copyOf(crests, 2 * n);
                    ceilings = Arrays.copyOf(ceilings, 2 * n);
                }
                columns[n] = key(p.x0 + i, p.z0 + j);
                crests[n] = oldCrest;
                ceilings[n++] = ceiling;
            }
        }
        return n == 0 ? null
            : new Origins(Arrays.copyOf(columns, n), Arrays.copyOf(crests, n), Arrays.copyOf(ceilings, n));
    }

    /**
     * Search the ground that drained the origin before: the earlier columns no higher than its old
     * spill level. A route over higher earlier ground would leave the old valley, and the ground
     * lowered beside it could no longer drain into it. Costs prefer short paths and avoid climbs
     * and large lift retractions. The terminal is a real outlet or a column with a certified
     * formed escape at the ceiling.
     */
    private static boolean retain(long origin, float crest, float ceiling, Passes passes,
                                  Map<Long, Float> known, Map<Long, Float> limits, SolveControl control) {
        var index = new HashMap<Long, Step>();
        var todo = new PriorityQueue<Step>(Comparator.comparingDouble(Step::cost).thenComparingLong(Step::column));
        var start = new Step(origin, null, 0);
        index.put(origin, start);
        todo.add(start);
        int checked = 0;
        while (!todo.isEmpty()) {
            if ((++checked & 4095) == 0) control.check();
            Step step = todo.remove();
            if (index.get(step.column) != step) continue;
            Point here = passes.point(step.column);
            if (here.formedLevel <= ceiling || known.getOrDefault(step.column, Float.POSITIVE_INFINITY) <= ceiling) {
                for (Step p = step; p != null; p = p.previous) {
                    long k = p.column;
                    Point column = passes.point(k);
                    if (column.afterType == DRY && column.afterGround > ceiling)
                        limits.merge(k, ceiling, Math::min);
                    known.merge(k, ceiling, Math::min);
                }
                return true;
            }
            for (int i = 0; i < DX.length; i++) {
                long k = key(x(step.column) + DX[i], z(step.column) + DZ[i]);
                Point next = passes.point(k);
                if (next.afterType == WET || next.afterType == MISSING) {
                    if (next.formedLevel > ceiling) continue;
                } else if (next.beforeType != DRY || next.beforeGround > crest) continue;

                double cost = step.cost + 1
                    + Math.max(0, next.beforeGround - here.beforeGround)
                    + 2 * Math.max(0, next.afterGround - ceiling);
                Step old = index.get(k);
                if (old == null || cost < old.cost) {
                    var route = new Step(k, step, cost);
                    index.put(k, route);
                    todo.add(route);
                }
            }
        }
        return false;
    }

    private static long key(int x, int z) { return DrainageJoins.key(x, z); }
    private static int x(long p) { return (int) p; }
    private static int z(long p) { return (int) (p >> 32); }

    private record Step(long column, Step previous, double cost) {}
    private record Point(byte beforeType, byte afterType, float beforeGround, float afterGround, float formedLevel) {}

    private static final class Passes {
        private static final Point OUTSIDE = new Point(MISSING, MISSING, 0, 0, Float.NEGATIVE_INFINITY);
        final RegionalSpill spill;
        final RegionalSpill.Grid grid;
        final LinkedHashMap<Long, RegionalSpill.Panel> cache = new LinkedHashMap<>(CACHED_PANELS + 1, 0.75f, true);

        Passes(RegionalSpill spill) {
            this.spill = spill;
            grid = spill.grid();
        }

        void release() {
            for (var panel : cache.values()) spill.release(panel);
            cache.clear();
        }

        Point point(long column) {
            int dx = x(column) - grid.x0(), dz = z(column) - grid.z0();
            if (dx < 0 || dz < 0 || dx >= grid.width() || dz >= grid.height()) return OUTSIDE;
            int tx = Math.min(grid.tilesX() - 1, dx / grid.stride());
            int tz = Math.min(grid.tilesZ() - 1, dz / grid.stride());
            if (!spill.covers(tx, tz)) {
                // A shared border column belongs to every panel around it. A route can only stand on
                // a wet or missing one where the panel that starts there was never read.
                boolean west = tx > 0 && dx == tx * grid.stride(), north = tz > 0 && dz == tz * grid.stride();
                if (west && spill.covers(tx - 1, tz)) tx--;
                else if (north && spill.covers(tx, tz - 1)) tz--;
                else if (west && north && spill.covers(tx - 1, tz - 1)) {
                    tx--;
                    tz--;
                } else throw new IllegalStateException("A drainage route left the panels the spill read");
            }
            int k = (dz - tz * grid.stride()) * grid.edge() + dx - tx * grid.stride();
            long panel = key(tx, tz);
            RegionalSpill.Panel pair = cache.get(panel);
            if (pair == null) {
                pair = cache.size() == CACHED_PANELS ? cache.pollFirstEntry().getValue() : spill.panel();
                spill.load(tx, tz, pair);
                cache.put(panel, pair);
            }
            float a = pair.oldType[k] == DRY ? pair.oldGround[k] : 0;
            float b = pair.type[k] == DRY ? pair.ground[k] : 0;
            return new Point(pair.oldType[k], pair.type[k], a, b, pair.level[k]);
        }
    }
}
