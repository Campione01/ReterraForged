package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/**
 * Carries a settled flood over a refinement of its layout. The surface is the same, so only the rows on and around the
 * split supports have new faces. A label (level, flat rank) is right when it equals the best offer of its neighbours.
 * Offers grow strictly along every reverse step, so only one set of labels satisfies that everywhere: the one
 * {@link RegularFloodTiles} finds from scratch. Labels that miss their best offer are settled in label order, after
 * Ramalingam and Reps, first in alternating tiles and then over the whole layout.
 * <p>
 * Signed zeros would make equal labels differ in their bits. The caller floods such a surface from scratch.
 */
final class RegularFloodUpdate {
    private static final int SAME = 0, TOUCHED = 1, MOVED = 2;
    private static final int SPLIT = -2, UNQUEUED = -1, NOWHERE = -1;
    private static final int TILE_PHASES = 4;
    // Steps of a tile before it takes part in the first phase.
    private static final int LAND = 0, FACES = 1, PHASES = 2;
    // Nodes per task of a pass over the layout. A paused or narrowed solve gives way between tasks.
    private static final int CHUNK = 1 << 15;
    // Leased boundary changes per tile, as many as the rows along both neighbours have nodes in a layout 4096 nodes wide.
    // A node is listed again for every change at the edge that reaches it.
    private static final int BOUNDARY_CHANGES = 8192;

    /** Allowance in bytes for the boundary lists of all tiles, which last for one round. One worker has one tile and no list. */
    static long scratchBytes(int workers) {
        return workers <= 1 ? 0L : RegularFlow.MAX_BANDS * AdaptiveLeaves.arrayBytes((long) Integer.BYTES * BOUNDARY_CHANGES);
    }

    private static final long NONE = key(Float.POSITIVE_INFINITY, -1);

    private final RegularFlow flow;
    private final RegularPoll poll;
    private final int lo, hi;
    private final float[] height, level;
    // Scratch columns of the flood: change marks per node, rows to revise, and one queue per tile with a slot per node.
    private final int[] rank, marks, rows, nodes, position;
    private final long[] keys;
    // Held only while this tile is settled.
    private RegularFaces.Cursor near, row;
    private int[] outside = new int[0];
    private int size, pending, reused, crossings;
    private int lost = NOWHERE, closed = NOWHERE;

    private RegularFloodUpdate(RegularFlow flow, RegularPoll poll, int lo, int hi) {
        this.flow = flow;
        this.poll = poll;
        this.lo = lo;
        this.hi = hi;
        height = flow.height;
        level = flow.level;
        rank = flow.rank;
        marks = flow.basin;
        rows = flow.order;
        nodes = flow.portNodes;
        position = flow.selected;
        keys = flow.area;
    }

    private void open() {
        near = flow.grid.cursor();
        row = flow.grid.cursor();
    }

    /**
     * Resolves {@code flow}, whose layout refines the one with {@code before} nodes that the columns still describe.
     * False if the layouts do not match. Only scratch columns have changed then.
     */
    static boolean resume(RegularFlow flow, RowParallel workers, int before) {
        if (!carry(flow, workers, before)) return false;
        var poll = new RegularPoll(flow.mesh.grid.control);
        // Whole strips of the layout. A row only reaches into the strips above and below its own.
        var tiles = new RegularFloodUpdate[flow.strips.length - 1];
        for (int t = 0; t < tiles.length; t++) tiles[t] = new RegularFloodUpdate(flow, poll, flow.strips[t], flow.strips[t + 1]);
        int phases = tiles.length == 1 ? 0 : TILE_PHASES;
        flow.inSteps(workers, PHASES + phases, (t, step) -> {
            var tile = tiles[t];
            if (step == LAND) tile.land();
            else if (step == FACES) tile.faces();
            // Two tiles of one phase never touch, so each reads settled neighbours on both sides.
            else if ((step - PHASES + t) % 2 == 0) {
                tile.open();
                tile.crossings = 0;
                if (step - PHASES < 2) tile.seed(tile);
                if (t > 0) tile.adopt(tiles[t - 1]);
                if (t + 1 < tiles.length) tile.adopt(tiles[t + 1]);
                tile.settle(false);
            }
        });
        for (var tile : tiles) {
            flow.reused += tile.reused;
            flow.unresolved += tile.pending;
        }
        var all = new RegularFloodUpdate(flow, poll, 0, flow.n);
        all.open();
        if (phases == 0) all.seed(tiles[0]);
        else for (int t = (phases - 1) % 2; t < tiles.length; t += 2) all.adopt(tiles[t]);
        flow.global = all.settle(true);
        EvolutionMetrics.mark(workers, "engineReceivers");
        receivers(flow, workers, tiles);
        return true;
    }

