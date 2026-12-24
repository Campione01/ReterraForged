package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;

/**
 * Spill level of every active node: over all ways to an outlet, the lowest possible height of the highest node on the way. Square
 * blocks are flooded side by side from their outlets and from the rims they share with other blocks. A graph of the basins behind
 * those rims then gives the level at which each basin itself is reached. Every value is one of the given heights, so neither the
 * blocks nor the workers change it.
 */
final class SpillLevels {
    /** Nodes along one side of a block. The columns of a block fit the cache of one core. */
    static final int BLOCK_SIDE = 256;
    private static final int OUTLET = 0, UNSEEN = -1, CLOSED = -2;

    private final ErosionState st;
    private final float[] ground, level;
    private final boolean terminals;
    private final float lowest, highest;
    private final int[] basin;
    private final int side, across, width, height;
    private final int[] offset;
    private final RegularPoll poll;

    private SpillLevels(ErosionState st, float[] ground, boolean terminals, float lowest, float highest, int[] basin, int side, RegularPoll poll) {
        this.st = st;
        this.ground = ground;
        this.terminals = terminals;
        this.lowest = lowest;
        this.highest = highest;
        this.basin = basin;
        this.side = side;
        this.poll = poll;
        width = st.lattice.width;
        height = st.lattice.height;
        offset = st.lattice.offset;
        across = Math.ceilDiv(width, side);
        level = new float[st.lattice.size];
    }

    /**
     * Levels in blocks of height: an outlet beside active land has its own {@code st.z}, active land that no outlet reaches has positive
     * infinity, every other node has NaN. {@code ground} holds the finite heights of active land, all between {@code lowest} and
     * {@code highest}. With {@code terminals} a fixed node needs a terminal to be an outlet. {@code scratch} is one free int per node.
     */
    static float[] of(ErosionState st, float[] ground, boolean terminals, float lowest, float highest, int[] scratch, int side,
                      RowParallel workers, RegularPoll poll) {
        var levels = new SpillLevels(st, ground, terminals, lowest, highest, scratch, side, poll);
        levels.solve(workers);
        return levels.level;
    }

    static boolean outlet(ErosionState st, boolean terminals, int node) {
        return !st.active(node) && !(terminals && st.terminal(node) == Round6Contracts.Terminal.NONE);
    }

    private void solve(RowParallel workers) {
        var blocks = new Block[across * Math.ceilDiv(height, side)];
        workers.forTasks(blocks.length, b -> (blocks[b] = new Block(b % across, b / across)).flood());
        int basins = 1;
        for (var block : blocks) {
            block.first = basins - 1;
            basins += block.count;
        }
        workers.forTasks(blocks.length, b -> blocks[b].join(blocks));
        float[] reached = reach(basins, blocks);
        workers.forTasks(blocks.length, b -> blocks[b].raise(reached));
    }

    /** Lowest level at which a flood from the outlets enters each basin. */
    private float[] reach(int basins, Block[] blocks) {
        int[] start = new int[basins + 1];
        int links = 0;
        for (var block : blocks) {
            for (var pass : block.passes.long2FloatEntrySet()) {
                start[(int) (pass.getLongKey() >>> 32)]++;
                start[(int) pass.getLongKey()]++;
                links += 2;
            }
        }
        for (int b = 0, sum = 0; b <= basins; b++) {
            int count = start[b];
            start[b] = sum;
            sum += count;
        }
        int[] to = new int[links], next = start.clone();
        float[] sill = new float[links];
        for (var block : blocks) {
            for (var pass : block.passes.long2FloatEntrySet()) {
                int a = (int) (pass.getLongKey() >>> 32), b = (int) pass.getLongKey();
                to[next[a]] = b;
                sill[next[a]++] = pass.getFloatValue();
                to[next[b]] = a;
                sill[next[b]++] = pass.getFloatValue();
            }
        }
        float[] reached = new float[basins];
        Arrays.fill(reached, Float.POSITIVE_INFINITY);
        reached[OUTLET] = Float.NEGATIVE_INFINITY;
        var done = new boolean[basins];
        var queue = new FloodQueue(basins, lowest, highest);
        queue.push(reached[OUTLET], OUTLET);
        while (!queue.isEmpty()) {
            int at = queue.pop();
            if (done[at]) continue;
            done[at] = true;
            for (int k = start[at]; k < start[at + 1]; k++) {
                float sooner = Math.max(reached[at], sill[k]);
                if (sooner < reached[to[k]]) {
                    reached[to[k]] = sooner;
                    queue.push(sooner, to[k]);
                }
            }
        }
        return reached;
    }

    private final class Block {
        final int x0, z0, x1, z1;
        /** Lowest known sill between two basins, the lower number in the high half. Numbers of the block until {@link #join}. */
        final Long2FloatOpenHashMap passes = new Long2FloatOpenHashMap();
        int count, first;
        private long lastPair = -1;
        private float lastSill;

        Block(int column, int row) {
            x0 = column * side;
            z0 = row * side;
            x1 = Math.min(width, x0 + side);
            z1 = Math.min(height, z0 + side);
            passes.defaultReturnValue(Float.POSITIVE_INFINITY);
        }

