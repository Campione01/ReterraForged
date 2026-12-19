package raccoonman.reterraforged.world.worldgen.hydrology.v2;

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
    private int size, offset, end, first, limit, seamEnd, reused, changed, missing;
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
        // Accumulation initializes these columns only after the last flood barrier.
        seams = flow.area;
        unresolved = flow.basin;
    }

    static void flood(RegularFlow flow, RowParallel rows) {
        EvolutionMetrics.mark(rows, "engineFlood");
        var grid = flow.mesh.grid;
        int parts = Math.min(grid.workers(), flow.n);
        if (parts == 0) return;
        var poll = new RegularPoll(grid.control);
        var tiles = new RegularFloodTiles[parts];
        grid.forRange(parts, (lo, hi) -> {
            for (int b = lo; b < hi; b++) {
                var tile = new RegularFloodTiles(flow, poll);
                tiles[b] = tile;
                tile.raw(cut(flow.n, b, parts), cut(flow.n, b + 1, parts));
            }
        });
        for (var tile : tiles) {
            flow.reused += tile.reused;
            tile.joinPaths();
        }
        grid.forRange(parts, (lo, hi) -> {
            for (int b = lo; b < hi; b++) tiles[b].pack();
        });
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
        if (count == 0) return;
        var run = tiles[0];
        run.solve(tiles, count);
        EvolutionMetrics.mark(rows, "engineReceivers");
        grid.forRange(flow.n, run::receivers);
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
                j = choose(faces, i, height, 0);
                flow.grid.remember(i, j);
            } else reused++;
            recv[i] = j;
            // A sill of +0 can change the bits of a -0 anchor without changing
            // the numerical comparison. Let the fill evaluate such a face.
            rank[i] = j < 0 || Float.floatToRawIntBits(h) == Integer.MIN_VALUE ? -1 : 1;
        }
        // Compress strictly descending paths only inside this band. Encode a
        // crossing as -2-target and record the target once per crossing edge.
        // No worker inspects another band's unfinished receiver or rank.
        offset = end = lo;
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
                    heap[end++] = next;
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

    private void joinPaths() {
        int visits = 0;
        for (int at = offset; at < end; at++) {
            if ((visits++ & 1023) == 0) control.check();
            int start = heap[at], j = start;
            while (rank[j] < -1) {
                if ((visits++ & 1023) == 0) control.check();
                j = -2 - rank[j];
            }
            for (int p = start; p != j; ) {
                if ((visits++ & 1023) == 0) control.check();
                int next = -2 - rank[p];
                rank[p] = rank[j];
                p = next;
            }
        }
    }

    private void pack() {
        // Every crossing target now has an immutable final classification.
        // Paths reaching a fixed outlet attain the raw lower bound throughout,
        // so their winning slopes and receivers remain optimal.
        end = offset;
        for (int i = offset; i < limit; i++) {
            if ((i & 1023) == 0) poll.check();
            if (rank[i] < -1) rank[i] = rank[-2 - rank[i]];
            if (rank[i] < 0) {
                unresolved[i] = 1;
                pending[end++] = i;
                position[i] = UNSEEN;
            } else {
                unresolved[i] = 0;
                position[i] = FIXED;
            }
        }
    }

    private void solve(RegularFloodTiles[] tiles, int count) {
        var grid = flow.mesh.grid;
        int bands = Math.min(tiles.length, count);
        boolean single = bands == 1;
        if (!single) {
            grid.forRange(bands, (lo, hi) -> {
                for (int b = lo; b < hi; b++)
                    tiles[b].local(cut(count, b, bands), cut(count, b + 1, bands), false);
            });
            // Equal numeric labels with different zero signs must retain the
            // original single-heap discovery order, including coarse sills.
            for (int b = 0; b < bands; b++) single |= tiles[b].signedZero;
        }
        if (single) {
            local(0, count, true);
            flow.global = count;
        } else {
            int active = bands;
            while (active > 2) {
                int pairs = active / 2;
                grid.forRange(pairs, (lo, hi) -> {
                    for (int p = lo; p < hi; p++) tiles[2 * p].merge(tiles[2 * p + 1], false);
                });
                active -= pairs;
                for (int b = 1; b < active; b++) tiles[b] = tiles[2 * b];
            }
            merge(tiles[1], true);
            flow.global = changed;
        }
        if (missing == 0) return;
        // On failure report the first unreachable ordinal in the original order.
        for (int p = 0; p < count; p++) {
            if ((p & 1023) == 0) control.check();
            int i = pending[p];
            if (rank[i] < 0) throw new Refusal(Reason.NO_LEGAL_ROUTE, "no outlet at " + flow.leaf(i));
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
    private void merge(RegularFloodTiles right, boolean coordinator) {
        merging = true;
        changed += right.changed;
        missing += right.missing;
        limit = right.limit;
        int out = offset;
        var faces = flow.grid.cursor();
        for (int p = offset; p < seamEnd; p++) {
            if ((p & 1023) == 0) checkpoint(coordinator);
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
            checkpoint(coordinator);
            int length = Math.min(1024, right.seamEnd - at);
            System.arraycopy(seams, at, seams, out, length);
            at += length;
            out += length;
        }
        seamEnd = out;
        fill(faces, coordinator);
    }

    // Order labels by (level, flat rank). Extending across a pass takes the
    // maximum level and resets the rank on a strict drop, otherwise adds one.
    // This is monotone and strictly increases the label along every reverse
    // step. Thus settlement also gives the shortest flat path to any exit.
    private void fill(RegularFaces.Cursor faces, boolean coordinator) {
        int settled = 0;
        while (size > 0) {
            if ((settled++ & 1023) == 0) checkpoint(coordinator);
            int j = pop();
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

    private void receivers(int lo, int hi) {
        var faces = flow.grid.cursor();
        for (int i = lo; i < hi; i++) {
            if ((i & 1023) == 0) poll.check();
            if (unresolved[i] == 0) continue;
            int j = recv[i];
            if (j >= 0 && level[i] == height[i] && level[j] == height[j]) continue;
            int best = choose(faces, i, level, rank[i]);
            if (best < 0) throw new Refusal(Reason.NO_LEGAL_ROUTE, "no descending face at " + flow.leaf(i));
            recv[i] = best;
        }
    }

    private int choose(RegularFaces.Cursor faces, int i, float[] surface, int flatRank) {
        faces.read(i);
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
            if (tier > best) continue;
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
