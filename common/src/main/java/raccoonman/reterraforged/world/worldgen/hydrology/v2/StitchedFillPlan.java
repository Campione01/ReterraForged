package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.TreeMap;

/**
 * Fill the globally new dry closures to the stitched spill level, with their margins: the dry columns up to
 * the closure depth below their spill level that are connected to a new closure through such columns.
 * Without them a fill would stop half a block below its own level and stand as a step above its rim. An old
 * hollow that the formed surface deepens is filled with the new closure beside it. Where there is none, only
 * its rim rose, and the old hollow rises by as much: it keeps the depth and the shape the base terrain gave it.
 * An old hollow that these fills enclose fills to their level, or it would stand as a pit in level ground.
 */
final class StitchedFillPlan {
    /**
     * The heights, the new closures among them, their margins, the deepened old hollows, those of the
     * deepened that rise by their growth only, and the columns of old hollows that the fills enclose.
     */
    record Plan(Map<Long, Double> heights, int fresh, int margin, int deepened, int grown, int enclosed, double volume,
                float deepest, RegionalSpill.Counts panels) {}

    /**
     * The first columns are new closures, then margins, then deepened old hollows with the heights that keep
     * their old depths. The crossing columns lie on the border of the panel and belong to a new closure or
     * its margin, so the margin may go on in the panels that share them.
     */
    private record Part(int tx, int tz, long[] columns, float[] levels, float[] ground, int fresh, int margin, float[] kept,
                        long[] crossing) {}

    private record Hollow(float level, float ground, float kept) {}

    /**
     * One connected piece, inside one panel, of the ground that the fills leave below its spill level. It is
     * open where it touches anything but such ground and columns filled to their level. The crossing columns
     * lie on the border of the panel, so the piece may go on in the panels that share them.
     */
    private record Hole(int tx, int tz, long[] columns, float[] levels, float[] ground, long[] crossing, boolean open) {}

    private static final byte FRESH = 1, SHALLOW = 2, SEEN = 4;
    /**
     * The belt outlets bound a new closure at this depth (BeltRestoration.OUTLET_DEPTH), and with it the join
     * fills. An enclosed hollow with a column deeper below its level stays, so this rule keeps that bound.
     */
    private static final float ENCLOSED_DEPTH = 4f;

    private StitchedFillPlan() {}

    static Plan measure(RegionalSpill.Grid grid, RegionalSpill.Surface earlier, RegionalSpill.Surface formed,
                        boolean[] changed, RegionalSpill.Workers workers) {
        return measure(grid, earlier, formed, changed, workers, null);
    }

