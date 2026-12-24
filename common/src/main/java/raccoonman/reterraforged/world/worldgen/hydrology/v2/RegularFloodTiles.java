package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.atomic.AtomicIntegerArray;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** Exact reverse minimax fill on implicit directed faces. Only undecided land enters the heap. */
final class RegularFloodTiles {
    private static final int MERGED = -3;
    private static final int FIXED = -2;
    private static final int UNSEEN = -1;

    private final RegularFlow flow;
    private final SolveControl control;
    private final RegularPoll poll;
    private final float[] height, level;
    private final int[] recv, rank, pending, heap, position;
    private final long[] seams;
    private final int[] unresolved;
    private int size, offset, end, first, limit, seamEnd, reused, changed, missing, closed = -1;
    // The far end of this band's heap range holds nodes that already have the lowest label they can get.
    private int ceiling, lowest;
    private boolean merging, signedZero;

    private RegularFloodTiles(RegularFlow flow, RegularPoll poll) {
        this.flow = flow;
        this.poll = poll;
        control = flow.mesh.grid.control;
        height = flow.height;
        level = flow.level;
        recv = flow.recv;
        rank = flow.rank;
        // Borrow three columns until accumulation. A decrease moves the existing
        // entry, so the heap never needs more than one slot per undecided node.
        pending = flow.order;
        heap = flow.portNodes;
        position = flow.selected;
        // Accumulation initializes these columns strip by strip once the receivers of a strip are final.
        seams = flow.area;
        unresolved = flow.basin;
    }

    static void flood(RegularFlow flow, RowParallel rows) {
        var grid = flow.mesh.grid;
        var poll = new RegularPoll(grid.control);
        int[] strips = flow.strips;
        var tiles = new RegularFloodTiles[strips.length - 1];
        for (int t = 0; t < tiles.length; t++) tiles[t] = new RegularFloodTiles(flow, poll);
        flow.inSteps(rows, 2, (t, step) -> {
            if (step == 0) tiles[t].heights(strips[t], strips[t + 1]);
            else tiles[t].raw(strips[t], strips[t + 1]);
        });
        for (var tile : tiles) flow.reused += tile.reused;
        flow.forTasks(rows, tiles.length, t -> tiles[t].pack());
        int count = 0;
        for (var tile : tiles) {
            // Bands compact to the left, so each copy leaves later input intact.
            for (int at = tile.offset; at < tile.end; ) {
                grid.control.check();
                int length = Math.min(1024, tile.end - at);
                System.arraycopy(tile.pending, at, tile.pending, count, length);
                at += length;
                count += length;
            }
        }
        flow.unresolved = count;
        if (count != 0) {
            solve(flow, poll, rows, count);
            if (flow.spreading != null) flow.forTasks(rows, tiles.length, t -> tiles[t].beside(strips[t], strips[t + 1]));
        }
        EvolutionMetrics.mark(rows, "engineReceivers");
        flow.forTasks(rows, tiles.length, t -> {
            tiles[t].receivers(strips[t], strips[t + 1]);
            flow.settled(t);
        });
        for (var tile : tiles) {
            if (tile.closed >= 0) throw new Refusal(Reason.NO_LEGAL_ROUTE, "no descending face at " + flow.leaf(tile.closed));
        }
    }

    private void heights(int lo, int hi) {
        for (int i = lo; i < hi; i++) {
            if ((i & 16383) == 0) poll.check();
            height[i] = flow.grid.surface[flow.mesh.anchor(i)];
        }
    }

    private static int cut(int count, int b, int parts) { return (int) ((long) count * b / parts); }

