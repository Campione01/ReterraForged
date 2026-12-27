package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.BooleanSupplier;

/**
 * Local lower bound on dry escape. A square rim is an optimistic outlet, never a wall.
 * The initial flood selects candidate windows. Joint projection uses the same material sampler.
 */
final class ValleySection {
    private final float[] base;
    // The coefficients of the whole lattice, or a private window of it: first lattice column and row, row length.
    private float[] dz, floor;
    private int windowColumn, windowRow, windowWidth;
    private final byte[] flags, extra;
    private final ReadParameters read;
    private final int w, rows, h, ox, oz;
    private final double[][] basis;
    private double[] wx, wz;
    private final double[] exactX = new double[4], exactZ = new double[4];
    private double plainResponse;
    private Tiles points, coarse, lattice;
    private ValleyGradeProjection.Counts stats;
    private final int[] seen, heap;
    private final double[] height;
    private int far;
    private boolean extended;
    private double drop, decisiveRise;
    private int cx, cz, pitch, edge, radius, serial, size, start, crest;
    private SolveControl control = SolveControl.NONE;
    private BooleanSupplier late = () -> false;
    private boolean paused;
    private TerraceDrainage.HeightSource terrain;
    private double raw, sensitivity, unweighted, coverage;


    ValleySection(ErosionState state, int ox, int oz, float[] dz, float[] floor, byte[] flags,
                  byte[] extra, ReadParameters read) {
        this(state, ox, oz, dz, floor, flags, extra, read,
            Math.max(16 * (int) state.lattice.spacing, Math.min(48 * (int) state.lattice.spacing, 768)) + 1);
    }

    /** With side 0 the section samples columns but cannot search. */
    ValleySection(ErosionState state, int ox, int oz, float[] dz, float[] floor, byte[] flags,
                  byte[] extra, ReadParameters read, int side) {
        this.ox = ox;
        this.oz = oz;
        this.dz = dz;
        this.floor = floor;
        this.flags = flags;
        this.extra = extra;
        this.read = read;
        base = state.z0;
        w = state.lattice.width;
        rows = state.lattice.height;
        h = (int) state.lattice.spacing;
        basis = new double[h][4];
        for (int a = 0; a < h; a++) CubicBSpline.weights(a / (double) h, basis[a]);
        windowWidth = w;
        height = new double[side * side];
        heap = new int[height.length];
        seen = new int[height.length];
    }

    // A survey has no mutable coefficients. Lanes own complete rows of cache
    // tiles, their point sampler, and the interpolation scratch. Never share
    // the coordinator's point object or run a trial on this cache.
    private ValleySection(ValleySection other, TerraceDrainage.HeightSource source, int side) {
        ox = other.ox;
        oz = other.oz;
        dz = other.dz;
        floor = other.floor;
        windowColumn = other.windowColumn;
        windowRow = other.windowRow;
        windowWidth = other.windowWidth;
        flags = other.flags;
        extra = other.extra;
        read = other.read;
        base = other.base;
        w = other.w;
        rows = other.rows;
        h = other.h;
        basis = other.basis;
        terrain = source;
        height = new double[side * side];
        heap = new int[height.length];
        seen = new int[height.length];
    }

    /** The same material for another lane: own interpolation scratch, no caches, no search. */
    ValleySection reader() { return new ValleySection(this, null, 0); }

    /** Room of one {@link #reader()} with the block scratch of its lane. */
    static long readerBytes() { return 2048L + Block.BYTES + HeightColumns.SCRATCH_BYTES; }

    /**
     * Reads the coefficients from a private window of the lattice from now on. It starts at the given lattice column
     * and row and must hold the four by four controls of every column that is sampled.
     */
    void window(float[] dz, float[] floor, int column, int row, int width) {
        this.dz = dz;
        this.floor = floor;
        windowColumn = column;
        windowRow = row;
        windowWidth = width;
    }

    // Half the edge of a search square, in steps of its pitch.
    private static int searchRadius(int h, boolean fine, boolean wide) {
        return (wide ? Math.min(24 * h, 384) : 8 * h) / (fine ? 1 : Math.max(1, h / 4));
    }

    static long surveyorBytes(int h, int fineTiles, int coarseTiles) {
        return sweeperBytes(h, false, false, fineTiles) + Tiles.bytes(coarseTiles, false);
    }

    /**
     * The coarse search and the descents of the frozen survey for one lane. Samples on the search pitch and all other
     * columns have separate caches of composed heights, so {@link #raw()} is undefined after a survey read.
     * The number of fine tiles is an even power of two. The caller has claimed {@link #surveyorBytes}.
     */
    ValleySection surveyor(int fineTiles, int coarseTiles) {
        var lane = new ValleySection(this, null, 2 * searchRadius(h, false, false) + 1);
        lane.stats = new ValleyGradeProjection.Counts();
        lane.lattice = lane.new Tiles(coarseTiles, Math.max(1, h / 4), false, true);
        lane.points = lane.new Tiles(fineTiles, 1, false, true);
        return lane;
    }

    static long sweeperBytes(int h, boolean fine, boolean wide, int tiles) {
        long side = 2L * searchRadius(h, fine, wide) + 1;
        return 4096L + 16L * side * side + Tiles.bytes(tiles, false);
    }