    // A split leaf left its origin and side in the two scratch columns and a complemented rank.
    private static boolean carry(RegularFlow f, RowParallel workers, int before) {
        var mesh = f.mesh;
        var grid = mesh.grid;
        var poll = new RegularPoll(grid.control);
        int[] splits = f.order, shift = f.portNodes, map = f.selected, ranks = f.basin;
        long[] children = f.area;
        int[] counts = new int[Math.ceilDiv(before, CHUNK)];
        f.forTasks(workers, counts.length, c -> {
            int from = c * CHUNK, put = from;
            for (int i = from, to = from + Math.min(before - from, CHUNK); i < to; i++) {
                if ((i & 4095) == 0) poll.check();
                if (f.rank[i] >= 0) continue;
                children[put] = children(mesh, f.basin[i], f.selected[i]);
                splits[put++] = i;
            }
            counts[c] = put - from;
        });
        int size = 0, added = 0;
        for (int c = 0; c < counts.length; c++) {
            for (int k = c * CHUNK, end = k + counts[c]; k < end; k++) {
                if ((k & 4095) == 0) grid.control.check();
                int first = (int) (children[k] >>> 32), more = (int) children[k];
                if (first != splits[k] + added || size + 1 == shift.length) return false;
                splits[size] = splits[k];
                shift[size++] = added;
                added += more;
            }
        }
        if (before + added != f.n) return false;
        shift[size] = added;
        // A split support stays in its strip, so the strips of this layout tell where they began in the one before.
        int[] was = new int[f.strips.length], done = new int[was.length];
        for (int t = 0; t < was.length; t++) {
            done[t] = splitsBefore(splits, shift, size, f.strips[t]);
            was[t] = f.strips[t] - shift[done[t]];
        }
        f.inSteps(workers, 2, (t, step) -> {
            if (step == 0) {
                for (int i = was[t], k = done[t]; i < was[t + 1]; i++) {
                    if ((i & 4095) == 0) poll.check();
                    if (k < done[t + 1] && splits[k] == i) {
                        map[i] = SPLIT;
                        k++;
                    } else map[i] = i + shift[k];
                }
                return;
            }
            // The new ordinals can overlap the old ones, so everything passes through a column that is rebuilt anyway,
            // and land() takes it back.
            for (int i = was[t], k = done[t]; i < was[t + 1]; i++) {
                if ((i & 4095) == 0) poll.check();
                int at = map[i];
                if (at == SPLIT) {
                    at = i + shift[k];
                    int end = i + 1 + shift[++k];
                    Arrays.fill(f.height, at, end, Float.POSITIVE_INFINITY);
                    Arrays.fill(ranks, at, end, -1);
                    Arrays.fill(children, at, end, SPLIT);
                    continue;
                }
                f.height[at] = f.level[i];
                ranks[at] = f.rank[i];
                int r = f.recv[i];
                children[at] = r < 0 ? -1 : map[r];
            }
        });
        return true;
    }

    private void land() {
        for (int i = lo; i < hi; i++) {
            if ((i & 4095) == 0) poll.check();
            level[i] = height[i];
            rank[i] = marks[i];
            flow.recv[i] = (int) keys[i];
            height[i] = flow.grid.surface[flow.mesh.anchor(i)];
            marks[i] = SAME;
            position[i] = UNQUEUED;
        }
    }

    // The leaves of a split support are consecutive. High word: the first one, low word: how many more there are.
    private static long children(RegularGrid.Layout mesh, int origin, int side) {
        int first = Integer.MAX_VALUE, last = -1, x = origin % mesh.width, z = origin / mesh.width;
        for (int b = z; b < Math.min(mesh.depth, z + side); b++) {
            for (int a = x; a < Math.min(mesh.width, x + side); a++) {
                int i = mesh.owners[b * mesh.width + a];
                if (i < 0) continue;
                first = Math.min(first, i);
                last = Math.max(last, i);
            }
        }
        return last < 0 ? -1L : (long) first << 32 | last - first;
    }