    /** With a cache, its plates stand for the formed surface. */
    static Plan measure(RegionalSpill.Grid grid, RegionalSpill.Surface earlier, RegionalSpill.Surface formed,
                        boolean[] changed, RegionalSpill.Workers workers, RegionalSpill.Cache cache) {
        var spill = RegionalSpill.measure(grid, earlier, formed, changed, workers, cache, false);
        var heights = new HashMap<Long, Double>();
        // Sorted, so the sums below do not depend on the hash order.
        var hollows = new TreeMap<Long, Hollow>();
        double[] volume = new double[1];
        float[] deepest = new float[1];
        int[] count = new int[2];
        // Per panel: the border columns its margins reached, and those handed over from which a margin goes on into it.
        var reached = new HashMap<Integer, HashSet<Long>>();
        var seeds = new TreeMap<Integer, HashSet<Long>>();
        spill.recover(panel -> fills(panel, null), part -> {
            for (int i = 0; i < part.columns.length; i++) {
                if (i < part.fresh + part.margin) {
                    fill(heights, part.columns[i], part.levels[i], part.ground[i], volume, deepest);
                    count[i < part.fresh ? 0 : 1]++;
                } else if (hollows.put(part.columns[i],
                        new Hollow(part.levels[i], part.ground[i], part.kept[i - part.fresh - part.margin])) != null) {
                    throw new IllegalStateException("Two panels fill one column");
                }
            }
            cross(grid, part.tx, part.tz, part.crossing, seeds, reached);
        });
        // A margin that reaches the border of its panel goes on in the panels that share the border column,
        // also where the two surfaces read the same.
        while (!seeds.isEmpty()) {
            workers.control().check();
            var round = new TreeMap<>(seeds);
            seeds.clear();
            int[] panels = new int[round.size()];
            int n = 0;
            for (var entry : round.entrySet()) {
                panels[n++] = entry.getKey();
                reached.computeIfAbsent(entry.getKey(), k -> new HashSet<>()).addAll(entry.getValue());
            }
            spill.recover(panels, SeamDemand.Reason.MARGIN, panel -> fills(panel, round.get(panel.tz * grid.tilesX() + panel.tx)), part -> {
                for (int i = 0; i < part.columns.length; i++) {
                    fill(heights, part.columns[i], part.levels[i], part.ground[i], volume, deepest);
                    count[1]++;
                }
                cross(grid, part.tx, part.tz, part.crossing, seeds, reached);
            });
        }
        // The hollows that rise by their growth only: they still lie below their level.
        var rose = new HashSet<Long>();
        var seen = new HashSet<Long>();
        var todo = new ArrayDeque<Long>();
        var members = new ArrayList<Long>();
        for (long first : hollows.keySet()) {
            if (!seen.add(first)) continue;
            // One connected old hollow. It fills to the level where it borders a new closure.
            members.clear();
            todo.add(first);
            boolean beside = false;
            while (!todo.isEmpty()) {
                long at = todo.poll();
                members.add(at);
                int x = (int) at, z = (int) (at >> 32);
                for (int k = 0; k < 4; k++) {
                    long next = DrainageJoins.key(x + (k == 0 ? -1 : k == 1 ? 1 : 0), z + (k == 2 ? -1 : k == 3 ? 1 : 0));
                    if (hollows.containsKey(next)) {
                        if (seen.add(next)) todo.add(next);
                    } else if (heights.containsKey(next)) {
                        // Not an old hollow, so it is a new closure or its margin.
                        beside = true;
                    }
                }
            }
            for (long at : members) {
                Hollow hollow = hollows.get(at);
                float to = beside ? hollow.level : hollow.kept;
                fill(heights, at, to, hollow.ground, volume, deepest);
                if (!beside) rose.add(at);
            }
        }
        int enclosed = enclose(grid, spill, workers, heights, rose, volume, deepest);
        return new Plan(heights, count[0], count[1], hollows.size(), rose.size(), enclosed, volume[0], deepest[0],
            spill.counts());
    }

    /**
     * An old hollow that grew by no more than the closure depth is left as it is, and one that only its rim
     * deepened rises by its growth. Where the fills enclose such ground, that leaves a pit in level ground
     * whose wall the fill made. It fills to the level too: a connected piece of dry ground below its spill
     * level that the fills left there, every neighbour of which is a column filled to its level.
     * Neighbouring columns below their spill levels share one level, so the piece stands below the level of
     * the fill around it. A piece that touches water, missing ground or ground at its own level is not
     * enclosed and stays. So does a piece that a join fill would have to fill deeper than a new closure can
     * be. Returns the columns filled that no fill held before.
     */
    private static int enclose(RegionalSpill.Grid grid, RegionalSpill spill, RegionalSpill.Workers workers,
                               Map<Long, Double> heights, HashSet<Long> rose, double[] volume, float[] deepest) {
        int stride = grid.stride();
        // A piece starts at an unfilled column beside a filled one. Per panel, as the seeds of the margins.
        var starts = new TreeMap<Integer, HashSet<Long>>();
        for (long column : heights.keySet()) {
            int x = (int) column, z = (int) (column >> 32);
            for (int k = 0; k < 4; k++) {
                int nx = x + (k == 0 ? -1 : k == 1 ? 1 : 0), nz = z + (k == 2 ? -1 : k == 3 ? 1 : 0);
                long next = DrainageJoins.key(nx, nz);
                if (heights.containsKey(next)) continue;
                int dx = nx - grid.x0(), dz = nz - grid.z0();
                if (dx < 0 || dz < 0 || dx >= grid.width() || dz >= grid.height()) continue;
                for (int tz = Math.max(0, (dz - 1) / stride); tz <= Math.min(grid.tilesZ() - 1, dz / stride); tz++) {
                    for (int tx = Math.max(0, (dx - 1) / stride); tx <= Math.min(grid.tilesX() - 1, dx / stride); tx++) {
                        // A panel outside the read set shares no dry column with it.
                        if (spill.covers(tx, tz)) starts.computeIfAbsent(tz * grid.tilesX() + tx, p -> new HashSet<>()).add(next);
                    }
                }
            }
        }
        var reached = new HashMap<Integer, HashSet<Long>>();
        var pieces = new ArrayList<Hole>();
        // The first piece that holds a border column. Pieces that share one are one hollow.
        var holder = new HashMap<Long, Integer>();
        var joined = new Joined();
        while (!starts.isEmpty()) {
            workers.control().check();
            var round = new TreeMap<>(starts);
            starts.clear();
            int[] panels = new int[round.size()];
            int n = 0;
            for (var entry : round.entrySet()) {
                panels[n++] = entry.getKey();
                reached.computeIfAbsent(entry.getKey(), k -> new HashSet<>()).addAll(entry.getValue());
            }
            // The fills are only read here, by every worker.
            spill.recover(panels, SeamDemand.Reason.ENCLOSURE, panel -> holes(panel, round.get(panel.tz * grid.tilesX() + panel.tx), heights, rose),
                found -> {
                    for (Hole piece : found) {
                        int id = pieces.size();
                        pieces.add(piece);
                        joined.add();
                        for (long column : piece.crossing) {
                            Integer other = holder.putIfAbsent(column, id);
                            if (other != null) joined.join(id, other);
                        }
                        cross(grid, piece.tx, piece.tz, piece.crossing, starts, reached);
                    }
                });
        }
        boolean[] open = new boolean[pieces.size()];
        for (int i = 0; i < open.length; i++) {
            if (pieces.get(i).open) open[joined.root(i)] = true;
        }
        // Sorted, so the sums do not depend on the order in which the pieces were found.
        var columns = new TreeMap<Long, Hollow>();
        for (int i = 0; i < open.length; i++) {
            if (open[joined.root(i)]) continue;
            Hole piece = pieces.get(i);
            for (int k = 0; k < piece.columns.length; k++) {
                if (columns.put(piece.columns[k], new Hollow(piece.levels[k], piece.ground[k], 0f)) != null)
                    throw new IllegalStateException("Two panels fill one column");
            }
        }
        int added = 0;
        for (var entry : columns.entrySet()) {
            Hollow hollow = entry.getValue();
            // A hollow that rose by its growth only goes on to the level.
            Double before = heights.remove(entry.getKey());
            if (before == null) added++;
            else {
                volume[0] -= before - hollow.ground;
                rose.remove(entry.getKey());
            }
            fill(heights, entry.getKey(), hollow.level, hollow.ground, volume, deepest);
        }
        return added;
    }