    /**
     * One kind of search of the joint sweep for one lane: on the coarse surface of the lattice or on the terrain, on
     * the narrow or the wide square. The cache is as in {@link #surveyor}. The caller has claimed {@link #sweeperBytes}.
     */
    ValleySection sweeper(boolean fine, boolean wide, int tiles, FineTiles retained) {
        var lane = new ValleySection(this, null, 2 * searchRadius(h, fine, wide) + 1);
        lane.stats = new ValleyGradeProjection.Counts();
        var cache = lane.new Tiles(tiles, fine ? 1 : Math.max(1, h / 4), false, true, retained);
        if (fine) lane.points = cache;
        else lane.coarse = cache;
        return lane;
    }

    private ValleySection[] lanes;
    private long workNs;
    private int misses;

    void prepare(int left, int top, int side, TerraceDrainage.HeightSource source) {
        preparePanel(left, top, side, source, null, null, 0, SolveControl.NONE);
    }

    // During the frozen joint survey the lane which owns a cache row can
    // also copy it to its disjoint segment of the panel. Include existing
    // hits as well as misses. The scalar path still handles synthetic bases.
    boolean preparePanel(int left, int top, int side, TerraceDrainage.HeightSource source,
                         float[] initial, float[] nativeBase, int reused, SolveControl control) {
        if (stats == null || stats.pool == null || !(source instanceof TerraceDrainage.ParallelHeightSource terrain)
                || left < 0 || top < 0 || side > 769) return false;
        if (lanes == null) {
            int count = stats.pool.threads();
            stats.workspace.claim(2048L + 8192L * count);
            lanes = new ValleySection[count];
            for (int i = 0; i < count; i++) lanes[i] = new ValleySection(this, terrain.pointSampler(), 0);
        }
        if (points == null) points = claimTiles(4096, 1, true, true);
        points.prior = -1;
        Thread coordinator = Thread.currentThread();
        int count = Math.min(lanes.length, ((top + side - 1) >>> 4) - (top >>> 4) + 1);
        var poll = initial == null ? null : new RegularPoll(control);
        stats.pool.forTasks(count, lane -> {
            long start = stats.log && Thread.currentThread() != coordinator ? ValleyGradeProjection.cpu() : -1;
            ValleySection owner = lanes[lane];
            owner.misses = points.fillRows(owner, left, top, side, lane, count, initial, nativeBase, poll);
            owner.workNs = start < 0 ? 0 : ValleyGradeProjection.cpu() - start;
        });
        for (int i = 0; i < count; i++) {
            stats.workerNs += lanes[i].workNs;
            stats.prefilled += lanes[i].misses;
        }
        if (initial != null) {
            control.check();
            stats.terrainHits += side * side - reused;
        }
        return true;
    }

    private float frozen;
    private final TerraceDrainage.HeightSource frozenSource = (x, z) -> frozen;

    // A baseline replay uses immutable floats, not live terrain or the
    // discovery cache. The coordinator has restored all original knots
    // and cannot write trial coefficients until the barrier returns.
    boolean replayPanel(int left, int top, int side, float[] raw, float[] initial, SolveControl control) {
        if (lanes == null || stats.pool == null) return false;
        var poll = new RegularPoll(control);
        Thread coordinator = Thread.currentThread();
        stats.pool.forTasks(lanes.length, lane -> {
            long start = stats.log && Thread.currentThread() != coordinator ? ValleyGradeProjection.cpu() : -1;
            ValleySection owner = lanes[lane];
            for (int z = lane; z < side; z += lanes.length) {
                poll.check();
                int row = z * side;
                for (int x = 0; x < side; x++) {
                    owner.frozen = raw[row + x];
                    initial[row + x] = Float.isFinite(owner.frozen)
                        ? (float) owner.sample(left + x, top + z, owner.frozenSource) : Float.NEGATIVE_INFINITY;
                }
            }
            owner.workNs = start < 0 ? 0 : ValleyGradeProjection.cpu() - start;
        });
        for (ValleySection owner : lanes) stats.workerNs += owner.workNs;
        control.check();
        return true;
    }

    // The first survey is immutable. Sampling here is never used for a trial
    // surface, for a derivative or across packs. Each cache is coordinator-local.
    void begin(ValleyGradeProjection.Counts counts) {
        stats = counts;
    }

    private Tiles claimTiles(int count, int stride, boolean exact, boolean square) {
        stats.workspace.claim(Tiles.bytes(count, exact));
        return new Tiles(count, stride, exact, square);
    }

    /** Fine and wide searches use the same pitch and frozen ground. The large planes stay with the lane,
     * independent of the size of its search heap. One slab holds 128 tiles. */
    static final class FineTiles {
        private static final int SHIFT = 15;
        private final double[][] planes;
        private final long[] keys;
        private final int[] filled;

        FineTiles(int count) {
            planes = new double[Math.ceilDiv(count * 256, 1 << SHIFT)][];
            keys = new long[count];
            filled = new int[count * 16];
        }

        static long bytes(int count) { return Tiles.bytes(count, false); }

        private double value(int slot) { return planes[slot >>> SHIFT][slot & ((1 << SHIFT) - 1)]; }