        /** Beside another block, so a way to an outlet may leave here. */
        private boolean rim(int x, int z) {
            return x == x0 && x > 0 || x == x1 - 1 && x1 < width || z == z0 && z > 0 || z == z1 - 1 && z1 < height;
        }

        private boolean outside(int x, int z) {
            return x < x0 || z < z0 || x >= x1 || z >= z1;
        }

        void flood() {
            var queue = new FloodQueue((x1 - x0) * (z1 - z0), lowest, highest);
            var level = SpillLevels.this.level;
            for (int z = z0; z < z1; z++) {
                poll.check();
                for (int x = x0, i = z * width + x; x < x1; x++, i++) {
                    if (st.active(i)) {
                        level[i] = Float.POSITIVE_INFINITY;
                        basin[i] = UNSEEN;
                        if (rim(x, z)) queue.push(ground[i], i);
                    } else if (besideLand(x, z, i) && outlet(st, terminals, i)) {
                        level[i] = st.z[i];
                        basin[i] = OUTLET;
                        queue.push(level[i], i);
                    } else {
                        level[i] = Float.NaN;
                        basin[i] = CLOSED;
                    }
                }
            }
            var pits = new IntArrayList();
            for (int head = 0, visited = 0; head < pits.size() || !queue.isEmpty(); ) {
                if ((++visited & 4095) == 0) poll.check();
                int c = head < pits.size() ? pits.getInt(head++) : queue.pop();
                if (head == pits.size()) {
                    pits.clear();
                    head = 0;
                }
                if (basin[c] == UNSEEN) {
                    // A rim node below everything that has reached it from inside.
                    basin[c] = ++count;
                    level[c] = ground[c];
                }
                int own = basin[c], x = c % width, z = c / width;
                float at = level[c];
                boolean inner = x > x0 && x < x1 - 1 && z > z0 && z < z1 - 1;
                for (int k = 0; k < 8; k++) {
                    int xx = x + Lattice.DX[k], zz = z + Lattice.DZ[k];
                    if (!inner && outside(xx, zz)) continue;
                    int j = c + offset[k], other = basin[j];
                    if (other == own || other == CLOSED) continue;
                    if (other != UNSEEN) {
                        pass(own, other, Math.max(at, level[j]));
                        continue;
                    }
                    basin[j] = own;
                    if (ground[j] <= at) {
                        level[j] = at;
                        pits.add(j);
                    } else {
                        level[j] = ground[j];
                        // A rim node waits in the queue from the start.
                        if (inner && xx > x0 && xx < x1 - 1 && zz > z0 && zz < z1 - 1 || !rim(xx, zz)) queue.push(ground[j], j);
                    }
                }
            }
        }

        private boolean besideLand(int x, int z, int i) {
            boolean border = st.lattice.onBorder(i);
            for (int k = 0; k < 8; k++) {
                if (border) {
                    int xx = x + Lattice.DX[k], zz = z + Lattice.DZ[k];
                    if (xx < 0 || zz < 0 || xx >= width || zz >= height) continue;
                }
                if (st.active(i + offset[k])) return true;
            }
            return false;
        }

        private void pass(int a, int b, float sill) {
            long pair = a < b ? (long) a << 32 | b : (long) b << 32 | a;
            if (pair == lastPair && sill >= lastSill) return;
            float known = passes.get(pair);
            if (sill < known) passes.put(pair, known = sill);
            lastPair = pair;
            lastSill = known;
        }

        /** Renumbers the basins over all blocks and adds the sills to the blocks beside and below. */
        void join(Block[] blocks) {
            var own = new Long2FloatOpenHashMap(passes);
            passes.clear();
            lastPair = -1;
            for (var pass : own.long2FloatEntrySet()) {
                pass(number((int) (pass.getLongKey() >>> 32)), number((int) pass.getLongKey()), pass.getFloatValue());
            }
            if (x1 < width) for (int z = z0; z < z1; z++) for (int d = -1; d <= 1; d++) join(blocks, x1 - 1, z, x1, z + d);
            if (z1 < height) for (int x = x0; x < x1; x++) for (int d = -1; d <= 1; d++) join(blocks, x, z1 - 1, x + d, z1);
        }

        private int number(int of) { return of == OUTLET ? OUTLET : first + of; }

        private void join(Block[] blocks, int x, int z, int xx, int zz) {
            if (xx < 0 || zz < 0 || xx >= width || zz >= height) return;
            int i = z * width + x, j = zz * width + xx;
            if (basin[i] < 0 || basin[j] < 0) return;
            int a = number(basin[i]), b = blocks[zz / side * across + xx / side].number(basin[j]);
            if (a != b) pass(a, b, Math.max(level[i], level[j]));
        }

        void raise(float[] reached) {
            for (int z = z0; z < z1; z++) {
                poll.check();
                for (int i = z * width + x0, end = i + x1 - x0; i < end; i++) {
                    if (basin[i] > OUTLET) level[i] = Math.max(level[i], reached[first + basin[i]]);
                }
            }
        }
    }
}