    /** The pieces that start at the seed columns of one panel. */
    private static ArrayList<Hole> holes(RegionalSpill.Panel p, HashSet<Long> seeds, Map<Long, Double> heights,
                                         HashSet<Long> rose) {
        int edge = p.edge;
        long[] starts = new long[seeds.size()];
        int count = 0;
        for (long seed : seeds) starts[count++] = seed;
        Arrays.sort(starts);
        boolean[] seen = null;
        int[] stack = new int[256];
        ArrayList<Hole> found = null;
        for (long seed : starts) {
            int start = ((int) (seed >> 32) - p.z0) * edge + (int) seed - p.x0;
            if (seen != null && seen[start]) continue;
            if (!rose.contains(seed) && (heights.containsKey(seed) || !below(p, start))) continue;
            if (seen == null) seen = new boolean[edge * edge];
            Columns columns = new Columns(), crossing = new Columns();
            boolean open = false;
            int top = 0;
            stack[top++] = start;
            seen[start] = true;
            while (top != 0) {
                int q = stack[--top], x = q % edge, z = q / edge;
                long column = DrainageJoins.key(p.x0 + x, p.z0 + z);
                if (x == 0 || z == 0 || x == edge - 1 || z == edge - 1) crossing.add(column, 0f, 0f);
                if (p.level[q] - p.ground[q] > ENCLOSED_DEPTH) open = true;
                // A shared row or column belongs to the panel that starts on it.
                if (x < p.nx && z < p.nz && !open) {
                    if (!Float.isFinite(p.level[q])) throw new IllegalStateException("Dry pocket lacks a finite spill");
                    columns.add(column, p.level[q], p.ground[q]);
                }
                for (int k = 0; k < 4; k++) {
                    int nx = x + (k == 0 ? -1 : k == 1 ? 1 : 0), nz = z + (k == 2 ? -1 : k == 3 ? 1 : 0);
                    // Beyond the border the panels that share it look.
                    if (nx < 0 || nz < 0 || nx >= edge || nz >= edge) continue;
                    int n = nz * edge + nx;
                    if (seen[n]) continue;
                    Long next = DrainageJoins.key(p.x0 + nx, p.z0 + nz);
                    boolean filled = heights.containsKey(next);
                    // A column filled to its level bounds the piece. A hollow that rose by its growth only is part of it.
                    if (filled && !rose.contains(next)) continue;
                    if (!filled) {
                        // Water or missing ground beside the piece.
                        boolean wet = p.type[n] != RegionalSpill.DRY;
                        // Ground at its own level: the fills do not enclose the piece.
                        boolean rim = !wet && !(p.level[n] > p.ground[n]);
                        if (wet || rim) {
                            open = true;
                            continue;
                        }
                    }
                    seen[n] = true;
                    if (top == stack.length) stack = Arrays.copyOf(stack, 2 * top);
                    stack[top++] = n;
                }
            }
            if (found == null) found = new ArrayList<>();
            int size = open ? 0 : columns.size;
            found.add(new Hole(p.tx, p.tz, Arrays.copyOf(columns.columns, size), Arrays.copyOf(columns.levels, size),
                Arrays.copyOf(columns.ground, size), Arrays.copyOf(crossing.columns, crossing.size), open));
        }
        return found;
    }