        private void put(int slot, double value) {
            int part = slot >>> SHIFT;
            double[] plane = planes[part];
            if (plane == null) planes[part] = plane = new double[1 << SHIFT];
            plane[slot & ((1 << SHIFT) - 1)] = value;
        }
    }

    private final class Tiles {
        private final int stride, mask, shift;
        private final long[] keys;
        private final double[] values;
        private final float[] nativeHeights;
        private final int[] filled;
        private final FineTiles shared;
        private int last = -1;
        private long prior = -1;

        static long bytes(int count, boolean exact) {
            return 2048L + count * (16 * 16 * (exact ? 12L : 8L) + 16 * 4 + 8);
        }

        // A square cache addresses its tiles by position: tiles closer than its side never alias.
        Tiles(int count, int stride, boolean exact, boolean square) {
            this(count, stride, exact, square, null);
        }

        Tiles(int count, int stride, boolean exact, boolean square, FineTiles shared) {
            this.stride = stride;
            this.shared = shared;
            mask = count - 1;
            shift = square ? Integer.numberOfTrailingZeros(count) / 2 : 0;
            keys = shared == null ? new long[count] : shared.keys;
            values = shared == null ? new double[count * 256] : null;
            nativeHeights = exact ? new float[count * 256] : null;
            filled = shared == null ? new int[count * 16] : shared.filled;
        }

        // At most 49 consecutive tiles in either dimension, so distinct
        // tiles in a panel never alias. A different panel still checks its key.
        private int bucket(int tx, int tz) {
            int side = (1 << shift) - 1;
            return shift != 0 ? ((tz & side) << shift) | (tx & side)
                : (tx * 0x9e3779b9 + tz * 0x85ebca6b) & mask;
        }

        private int fillRows(ValleySection owner, int left, int top, int side, int lane, int count,
                             float[] initial, float[] nativeBase, RegularPoll poll) {
            int misses = 0;
            for (int tz = (top >>> 4) + lane; tz <= (top + side - 1) >>> 4; tz += count) {
                for (int tx = left >>> 4; tx <= (left + side - 1) >>> 4; tx++) {
                    if (poll != null && ((tx - (left >>> 4)) & 15) == 0) poll.check();
                    long key = ((long) tz << 32) | tx;
                    int bucket = bucket(tx, tz);
                    if (keys[bucket] != key) {
                        keys[bucket] = key;
                        java.util.Arrays.fill(filled, bucket * 16, bucket * 16 + 16, 0);
                    }
                    int begin = Math.max(left, tx * 16), end = Math.min(left + side, tx * 16 + 16);
                    int mask = ((1 << (end - begin)) - 1) << (begin & 15);
                    int next = Math.min(top + side, tz * 16 + 16);
                    for (int z = Math.max(top, tz * 16); z < next; z++) {
                        int row = bucket * 16 + (z & 15);
                        int todo = mask & ~filled[row];
                        for (; todo != 0; todo &= todo - 1) {
                            int offset = Integer.numberOfTrailingZeros(todo);
                            int slot = row * 16 + offset;
                            values[slot] = owner.sample(tx * 16 + offset, z, owner.terrain);
                            nativeHeights[slot] = (float) owner.raw;
                            misses++;
                        }
                        filled[row] |= mask;
                        if (initial != null) {
                            int slot = row * 16 + (begin & 15);
                            int p = (z - top) * side + begin - left;
                            for (int x = begin; x < end; x++, p++, slot++) {
                                float value = (float) values[slot];
                                initial[p] = value;
                                nativeBase[p] = Float.isFinite(value) ? nativeHeights[slot] : Float.NEGATIVE_INFINITY;
                            }
                        }
                    }
                }
            }
            return misses;
        }

        double get(int x, int z, TerraceDrainage.HeightSource terrain) {
            if (x < 0 || z < 0 || x % stride != 0 || z % stride != 0) return sample(x, z, terrain);
            int i = x / stride, j = z / stride;
            long key = ((long) (j >>> 4) << 32) | (i >>> 4);
            if (key != prior) {
                prior = key;
                last = bucket(i >>> 4, j >>> 4);
                if (keys[last] != key) {
                    keys[last] = key;
                    java.util.Arrays.fill(filled, last * 16, last * 16 + 16, 0);
                }
            }
            int row = last * 16 + (j & 15), bit = 1 << (i & 15), slot = row * 16 + (i & 15);
            if ((filled[row] & bit) != 0) {
                if (nativeHeights != null) {
                    raw = nativeHeights[slot];
                    stats.terrainHits++;
                }
                return shared == null ? values[slot] : shared.value(slot);
            }
            double value = sample(x, z, terrain);
            if (nativeHeights != null) {
                nativeHeights[slot] = (float) raw;
                stats.terrainMiss++;
            }
            if (shared == null) values[slot] = value;
            else shared.put(slot, value);
            filled[row] |= bit;
            return value;
        }
    }

    double survey(int x, int z, TerraceDrainage.HeightSource terrain) {
        if (stats == null) return sample(x, z, terrain);
        if (terrain == null) {
            if (coarse == null) coarse = claimTiles(512, Math.max(1, h / 4), false, false);
            return coarse.get(x, z, null);
        }
        if (lattice != null && x % lattice.stride == 0 && z % lattice.stride == 0) return lattice.get(x, z, terrain);
        if (points == null) points = claimTiles(4096, 1, true, true);
        return points.get(x, z, terrain);
    }