    // The number of split supports whose first leaf comes before a node of this layout.
    private static int splitsBefore(int[] splits, int[] shift, int size, int node) {
        int k = 0;
        for (int end = size; k < end; ) {
            int middle = (k + end) >>> 1;
            if (splits[middle] + shift[middle] < node) k = middle + 1;
            else end = middle;
        }
        return k;
    }

    // The same checks and raw choices as a flood from scratch, for the rows whose faces are new.
    private void faces() {
        var faces = flow.grid.cursor();
        for (int i = lo; i < hi; i++) {
            if ((i & 1023) == 0) poll.check();
            boolean owned = flow.owned(i);
            if (owned && flow.grid.rawHint(i) != Integer.MIN_VALUE) {
                reused++;
                continue;
            }
            float h = height[i];
            if (!Float.isFinite(h)) {
                throw new Refusal(Reason.MISSING_SURFACE, "nonfinite regular height at " + flow.leaf(i));
            }
            if (!owned) {
                if (flow.terminal(i) == Terminal.NONE) {
                    throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "invalid fixed outlet at " + flow.leaf(i));
                }
                level[i] = h;
                rank[i] = 0;
                flow.recv[i] = -1;
                continue;
            }
            flow.grid.remember(i, RegularFloodTiles.choose(flow, faces, i, height, 0));
            marks[i] = TOUCHED;
            rows[lo + pending++] = i;
        }
    }

    private void seed(RegularFloodUpdate tile) {
        for (int k = 0; k < tile.pending; k++) {
            if ((k & 1023) == 0) poll.check();
            revise(rows[tile.lo + k]);
        }
    }

    private void adopt(RegularFloodUpdate tile) {
        for (int k = 0; k < tile.crossings; k++) {
            if ((k & 1023) == 0) poll.check();
            int i = tile.outside[k];
            if (i >= lo && i < hi) revise(i);
        }
    }

    private static long key(float h, int r) {
        int bits = Float.floatToIntBits(h);
        return (long) (bits ^ (bits >> 31 & Integer.MAX_VALUE)) << 32 | Integer.toUnsignedLong(r);
    }

    private static float level(long key) {
        int bits = (int) (key >> 32);
        return Float.intBitsToFloat(bits ^ (bits >> 31 & Integer.MAX_VALUE));
    }

    // Extends a label across a face, as in RegularFloodTiles.relax.
    private static long offer(float h, int steps, float pass) {
        float next = Math.max(h, pass);
        return next == Float.POSITIVE_INFINITY ? NONE : key(next, next > h ? 0 : steps + 1);
    }

    private long label(int i) { return key(level[i], rank[i]); }

    private void revise(int i) {
        row.read(i);
        long best = NONE;
        for (int k = 0; k < row.size; k++) {
            int j = row.target[k];
            best = Math.min(best, offer(level[j], rank[j], row.pass[k]));
        }
        long now = label(i);
        if (best != now) enqueue(i, Math.min(best, now));
        else if (position[i] >= 0) remove(position[i]);
    }

    private int settle(boolean coordinator) {
        int settled = 0;
        while (size > 0) {
            if ((settled++ & 1023) == 0) {
                if (coordinator) flow.mesh.grid.control.check();
                else poll.check();
            }
            int u = nodes[lo];
            long key = keys[lo];
            remove(0);
            marks[u] = MOVED;
            near.read(u);
            if (key < label(u)) lower(u, key);
            else raise(u);
        }
        near = row = null;
        return settled;
    }

    private void lower(int u, long key) {
        float h = level[u] = level(key);
        int steps = rank[u] = (int) key;
        for (int k = 0; k < near.size; k++) {
            long offered = offer(h, steps, near.reverse[k]);
            if (offered == NONE) continue;
            int i = near.target[k];
            long now = label(i);
            if (i < lo || i >= hi) {
                if (offered < now) leave(i);
                continue;
            }
            int at = position[i];
            long known = at < 0 ? now : keys[lo + at];
            if (offered < known) enqueue(i, offered);
            else if (at >= 0 && known == now && offered == now) remove(at); // It had lost its support and has an equal one again.
        }
    }

    // The label is better than every offer left. Withdraw it, with the offers that others took from it.
    private void raise(int u) {
        float h = level[u];
        int steps = rank[u];
        level[u] = Float.POSITIVE_INFINITY;
        rank[u] = -1;
        for (int k = 0; k < near.size; k++) {
            long offered = offer(h, steps, near.reverse[k]);
            if (offered == NONE) continue;
            int i = near.target[k];
            long now = label(i);
            if (i < lo || i >= hi) {
                if (offered == now) leave(i);
                continue;
            }
            int at = position[i];
            if (at < 0 ? offered == now : offered == keys[lo + at] && offered < now) revise(i);
        }
        revise(u);
    }

    private void leave(int i) {
        if (crossings == outside.length) outside = Arrays.copyOf(outside, Math.max(64, 2 * crossings));
        outside[crossings++] = i;
    }

    private boolean before(long key, int i, long other, int j) { return key != other ? key < other : i < j; }

    private void put(int slot, int i, long key) {
        nodes[lo + slot] = i;
        keys[lo + slot] = key;
        position[i] = slot;
    }

    private void enqueue(int i, long key) { sift(position[i] < 0 ? size++ : position[i], i, key); }

    private void remove(int slot) {
        position[nodes[lo + slot]] = UNQUEUED;
        if (slot != --size) sift(slot, nodes[lo + size], keys[lo + size]);
    }

    private void sift(int slot, int i, long key) {
        while (slot > 0) {
            int parent = (slot - 1) >>> 1;
            if (!before(key, i, keys[lo + parent], nodes[lo + parent])) break;
            put(slot, nodes[lo + parent], keys[lo + parent]);
            slot = parent;
        }
        while (slot < size / 2) {
            int child = 2 * slot + 1;
            if (child + 1 < size && before(keys[lo + child + 1], nodes[lo + child + 1], keys[lo + child], nodes[lo + child])) child++;
            if (!before(keys[lo + child], nodes[lo + child], key, i)) break;
            put(slot, nodes[lo + child], keys[lo + child]);
            slot = child;
        }
        put(slot, i, key);
    }

    // A receiver depends on the row, on its labels and on nothing else. Every other node keeps the one it had.
    private static void receivers(RegularFlow f, RowParallel workers, RegularFloodUpdate[] tiles) {
        f.inSteps(workers, 2, (t, step) -> {
            if (step == 0) tiles[t].spread();
            else {
                tiles[t].choose();
                f.settled(t);
            }
        });
        for (var tile : tiles) refuse(f, "no outlet at ", tile.lost);
        for (var tile : tiles) refuse(f, "no descending face at ", tile.closed);
    }

    private static void refuse(RegularFlow f, String reason, int node) {
        if (node != NOWHERE) throw new Refusal(Reason.NO_LEGAL_ROUTE, reason + f.leaf(node));
    }

    private void spread() {
        var faces = flow.grid.cursor();
        for (int i = lo; i < hi; i++) {
            if ((i & 1023) == 0) poll.check();
            if (marks[i] == SAME) continue;
            if (rank[i] < 0 && lost == NOWHERE) lost = i;
            if (marks[i] != MOVED) continue;
            faces.read(i);
            for (int k = 0; k < faces.size; k++) {
                // Tiles can only race to store the same mark. Up to the next step it means no more than SAME.
                int j = faces.target[k];
                if (marks[j] == SAME) marks[j] = TOUCHED;
            }
        }
    }

    // Only the coordinator refuses, because a node without an outlet anywhere goes before a node without a receiver.
    private void choose() {
        var faces = flow.grid.cursor();
        for (int i = lo; i < hi; i++) {
            if ((i & 1023) == 0) poll.check();
            if (marks[i] == SAME || !flow.owned(i)) continue;
            int j = flow.grid.rawHint(i);
            // A spread link depends on more neighbours than the one it leads to.
            if (flow.spreading != null || j < 0 || level[i] != height[i] || level[j] != height[j]) {
                j = RegularFloodTiles.choose(flow, faces, i, level, rank[i]);
                if (j < 0 && closed == NOWHERE) closed = i;
            }
            flow.recv[i] = j;
        }
    }
}