    private static boolean below(RegionalSpill.Panel p, int q) {
        return p.type[q] == RegionalSpill.DRY && p.level[q] > p.ground[q];
    }

    /** Pieces that share a border column, as one set. */
    private static final class Joined {
        private int[] parent = new int[16];
        private int size;

        void add() {
            if (size == parent.length) parent = Arrays.copyOf(parent, 2 * size);
            parent[size] = size++;
        }

        int root(int i) {
            while (parent[i] != i) {
                parent[i] = parent[parent[i]];
                i = parent[i];
            }
            return i;
        }

        void join(int a, int b) {
            parent[root(a)] = root(b);
        }
    }

    private static void fill(Map<Long, Double> heights, long column, float to, float ground, double[] volume, float[] deepest) {
        if (heights.put(column, (double) to) != null) throw new IllegalStateException("Two panels fill one column");
        float depth = to - ground;
        volume[0] += depth;
        deepest[0] = Math.max(deepest[0], depth);
    }

    /** Hands each crossing column of a panel to the other panels that share it, unless they reached it themselves. */
    private static void cross(RegionalSpill.Grid grid, int px, int pz, long[] crossing, Map<Integer, HashSet<Long>> seeds,
                              Map<Integer, HashSet<Long>> reached) {
        if (crossing.length == 0) return;
        int stride = grid.stride(), own = pz * grid.tilesX() + px;
        var mine = reached.computeIfAbsent(own, k -> new HashSet<>());
        var waiting = seeds.get(own);
        for (long column : crossing) {
            mine.add(column);
            if (waiting != null) waiting.remove(column);
        }
        if (waiting != null && waiting.isEmpty()) seeds.remove(own);
        for (long column : crossing) {
            int dx = (int) column - grid.x0(), dz = (int) (column >> 32) - grid.z0();
            for (int tz = Math.max(0, (dz - 1) / stride); tz <= Math.min(grid.tilesZ() - 1, dz / stride); tz++) {
                for (int tx = Math.max(0, (dx - 1) / stride); tx <= Math.min(grid.tilesX() - 1, dx / stride); tx++) {
                    int panel = tz * grid.tilesX() + tx;
                    if (panel == own) continue;
                    var theirs = reached.get(panel);
                    if (theirs == null || !theirs.contains(column)) seeds.computeIfAbsent(panel, k -> new HashSet<>()).add(column);
                }
            }
        }
    }