    /** From now on a long search looks at the control, and stops with {@link #paused} when the lane is late. */
    void watch(SolveControl control, BooleanSupplier late) {
        this.control = control;
        this.late = late;
    }

    /** Whether the last search has stopped before its end. Its results are undefined until {@link #resume} ends it. */
    boolean paused() { return paused; }

    // A fast lower bound. The component solve evaluates all lows, including non-seed columns.
    double measure(int i, boolean fine, TerraceDrainage.HeightSource source) {
        return measure(i, fine, source, false);
    }

    double measure(int i, boolean fine, TerraceDrainage.HeightSource source, boolean wide) {
        return measure(i, fine, source, wide, Double.POSITIVE_INFINITY);
    }

    // A caller that needs the exact reach (in particular the fine replay journal) uses the full search.
    // Otherwise the crest can only rise, so stop once neither a lower rim nor a shelf can change the answer.
    double measure(int i, boolean fine, TerraceDrainage.HeightSource source, boolean wide, double decisiveRise) {
        this.decisiveRise = decisiveRise;
        paused = false;
        far = 0;
        drop = Double.POSITIVE_INFINITY;
        extended = wide;
        terrain = source;
        cx = i % w * h;
        cz = i / w * h;
        pitch = fine ? 1 : Math.max(1, h / 4);
        radius = searchRadius(h, fine, wide);
        edge = radius * 2 + 1;
        reset();
        int half = h / (2 * pitch);
        start = -1;
        for (int z = -half; z <= half; z++) {
            for (int x = -half; x <= half; x++) {
                int q = (z + radius) * edge + x + radius;
                double level = point(q);
                if (!Double.isFinite(level)) return 0;
                // A negative stamp holds a measured height that has not entered the heap.
                height[q] = level;
                seen[q] = -serial;
                if (start < 0 || level < height[start]) start = q;
            }
        }
        offer(start);
        crest = start;
        return resume();
    }

    /** Goes on with the search of {@link #measure} and returns its result. */
    double resume() {
        paused = !escape();
        return height[crest] - height[start];
    }

    // On a nearly level floodplain the near rim may still be inside the hollow.
    boolean shelf() { return drop < 4; }

    int reach() { return Math.ceilDiv(far, h) + 2; }
    long lowKey() { return ((long) z(start) << 32) | Integer.toUnsignedLong(x(start)); }

    private int x(int q) { return cx + (q % edge - radius) * pitch; }
    private int z(int q) { return cz + (q / edge - radius) * pitch; }

    private void reset() {
        size = 0;
        if (++serial <= 0) {
            java.util.Arrays.fill(seen, 0);
            serial = 1;
        }
    }

    // The first reachable rim minimises the maximum encountered elevation. Costs are
    // vertex heights, so a vertex can enter the frontier just once, even on flats.
    private boolean escape() {
        for (int pops = 1; size > 0; pops++) {
            if ((pops & 4095) == 0) {
                control.check();
                if (late.getAsBoolean()) return false;
            }
            int q = pop();
            if (height[q] > height[crest]) {
                crest = q;
                if (height[q] - height[start] >= decisiveRise) break;
            }
            if (q < edge || q >= edge * (edge - 1) || q % edge == 0 || q % edge == edge - 1
                    || !Double.isFinite(height[q]) || extended && height[q] <= height[start] - 4) {
                drop = height[start] - height[q];
                break;
            }
            offer(q - edge);
            offer(q - 1);
            offer(q + 1);
            offer(q + edge);
        }
        return true;
    }

    private boolean before(int a, int b) {
        return height[a] < height[b] || height[a] == height[b] && a < b;
    }

    private void offer(int q) {
        if (seen[q] == serial) return;
        if (seen[q] != -serial) height[q] = point(q);
        seen[q] = serial;
        int k = size++;
        while (k > 0) {
            int parent = (k - 1) >>> 1;
            if (!before(q, heap[parent])) break;
            heap[k] = heap[parent];
            k = parent;
        }
        heap[k] = q;
    }

    private int pop() {
        int out = heap[0], q = heap[--size], k = 0;
        while (2 * k + 1 < size) {
            int j = 2 * k + 1;
            if (j + 1 < size && before(heap[j + 1], heap[j])) j++;
            if (!before(heap[j], q)) break;
            heap[k] = heap[j];
            k = j;
        }
        heap[k] = q;
        return out;
    }

    // Reproduce the quantized dry material and ordinary floor terms. Water and unavailable
    // support apertures are free exits. Channel bank geometry is checked in the final bench.
    private double point(int q) {
        int x = x(q), z = z(q);
        far = Math.max(far, Math.max(Math.abs(x - cx), Math.abs(z - cz)));
        return survey(x, z, terrain);
    }