    private void raw(int lo, int hi) {
        var faces = flow.grid.cursor();
        for (int i = lo; i < hi; i++) {
            if ((i & 1023) == 0) poll.check();
            float h = height[i];
            if (!Float.isFinite(h)) {
                throw new Refusal(Reason.MISSING_SURFACE, "nonfinite regular height at " + flow.leaf(i));
            }
            level[i] = h;
            if (!flow.owned(i)) {
                if (flow.terminal(i) == Terminal.NONE) {
                    throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "invalid fixed outlet at " + flow.leaf(i));
                }
                recv[i] = -1;
                rank[i] = 0;
                continue;
            }
            int j = flow.grid.rawHint(i);
            if (j == Integer.MIN_VALUE) {
                j = choose(flow, faces, i, height, 0);
                flow.grid.remember(i, j);
            } else reused++;
            recv[i] = j;
            // A sill of +0 can change the bits of a -0 anchor without changing
            // the numerical comparison. Let the fill evaluate such a face.
            rank[i] = j < 0 || Float.floatToRawIntBits(h) == Integer.MIN_VALUE ? -1 : 1;
        }
        // Compress strictly descending paths only inside this band. Encode a
        // crossing as -2-target.
        // No worker inspects another band's unfinished receiver or rank.
        offset = lo;
        limit = hi;
        int visits = 0;
        for (int i = lo; i < hi; i++) {
            if ((visits++ & 1023) == 0) poll.check();
            if (rank[i] <= 0) continue;
            int j = i;
            while (rank[j] > 0) {
                if ((visits++ & 1023) == 0) poll.check();
                int next = recv[j];
                if (next < lo || next >= hi) {
                    rank[j] = -2 - next;
                    break;
                }
                j = next;
            }
            for (int p = i; p != j; p = recv[p]) {
                if ((visits++ & 1023) == 0) poll.check();
                rank[p] = rank[j];
            }
        }
    }

    // The rank at the end of the path of node i. Bands follow shared crossings side by side and shorten them as they go:
    // whoever reads such a rank finds the next crossing or the end itself, and both lead to the same end.
    private int pathEnd(int i) {
        int found, visits = 0;
        for (int j = i; (found = rank[j]) < -1; j = -2 - found) {
            if ((++visits & 1023) == 0) poll.check();
        }
        for (int p = i; ; ) {
            int next = rank[p];
            if (next >= -1) return found;
            rank[p] = found;
            p = -2 - next;
        }
    }

    private void pack() {
        // Paths reaching a fixed outlet attain the raw lower bound throughout,
        // so their winning slopes and receivers remain optimal.
        end = offset;
        for (int i = offset; i < limit; i++) {
            if ((i & 1023) == 0) poll.check();
            int r = rank[i];
            if (r < -1) rank[i] = r = pathEnd(i);
            if (r < 0) {
                unresolved[i] = 1;
                pending[end++] = i;
                position[i] = UNSEEN;
            } else {
                unresolved[i] = 0;
                position[i] = FIXED;
            }
        }
    }

    private static void solve(RegularFlow flow, RegularPoll poll, RowParallel rows, int count) {
        int bands = Math.min(RegularFlow.bands(flow.mesh.grid.workers()), count);
        var run = new RegularFloodTiles(flow, poll);
        if (bands > 1) {
            var tiles = new RegularFloodTiles[bands];
            tiles[0] = run;
            for (int b = 1; b < bands; b++) tiles[b] = new RegularFloodTiles(flow, poll);
            var met = new AtomicIntegerArray(bands);
            flow.forTasks(rows, bands, b -> settle(tiles, b, count, met));
            flow.global = run.changed;
        }
        // Equal numeric labels with different zero signs must retain the
        // original single-heap discovery order, including coarse sills.
        if (bands == 1 || run.signedZero) {
            run = new RegularFloodTiles(flow, poll);
            run.local(0, count, true);
            flow.global = count;
        }
        if (run.missing == 0) return;
        // On failure report the first unreachable ordinal in the original order.
        for (int p = 0; p < count; p++) {
            if ((p & 1023) == 0) run.control.check();
            int i = run.pending[p];
            if (run.rank[i] < 0) throw new Refusal(Reason.NO_LEGAL_ROUTE, "no outlet at " + flow.leaf(i));
        }
    }

    // Neighbouring halves merge without a barrier, on the worker that finishes the later one. The first band of a right half
    // names its pair.
    private static void settle(RegularFloodTiles[] tiles, int b, int count, AtomicIntegerArray met) {
        int bands = tiles.length;
        tiles[b].local(cut(count, b, bands), cut(count, b + 1, bands), false);
        for (int half = 1; half < bands; half *= 2) {
            int left = b & -(2 * half), right = left + half;
            if (right >= bands) continue;
            if (met.getAndSet(right, 1) == 0) return;
            tiles[left].merge(tiles[right]);
        }
    }

    private void checkpoint(boolean coordinator) {
        if (coordinator) control.check();
        else poll.check();
    }

    // A band initially has only real exits. Its labels are attainable upper
    // bounds, or infinity where it cannot yet reach one. Keep the left endpoint
    // of each possible seam in area[] until its rightmost neighbor is included.
    private void local(int lo, int hi, boolean coordinator) {
        offset = seamEnd = lo;
        ceiling = hi;
        missing = hi - lo;
        first = pending[lo];
        limit = pending[hi - 1] + 1;
        var faces = flow.grid.cursor();
        for (int p = lo; p < hi; p++) {
            if ((p & 1023) == 0) checkpoint(coordinator);
            int i = pending[p];
            faces.read(i);
            float h = Float.POSITIVE_INFINITY;
            int steps = -1, right = -1;
            if (height[i] <= 0 && !coordinator) {
                for (int k = 0; k < faces.size; k++) {
                    if (Float.floatToRawIntBits(faces.pass[k]) == Integer.MIN_VALUE
                            || Float.floatToRawIntBits(faces.reverse[k]) == Integer.MIN_VALUE) signedZero = true;
                }
            }
            for (int k = 0; k < faces.size; k++) {
                int j = faces.target[k];
                if (unresolved[j] != 0) {
                    if (j >= limit && j > right) right = j;
                    continue;
                }
                float base = height[j];
                float next = Math.max(base, faces.pass[k]);
                if (!Float.isFinite(next)) continue;
                int r = next > base ? 0 : 1;
                if (next < h || (next == h && r < steps)) {
                    h = next;
                    steps = r;
                }
            }
            if (right >= 0) seams[seamEnd++] = ((long) right << 32) | i;
            level[i] = h;
            rank[i] = steps;
            if (steps >= 0) {
                missing--;
                offer(i);
            }
        }
        fill(faces, coordinator);
    }

    // Adding the missing cut edges is the only way to improve either solved
    // half. Seed both directions, then propagate decreases over their union.
    // Each pair owns disjoint label, heap and seam ranges until the barrier.
    private void merge(RegularFloodTiles right) {
        signedZero |= right.signedZero;
        if (signedZero) return;
        merging = true;
        changed += right.changed;
        missing += right.missing;
        limit = right.limit;
        ceiling = right.ceiling;
        int out = offset;
        var faces = flow.grid.cursor();
        for (int p = offset; p < seamEnd; p++) {
            if ((p & 1023) == 0) poll.check();
            long entry = seams[p];
            int i = (int) entry;
            if ((int) (entry >>> 32) >= limit) seams[out++] = entry;
            faces.read(i);
            for (int k = 0; k < faces.size; k++) {
                int j = faces.target[k];
                if (j < right.first || j >= limit || position[j] == FIXED) continue;
                relax(i, level[j], rank[j], faces.pass[k]);
                relax(j, level[i], rank[i], faces.reverse[k]);
            }
        }
        for (int at = right.offset; at < right.seamEnd; ) {
            poll.check();
            int length = Math.min(1024, right.seamEnd - at);
            System.arraycopy(seams, at, seams, out, length);
            at += length;
            out += length;
        }
        seamEnd = out;
        fill(faces, false);
    }

    // Order labels by (level, flat rank). Extending across a pass takes the
    // maximum level and resets the rank on a strict drop, otherwise adds one.
    // This is monotone and strictly increases the label along every reverse
    // step. Thus settlement also gives the shortest flat path to any exit.
    private void fill(RegularFaces.Cursor faces, boolean coordinator) {
        int settled = 0;
        while (size + lowest > 0) {
            if ((settled++ & 1023) == 0) checkpoint(coordinator);
            int j = lowest > 0 ? heap[ceiling - lowest--] : pop();
            float h = level[j];
            faces.read(j);
            for (int k = 0; k < faces.size; k++) {
                int i = faces.target[k];
                if (i < first || i >= limit || position[i] == FIXED) continue;
                relax(i, h, rank[j], faces.reverse[k]);
            }
        }
    }

    private void relax(int i, float h, int steps, float pass) {
        float next = Math.max(h, pass);
        int r = next > h ? 0 : steps + 1;
        if (next < level[i]) {
            if (rank[i] < 0) missing--;
            level[i] = next;
        } else if (!(next == level[i] && r < rank[i])) return;
        rank[i] = r;
        offer(i);
    }

    // A spread link depends on both neighbours of the steepest one, so every node beside a label that was undecided chooses again.
    // Workers can only race to store the same mark, which none of them takes for an undecided label.
    private void beside(int lo, int hi) {
        var faces = flow.grid.cursor();
        for (int i = lo; i < hi; i++) {
            if ((i & 1023) == 0) poll.check();
            if (unresolved[i] != 1) continue;
            faces.read(i);
            for (int k = 0; k < faces.size; k++) {
                int j = faces.target[k];
                if (unresolved[j] == 0 && flow.owned(j)) unresolved[j] = 2;
            }
        }
    }

    private void receivers(int lo, int hi) {
        var faces = flow.grid.cursor();
        for (int i = lo; i < hi; i++) {
            if ((i & 1023) == 0) poll.check();
            if (unresolved[i] == 0) continue;
            int j = recv[i];
            if (flow.spreading == null && j >= 0 && level[i] == height[i] && level[j] == height[j]) continue;
            recv[i] = choose(flow, faces, i, level, rank[i]);
            if (recv[i] < 0 && closed < 0) closed = i;
        }
    }

    /** Receiver of i on {@code surface}: the best descending neighbour by tier, slope and node key, or with
     * {@link RegularFlow#spreading} the link that the epochs spread from it. -1 without a descending neighbour. */
    static int choose(RegularFlow flow, RegularFaces.Cursor faces, int i, float[] surface, int flatRank) {
        faces.read(i);
        int choice = steepest(flow, faces, i, surface, flatRank, false);
        return flow.spreading == null || choice < 0 || !(surface[choice] < surface[i]) ? choice : spread(flow, faces, i, choice, surface);
    }

    private static int steepest(RegularFlow flow, RegularFaces.Cursor faces, int i, float[] surface, int flatRank, boolean besideLakes) {
        float[] height = flow.height;
        int[] rank = flow.rank;
        int choice = -1, best = Integer.MAX_VALUE;
        double grade = Double.NEGATIVE_INFINITY;
        float h = surface[i];
        for (int k = 0; k < faces.size; k++) {
            int j = faces.target[k];
            if (surface[j] > h || !(faces.pass[k] <= h)) continue;
            boolean down = surface[j] < h;
            // The raw pass supplies zero and must never read another worker's rank.
            if (!down && (flatRank == 0 || rank[j] >= flatRank)) continue;
            int tier = down ? -1 : rank[j];
            if (tier > best || besideLakes && flow.crossesLake(i, j)) continue;
            double drop = down ? (double) h - surface[j] : (double) height[i] - height[j];
            double slope = drop / faces.distance(i, j);
            if (tier < best || slope > grade || slope == grade && flow.nodeKey(j) < flow.nodeKey(choice)) {
                best = tier;
                grade = slope;
                choice = j;
            }
        }
        return choice;
    }

    /** The rule of the epochs between single nodes of the lattice. A wider support has no links of 45 degrees and keeps its best one. */
    private static int spread(RegularFlow flow, RegularFaces.Cursor faces, int i, int steepest, float[] surface) {
        var mesh = flow.mesh;
        if (flow.crossesLake(i, steepest)) {
            int beside = steepest(flow, faces, i, surface, 0, true);
            if (beside >= 0) steepest = beside;
        }
        if (mesh.span(i) != 1 || mesh.span(steepest) != 1) return steepest;
        var lattice = mesh.grid.st.lattice;
        int node = mesh.anchor(i), best = 0, left = steepest, right = steepest;
        while (node + lattice.offset[best] != mesh.anchor(steepest)) best++;
        int before = best + 7 & 7, after = best + 1 & 7;
        float h = surface[i];
        double leftFall = 0, rightFall = 0;
        for (int k = 0; k < faces.size; k++) {
            int j = faces.target[k];
            if (!(faces.pass[k] <= h) || mesh.span(j) != 1 || flow.crossesLake(i, j)) continue;
            int at = mesh.anchor(j) - node;
            if (at == lattice.offset[before]) {
                left = j;
                leftFall = FlowRouting.sideFall(best, h, surface[steepest], surface[j], lattice.inverseDistance[before]);
            } else if (at == lattice.offset[after]) {
                right = j;
                rightFall = FlowRouting.sideFall(best, h, surface[steepest], surface[j], lattice.inverseDistance[after]);
            }
        }
        double fall = ((double) h - surface[steepest]) * lattice.inverseDistance[best];
        int taken = FlowRouting.spread(flow.spreading, node, best, fall, leftFall, rightFall);
        return taken == best ? steepest : taken == before ? left : right;
    }

    private boolean less(int i, int j) {
        if (level[i] != level[j]) return level[i] < level[j];
        if (rank[i] != rank[j]) return rank[i] < rank[j];
        return i < j;
    }

    private void put(int p, int i) {
        heap[offset + p] = i;
        position[i] = p;
    }

    private void offer(int i) {
        int p = position[i];
        if (p < 0) {
            // Only the first merge touching this vertex contributes to global.
            // A subsequent pop leaves MERGED across all higher-level unions.
            if (merging && p == UNSEEN) changed++;
            // A drop from the node's own height cannot be improved, so it needs no place in the order.
            // Equal labels with different zero signs do depend on that order.
            if (rank[i] == 0 && level[i] == height[i] && !flow.grid.signedZero) {
                position[i] = merging ? MERGED : UNSEEN;
                heap[ceiling - ++lowest] = i;
                return;
            }
            p = size++;
        }
        while (p > 0) {
            int parent = (p - 1) >>> 1;
            if (!less(i, heap[offset + parent])) break;
            put(p, heap[offset + parent]);
            p = parent;
        }
        put(p, i);
    }

    private int pop() {
        int top = heap[offset];
        position[top] = merging ? MERGED : UNSEEN;
        if (--size > 0) {
            int i = heap[offset + size], p = 0;
            while (p < size / 2) {
                int child = 2 * p + 1;
                if (child + 1 < size && less(heap[offset + child + 1], heap[offset + child])) child++;
                if (!less(heap[offset + child], i)) break;
                put(p, heap[offset + child]);
                p = child;
            }
            put(p, i);
        }
        return top;
    }
}