    /**
     * Without seeds: the new closures of the panel, the margins connected to them inside the panel, and its
     * deepened old hollows. With seeds: only the margins that go on from the seed columns.
     */
    private static Part fills(RegionalSpill.Panel p, HashSet<Long> seeds) {
        int edge = p.edge;
        Columns closures = new Columns(), margin = new Columns(), old = new Columns(), crossing = new Columns();
        float[] kept = new float[16];
        boolean any = false;
        for (int z = 0; z < edge && seeds == null; z++) {
            for (int x = 0; x < edge; x++) {
                int q = z * edge + x;
                boolean fresh = SpillClosure.fresh(p.oldType[q], p.oldGround[q], p.oldLevel[q],
                    p.type[q], p.ground[q], p.level[q]);
                if (!fresh && !SpillClosure.deepened(p.oldType[q], p.oldGround[q], p.oldLevel[q],
                    p.type[q], p.ground[q], p.level[q])) continue;
                float target = p.level[q];
                if (!Float.isFinite(target)) throw new IllegalStateException("Dry pocket lacks a finite spill");
                any |= fresh;
                // A shared row or column belongs to the panel that starts on it.
                if (x >= p.nx || z >= p.nz) continue;
                long column = DrainageJoins.key(p.x0 + x, p.z0 + z);
                if (fresh) {
                    // Raising a column to at most its own spill level cannot raise another spill.
                    closures.add(column, target, p.ground[q]);
                } else {
                    if (old.size == kept.length) kept = Arrays.copyOf(kept, 2 * old.size);
                    // The height at which the hollow is as deep below the new level as it was below the old one.
                    kept[old.size] = SpillClosure.kept(p.oldGround[q], p.oldLevel[q], p.level[q]);
                    old.add(column, target, p.ground[q]);
                }
            }
        }
        if (seeds != null || any) {
            // New closures and the shallow columns a margin can run through, shared rows and columns included.
            byte[] kind = new byte[edge * edge];
            for (int q = 0; q < kind.length; q++) {
                if (p.type[q] != RegionalSpill.DRY) continue;
                float depth = p.level[q] - p.ground[q];
                if (!(depth > 0f)) continue;
                if (depth <= SpillClosure.CLOSED_DEPTH) kind[q] = SHALLOW;
                else if (SpillClosure.fresh(p.oldType[q], p.oldGround[q], p.oldLevel[q], p.type[q], p.ground[q], p.level[q]))
                    kind[q] = FRESH;
            }
            int[] stack = new int[256];
            for (int start = 0; start < kind.length; start++) {
                if (kind[start] == 0 || (kind[start] & SEEN) != 0) continue;
                // A margin starts at a new closure of this panel, or at a column that another panel handed over.
                if (seeds == null ? kind[start] != FRESH
                        : !seeds.contains(DrainageJoins.key(p.x0 + start % edge, p.z0 + start / edge))) continue;
                int top = 0;
                stack[top++] = start;
                kind[start] |= SEEN;
                while (top != 0) {
                    int q = stack[--top], x = q % edge, z = q / edge;
                    long column = DrainageJoins.key(p.x0 + x, p.z0 + z);
                    if ((kind[q] & SHALLOW) != 0 && x < p.nx && z < p.nz) {
                        if (!Float.isFinite(p.level[q])) throw new IllegalStateException("Dry pocket lacks a finite spill");
                        margin.add(column, p.level[q], p.ground[q]);
                    }
                    if (x == 0 || z == 0 || x == edge - 1 || z == edge - 1) crossing.add(column, p.level[q], 0f);
                    for (int k = 0; k < 4; k++) {
                        int nx = x + (k == 0 ? -1 : k == 1 ? 1 : 0), nz = z + (k == 2 ? -1 : k == 3 ? 1 : 0);
                        if (nx < 0 || nz < 0 || nx >= edge || nz >= edge) continue;
                        int n = nz * edge + nx;
                        // Neighbouring columns that lie below their spill levels share one level.
                        if (kind[n] == 0 || (kind[n] & SEEN) != 0) continue;
                        kind[n] |= SEEN;
                        if (top == stack.length) stack = Arrays.copyOf(stack, 2 * top);
                        stack[top++] = n;
                    }
                }
            }
        }
        int n = closures.size + margin.size + old.size;
        if (n == 0 && crossing.size == 0) return null;
        long[] columns = new long[n];
        float[] levels = new float[n], ground = new float[n];
        closures.copy(columns, levels, ground, 0);
        margin.copy(columns, levels, ground, closures.size);
        old.copy(columns, levels, ground, closures.size + margin.size);
        return new Part(p.tx, p.tz, columns, levels, ground, closures.size, margin.size, Arrays.copyOf(kept, old.size),
            Arrays.copyOf(crossing.columns, crossing.size));
    }

    private static final class Columns {
        long[] columns = new long[16];
        float[] levels = new float[16], ground = new float[16];
        int size;

        void add(long column, float level, float height) {
            if (size == columns.length) {
                columns = Arrays.copyOf(columns, 2 * size);
                levels = Arrays.copyOf(levels, 2 * size);
                ground = Arrays.copyOf(ground, 2 * size);
            }
            columns[size] = column;
            levels[size] = level;
            ground[size++] = height;
        }

        void copy(long[] toColumns, float[] toLevels, float[] toGround, int at) {
            System.arraycopy(columns, 0, toColumns, at, size);
            System.arraycopy(levels, 0, toLevels, at, size);
            System.arraycopy(ground, 0, toGround, at, size);
        }
    }
}