    double sample(int x, int z, TerraceDrainage.HeightSource terrain) {
        raw = Double.NaN;
        sensitivity = plainResponse = 0;
        unweighted = 0;
        if (x < h || z < h || x >= (w - 2) * h || z >= (rows - 2) * h) return Double.NEGATIVE_INFINITY;
        // Match FluvialReader's reciprocal multiplication. In particular a
        // 12-block lattice does not have a single exact binary phase per residue.
        double u = x * (1.0 / h), v = z * (1.0 / h);
        int ix = (int) u, iz = (int) v;
        int cell = iz * w + ix;
        double a = u - ix, b = v - iz;
        if (barred(cell + (a >= 0.5 ? 1 : 0) + (b >= 0.5 ? w : 0))) return Double.NEGATIVE_INFINITY;
        if (terrain == null) {
            double top = base[cell] * (1 - a) + base[cell + 1] * a;
            double bottom = base[cell + w] * (1 - a) + base[cell + w + 1] * a;
            raw = top * (1 - b) + bottom * b;
        } else raw = terrain.height(ox + x, oz + z);
        if (!Double.isFinite(raw)) return Double.NEGATIVE_INFINITY;
        double support = support(cell, a, b);
        sensitivity = support;
        coverage = support;
        if ((h & (h - 1)) == 0) {
            wx = basis[x % h];
            wz = basis[z % h];
        } else {
            CubicBSpline.weights(a, wx = exactX);
            CubicBSpline.weights(b, wz = exactZ);
        }
        double delta = 0, zf = 0, cover = 0, plainWeight = 0, plainHeight = 0;
        // Sum each row first, just as the quantized reader does.
        for (int r = 0; r < 4; r++) {
            int i = cell + (r - 1) * w - 1;
            int q = (iz - windowRow + r - 1) * windowWidth + ix - windowColumn - 1;
            double rowDelta = 0, rowFloor = 0;
            for (int c = 0; c < 4; c++, i++, q++) {
                double t = wx[c] * wz[r];
                if (t == 0) continue;
                if (sealed(i)) return Double.NEGATIVE_INFINITY;
                rowDelta += wx[c] * StoredForm.quantize(dz[q], StoredForm.DZ_QUANTUM);
                short height = StoredForm.quantize(floor[q], StoredForm.Z_QUANTUM);
                rowFloor += wx[c] * height;
                if ((flags[i] & StoredForm.FLOODPLAIN) != 0) {
                    plainWeight += t;
                    plainHeight += t * height;
                }
                if (covered(i)) cover += t;
            }
            delta += wz[r] * rowDelta;
            zf += wz[r] * rowFloor;
        }
        unweighted = delta * StoredForm.DZ_QUANTUM;
        return ground(raw + unweighted * support, support, cover, zf, plainWeight, plainHeight);
    }

    /** {@link #sample} at a column whose native height is known. */
    double compose(int x, int z, float nativeHeight) {
        frozen = nativeHeight;
        return sample(x, z, frozenSource);
    }

    // The nearest knot of a column ends dry ground.
    private boolean barred(int near) {
        int barriers = StoredForm.OWNED | StoredForm.OUTSIDE | StoredForm.LAKE | StoredForm.OCEAN | StoredForm.CHANNEL;
        return (flags[near] & barriers) != StoredForm.OWNED;
    }

    // No dry column may read across such a control.
    private boolean sealed(int i) {
        return (flags[i] & (StoredForm.LAKE | StoredForm.OUTSIDE | StoredForm.OCEAN)) != 0
            || (extra[i] & (StoredForm.ENTRENCHED | StoredForm.TERRACE_MASK)) != 0;
    }

    private boolean covered(int i) {
        return (flags[i] & (StoredForm.FLOODPLAIN | StoredForm.FILLED)) != 0 || (extra[i] & StoredForm.DEPOSIT) != 0;
    }

    // The floor terms on top of the cut surface.
    private double ground(double value, double support, double cover, double zf, double plainWeight, double plainHeight) {
        cover *= support;
        if (cover == 0) return value;
        double amount = Math.min(1, cover * 1.5);
        double target = zf * StoredForm.Z_QUANTUM;
        double excess = read.c4Hydraulics && plainWeight > 0
            ? plainWeight * target - plainHeight * StoredForm.Z_QUANTUM : 0;
        target -= Math.max(0, excess);
        double blend = amount * (1 - read.floorDetailKeep);
        double damped = value + blend * (target - value);
        if (value < target) {
            double hollow = value + amount * (target - read.floorHollowDepth - value);
            if (hollow > damped) blend = amount;
            damped = Math.max(damped, hollow);
        }
        // A lifted coefficient moves both layers. While the cap binds,
        // d(target) = (1 - plainWeight) d(zf) + d(plainHeight).
        sensitivity = support * (1 - blend) + blend * (excess > 0 ? 1 - plainWeight : 1);
        if (excess > 0) plainResponse = blend;
        return damped;
    }

    String origin() { return ox + "," + oz; }
    int worldX(int x) { return ox + x; }
    int worldZ(int z) { return oz + z; }

    double raw() { return raw; }
    double spline() { return unweighted; }
    double fade() { return unweighted * (coverage - 1); }

    double tap(int x, int z, int node) {
        if (sensitivity == 0 && plainResponse == 0) return 0;
        int a = node % w + 1 - (int) (x * (1.0 / h)), b = node / w + 1 - (int) (z * (1.0 / h));
        if (a < 0 || a > 3 || b < 0 || b > 3) return 0;
        double response = sensitivity + ((flags[node] & StoredForm.FLOODPLAIN) == 0 ? 0 : plainResponse);
        return response * wx[a] * wz[b];
    }

    private double support(int cell, double a, double b) {
        int dx = 1, dzEdge = w;
        if (a >= 0.5) { cell++; a = 1 - a; dx = -1; }
        if (b >= 0.5) { cell += w; b = 1 - b; dzEdge = -w; }
        if (!supported(cell)) return 0;
        double scale = supported(cell + dx) ? 1 : 1 - 2 * a;
        if (!supported(cell + dzEdge)) scale = Math.min(scale, 1 - 2 * b);
        if (!supported(cell + dx + dzEdge)) scale = Math.min(scale, 1 - 4 * a * b);
        return scale;
    }

    private boolean supported(int i) { return (extra[i] & StoredForm.WRITE_SUPPORT) != 0; }

    private Block block;

    /** A tile with an unrepresentable control must meet it in ordinary row order, even on a narrow search. */
    boolean representable(int x0, int z0, int side) {
        if (block == null) block = new Block();
        block.axes(x0, z0, side, side);
        return block.controls(side, side);
    }

    /**
     * Composes a rectangle of at most {@link Block#EDGE} by {@link Block#EDGE} columns from the present coefficients,
     * with the same bits as {@link #sample} column by column. No cache is read or filled. Both layers are floats in
     * blocks, a column without dry ground is negative infinity in both. Cheapest inside one world page.
     */
    void load(int x0, int z0, int width, int depth, TerraceDrainage.HeightSource terrain,
              float[] nativeHeight, float[] surface, int offset, int stride) {
        if (block == null) block = new Block();
        block.load(x0, z0, width, depth, terrain, nativeHeight, surface, offset, stride);
    }

    /**
     * Composes a rectangle of a panel again, whose native heights are known, with the same bits as {@link #sample}
     * column by column. A column without dry ground is negative infinity in both layers.
     */
    void recompose(int x0, int z0, int width, int depth, float[] nativeHeight, float[] surface, int offset, int stride) {
        if (block == null) block = new Block();
        for (int j = 0; j < depth; j += Block.EDGE) {
            for (int i = 0; i < width; i += Block.EDGE) {
                int across = Math.min(Block.EDGE, width - i), down = Math.min(Block.EDGE, depth - j);
                block.axes(x0 + i, z0 + j, across, down);
                block.compose(x0 + i, z0 + j, across, down, nativeHeight, surface, offset + j * stride + i, stride,
                    block.controls(across, down));
            }
        }
    }

    /** Number of world page rows a square panel meets. */
    int pageRows(int top, int side) {
        return Math.floorDiv(oz + top + side - 1, Block.EDGE) - Math.floorDiv(oz + top, Block.EDGE) + 1;
    }

    /** Loads the columns of a square panel that lie in one of its {@link #pageRows}, page by page. */
    void loadPageRow(int left, int top, int side, int row, TerraceDrainage.HeightSource terrain,
                     float[] nativeHeight, float[] surface) {
        int start = (Math.floorDiv(oz + top, Block.EDGE) + row) * Block.EDGE - oz;
        int z0 = Math.max(top, start), z1 = Math.min(top + side, start + Block.EDGE);
        for (int x0 = left, x1; x0 < left + side; x0 = x1) {
            x1 = Math.min(left + side, (Math.floorDiv(ox + x0, Block.EDGE) + 1) * Block.EDGE - ox);
            load(x0, z0, x1 - x0, z1 - z0, terrain, nativeHeight, surface, (z0 - top) * side + x0 - left, side);
        }
    }

    // Columns of one lattice cell share their controls and columns of one line share their weights. Every sum keeps
    // the order of sample(). A term sample() skips for a zero weight adds zero here.
    final class Block {
        static final int EDGE = HeightColumns.PAGE;
        static final long BYTES = 48L << 10;
        private static final int SEALED = 1, COVERED = 2, PLAIN = 4, LOOSE = 8, FIRM = 16;
        private final int[] x = new int[EDGE * EDGE], z = new int[EDGE * EDGE], at = new int[EDGE * EDGE];
        private final float[] heights = new float[EDGE * EDGE];
        // The lattice cell and the nearest knot of a column or a line, negative without one.
        private final int[] cellX = new int[EDGE], cellZ = new int[EDGE], nearX = new int[EDGE], nearZ = new int[EDGE];
        private final double[] partX = new double[EDGE], partZ = new double[EDGE];
        private final double[] weightX = new double[4 * EDGE], weightZ = new double[4 * EDGE];
        // For each column of a line what the four rows of controls of its cell give, and the kinds of them all.
        private final double[] lineCut = new double[4 * EDGE], lineBed = new double[4 * EDGE], delta = new double[EDGE];
        private final int[] kinds = new int[EDGE];
        private final int nodes = EDGE / h + 6;
        private final double[] cut = new double[nodes * nodes], bed = new double[nodes * nodes];
        private final byte[] kind = new byte[nodes * nodes];
        private final long[] barriers = new long[nodes];
        private int firstColumn, firstRow;
        private boolean beds, simple, seals;

        private void load(int x0, int z0, int width, int depth, TerraceDrainage.HeightSource terrain,
                          float[] nativeHeight, float[] surface, int offset, int stride) {
            axes(x0, z0, width, depth);
            boolean quick = controls(width, depth);
            boolean screen = quick && seals && terrain instanceof HeightColumns;
            int n = 0;
            for (int j = 0, from = offset; j < depth; j++, from += stride) {
                long blocked = 0;
                if (screen && cellZ[j] >= 0) {
                    int line = cellZ[j] - 1 - firstRow;
                    for (int r = 0; r < 4; r++) blocked |= barriers[line + r];
                }
                for (int i = 0, end; i < width; i = end) {
                    int near = nearX[i];
                    for (end = i + 1; end < width && nearX[end] == near; ) end++;
                    if (near < 0 || nearZ[j] < 0 || barred(nearZ[j] * w + near)) {
                        java.util.Arrays.fill(nativeHeight, from + i, from + end, Float.NEGATIVE_INFINITY);
                        continue;
                    }
                    for (int k = i; k < end; k++) {
                        if (blocked != 0 && (blocked & (15L << (cellX[k] - 1 - firstColumn))) != 0 && sealedAt(k, j)) {
                            nativeHeight[from + k] = Float.NEGATIVE_INFINITY;
                            continue;
                        }
                        x[n] = ox + x0 + k;
                        z[n] = oz + z0 + j;
                        at[n++] = from + k;
                    }
                }
            }
            if (n > 0) read(terrain, n);
            for (int k = 0; k < n; k++) {
                nativeHeight[at[k]] = Float.isFinite(heights[k]) ? heights[k] : Float.NEGATIVE_INFINITY;
            }
            compose(x0, z0, width, depth, nativeHeight, surface, offset, stride, quick);
        }

        private void axes(int x0, int z0, int width, int depth) {
            axis(x0, width, (w - 2) * h, cellX, nearX, partX, weightX, exactX);
            axis(z0, depth, (rows - 2) * h, cellZ, nearZ, partZ, weightZ, exactZ);
        }

        // A column without a native height is negative infinity, and so is every sum with it.
        private void compose(int x0, int z0, int width, int depth, float[] nativeHeight, float[] surface,
                             int offset, int stride, boolean quick) {
            int row = -1;
            for (int j = 0, from = offset; j < depth; j++, from += stride) {
                if (quick && cellZ[j] >= 0) {
                    if (cellZ[j] != row) lines(row = cellZ[j], width);
                    cuts(j, width);
                    if (simple) {
                        for (int i = 0; i < width; i++) {
                            surface[from + i] = (float) (nativeHeight[from + i] + delta[i] * StoredForm.DZ_QUANTUM);
                        }
                        continue;
                    }
                }
                for (int i = 0; i < width; i++) {
                    float height = nativeHeight[from + i];
                    double value = Double.NEGATIVE_INFINITY;
                    if (height != Float.NEGATIVE_INFINITY) {
                        value = quick ? compose(height, i, j, kinds[i])
                            : ValleySection.this.compose(x0 + i, z0 + j, height);
                        if (value == Double.NEGATIVE_INFINITY) nativeHeight[from + i] = Float.NEGATIVE_INFINITY;
                    }
                    surface[from + i] = (float) value;
                }
            }
        }

        private void read(TerraceDrainage.HeightSource terrain, int n) {
            if (terrain instanceof HeightColumns columns) {
                columns.heights(x, z, n, heights);
                return;
            }
            for (int k = 0; k < n; k++) {
                if (terrain != null) heights[k] = terrain.height(x[k], z[k]);
                else {
                    // Without terrain the floats of the lattice's own surface are the native layer.
                    ValleySection.this.sample(x[k] - ox, z[k] - oz, null);
                    heights[k] = (float) raw;
                }
            }
        }

        private void axis(int first, int count, int limit, int[] cell, int[] near, double[] part, double[] weight,
                          double[] line) {
            for (int j = 0; j < count; j++) {
                int p = first + j;
                if (p < h || p >= limit) {
                    cell[j] = near[j] = -1;
                    continue;
                }
                double u = p * (1.0 / h);
                cell[j] = (int) u;
                part[j] = u - cell[j];
                near[j] = cell[j] + (part[j] >= 0.5 ? 1 : 0);
                double[] from = basis[p % h];
                if ((h & (h - 1)) != 0) CubicBSpline.weights(part[j], from = line);
                System.arraycopy(from, 0, weight, 4 * j, 4);
            }
        }

        // False when a control does not fit the stored range: then the single path meets it, or not, as ever.
        private boolean controls(int width, int depth) {
            int lastColumn = -1, lastRow = -1;
            for (int i = width - 1; i >= 0; i--) if (cellX[i] >= 0) {
                lastColumn = Math.max(lastColumn, cellX[i] + 2);
                firstColumn = cellX[i] - 1;
            }
            for (int j = depth - 1; j >= 0; j--) if (cellZ[j] >= 0) {
                lastRow = Math.max(lastRow, cellZ[j] + 2);
                firstRow = cellZ[j] - 1;
            }
            beds = seals = false;
            for (int r = firstRow; r <= lastRow; r++) {
                barriers[r - firstRow] = 0;
                for (int c = firstColumn; c <= lastColumn; c++) {
                    int i = r * w + c, k = (r - firstRow) * nodes + c - firstColumn;
                    int q = (r - windowRow) * windowWidth + c - windowColumn;
                    int bits = supported(i) ? FIRM : LOOSE;
                    if (sealed(i)) {
                        seals = true;
                        barriers[r - firstRow] |= 1L << (c - firstColumn);
                        cut[k] = bed[k] = 0;
                        kind[k] = (byte) (bits | SEALED);
                        continue;
                    }
                    if (covered(i)) {
                        bits |= COVERED;
                        beds = true;
                    }
                    if ((flags[i] & StoredForm.FLOODPLAIN) != 0) bits |= PLAIN;
                    kind[k] = (byte) bits;
                    try {
                        cut[k] = StoredForm.quantize(dz[q], StoredForm.DZ_QUANTUM);
                        bed[k] = StoredForm.quantize(floor[q], StoredForm.Z_QUANTUM);
                    } catch (IllegalStateException outOfRange) {
                        return false;
                    }
                }
            }
            return true;
        }

        private void lines(int row, int width) {
            for (int r = 0; r < 4; r++) {
                int line = (row - 1 + r - firstRow) * nodes - 1 - firstColumn;
                for (int i = 0; i < width; i++) {
                    if (cellX[i] < 0) continue;
                    double sum = 0;
                    for (int c = 0, q = line + cellX[i]; c < 4; c++, q++) sum += weightX[4 * i + c] * cut[q];
                    lineCut[r * EDGE + i] = sum;
                }
                for (int i = 0; beds && i < width; i++) {
                    if (cellX[i] < 0) continue;
                    double sum = 0;
                    for (int c = 0, q = line + cellX[i]; c < 4; c++, q++) sum += weightX[4 * i + c] * bed[q];
                    lineBed[r * EDGE + i] = sum;
                }
            }
            int all = 0;
            for (int i = 0; i < width; i++) {
                if (cellX[i] < 0) continue;
                all |= kinds[i] = i > 0 && cellX[i] == cellX[i - 1] ? kinds[i - 1] : kinds(row, cellX[i]);
            }
            simple = (all & (SEALED | COVERED | LOOSE)) == 0;
        }

        private void cuts(int j, int width) {
            double a = weightZ[4 * j], b = weightZ[4 * j + 1], c = weightZ[4 * j + 2], d = weightZ[4 * j + 3];
            for (int i = 0; i < width; i++) {
                delta[i] = 0.0 + a * lineCut[i] + b * lineCut[EDGE + i] + c * lineCut[2 * EDGE + i]
                    + d * lineCut[3 * EDGE + i];
            }
        }

        // Of the support only the corners of the cell count: LOOSE when one lacks it, FIRM when one has it.
        private int kinds(int row, int column) {
            int all = 0, corner = 0;
            for (int r = 0; r < 4; r++) {
                int line = (row - 1 + r - firstRow) * nodes + column - 1 - firstColumn;
                for (int c = 0; c < 4; c++) {
                    all |= kind[line + c];
                    if ((r == 1 || r == 2) && (c == 1 || c == 2)) corner |= kind[line + c];
                }
            }
            return all & ~(LOOSE | FIRM) | corner & (LOOSE | FIRM);
        }

        // A sealed control makes both layers unavailable before the native sampler is needed. At a lattice
        // line the zero weights still leave the adjacent aperture open.
        private boolean sealedAt(int i, int j) {
            int line = (cellZ[j] - 1 - firstRow) * nodes + cellX[i] - 1 - firstColumn;
            for (int r = 0; r < 4; r++) {
                for (int c = 0; c < 4; c++) {
                    if ((kind[line + r * nodes + c] & SEALED) != 0 && weightX[4 * i + c] * weightZ[4 * j + r] != 0) return true;
                }
            }
            return false;
        }

        private double compose(double height, int i, int j, int kinds) {
            // Away from the valleys no control is supported, and in their middle all are.
            if ((kinds & (SEALED | COVERED | LOOSE)) == 0) return height + delta[i] * StoredForm.DZ_QUANTUM;
            if ((kinds & (SEALED | FIRM)) == 0) return height + delta[i] * StoredForm.DZ_QUANTUM * 0.0;
            int line = (cellZ[j] - 1 - firstRow) * nodes + cellX[i] - 1 - firstColumn;
            if ((kinds & SEALED) != 0 && sealedAt(i, j)) return Double.NEGATIVE_INFINITY;
            double support = (kinds & LOOSE) == 0 ? 1 : support(cellZ[j] * w + cellX[i], partX[i], partZ[j]);
            double value = height + delta[i] * StoredForm.DZ_QUANTUM * support;
            if ((kinds & COVERED) == 0) return value;
            double zf = 0, cover = 0, plainWeight = 0, plainHeight = 0;
            for (int r = 0; r < 4; r++) {
                zf += weightZ[4 * j + r] * lineBed[r * EDGE + i];
                for (int c = 0; c < 4; c++) {
                    int k = line + r * nodes + c;
                    double t = weightX[4 * i + c] * weightZ[4 * j + r];
                    if (t == 0) continue;
                    if ((kind[k] & PLAIN) != 0) {
                        plainWeight += t;
                        plainHeight += t * bed[k];
                    }
                    if ((kind[k] & COVERED) != 0) cover += t;
                }
            }
            return ground(value, support, cover, zf, plainWeight, plainHeight);
        }
    }
}
