package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Local lower bound on dry escape. A square rim is an optimistic outlet, never a wall.
 * The initial flood selects candidate windows. Joint projection uses the same material sampler.
 */
final class ValleySection {
    private final float[] base, dz, floor;
    private final byte[] flags, extra;
    private final ReadParameters read;
    private final int w, rows, h, ox, oz;
    private final double[][] basis;
    private double[] wx, wz;
    private final double[] exactX = new double[4], exactZ = new double[4];
    private double plainResponse;
    private Tiles points, coarse;
    private ValleyGradeProjection.Counts stats;
    private final int[] seen, heap;
    private final double[] height;
    private int far;
    private boolean extended;
    private double drop;
    private int cx, cz, pitch, edge, radius, serial, size, start, crest;
    private TerraceDrainage.HeightSource terrain;
    private double raw, sensitivity, unweighted, coverage;


    ValleySection(ErosionState state, int ox, int oz, float[] dz, float[] floor, byte[] flags,
                  byte[] extra, ReadParameters read) {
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
        int side = Math.max(16 * h, Math.min(48 * h, 768)) + 1;
        height = new double[side * side];
        heap = new int[height.length];
        seen = new int[height.length];
    }

    // A survey has no mutable coefficients. Lanes own complete rows of cache
    // tiles, their point sampler, and the interpolation scratch. Never share
    // the coordinator's point object or run a trial on this cache.
    private ValleySection(ValleySection other, TerraceDrainage.HeightSource source) {
        ox = other.ox;
        oz = other.oz;
        dz = other.dz;
        floor = other.floor;
        flags = other.flags;
        extra = other.extra;
        read = other.read;
        base = other.base;
        w = other.w;
        rows = other.rows;
        h = other.h;
        basis = other.basis;
        terrain = source;
        height = null;
        heap = seen = null;
    }

    private ValleySection[] lanes;
    private long workNs;
    private int misses;

    void prepare(int left, int top, int side, TerraceDrainage.HeightSource source) {
        if (stats == null || stats.pool == null || !(source instanceof TerraceDrainage.ParallelHeightSource terrain)
                || left < 0 || top < 0 || side > 769) return;
        if (lanes == null) {
            int count = stats.pool.threads();
            stats.workspace.claim(2048L + 8192L * count);
            lanes = new ValleySection[count];
            for (int i = 0; i < count; i++) lanes[i] = new ValleySection(this, terrain.pointSampler());
        }
        if (points == null) points = new Tiles(4096, 1, true);
        points.prior = -1;
        Thread coordinator = Thread.currentThread();
        int count = Math.min(lanes.length, ((top + side - 1) >>> 4) - (top >>> 4) + 1);
        stats.pool.forTasks(count, lane -> {
            long start = stats.log && Thread.currentThread() != coordinator ? ValleyGradeProjection.cpu() : -1;
            ValleySection owner = lanes[lane];
            owner.misses = points.fillRows(owner, left, top, side, lane, count);
            owner.workNs = start < 0 ? 0 : ValleyGradeProjection.cpu() - start;
        });
        for (int i = 0; i < count; i++) {
            stats.workerNs += lanes[i].workNs;
            stats.prefilled += lanes[i].misses;
        }
    }

    // The first survey is immutable. Sampling here is never used for a trial
    // surface, for a derivative or across packs. Each cache is coordinator-local.
    void begin(ValleyGradeProjection.Counts counts) {
        stats = counts;
        coarse = new Tiles(512, Math.max(1, h / 4), false);
    }

    private final class Tiles {
        private final int stride, mask;
        private final long[] keys;
        private final double[] values;
        private final float[] nativeHeights;
        private final int[] filled;
        private int last = -1;
        private long prior = -1;

        Tiles(int count, int stride, boolean exact) {
            this.stride = stride;
            mask = count - 1;
            stats.workspace.claim(2048L + count * (16 * 16 * (exact ? 12 : 8) + 16 * 4 + 8));
            keys = new long[count];
            values = new double[count * 256];
            nativeHeights = exact ? new float[count * 256] : null;
            filled = new int[count * 16];
        }

        // At most 49 consecutive tiles in either dimension, so distinct
        // tiles in a panel never alias. A different panel still checks its key.
        private int bucket(int tx, int tz) {
            return nativeHeights != null ? ((tz & 63) << 6) | (tx & 63)
                : (tx * 0x9e3779b9 + tz * 0x85ebca6b) & mask;
        }

        private int fillRows(ValleySection owner, int left, int top, int side, int lane, int count) {
            int misses = 0;
            for (int tz = (top >>> 4) + lane; tz <= (top + side - 1) >>> 4; tz += count) {
                for (int tx = left >>> 4; tx <= (left + side - 1) >>> 4; tx++) {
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
                return values[slot];
            }
            double value = sample(x, z, terrain);
            if (nativeHeights != null) {
                nativeHeights[slot] = (float) raw;
                stats.terrainMiss++;
            }
            values[slot] = value;
            filled[row] |= bit;
            return value;
        }
    }

    double survey(int x, int z, TerraceDrainage.HeightSource terrain) {
        if (stats == null) return sample(x, z, terrain);
        if (terrain == null) return coarse.get(x, z, null);
        if (points == null) points = new Tiles(4096, 1, true);
        return points.get(x, z, terrain);
    }

    // Try one actual path at the permitted height. An exhausted search
    // budget is inconclusive and always falls back to the original proof.
    boolean drains(int x, int z, int radius, int dx, int dz, float limit, TerraceDrainage.HeightSource source) {
        int side = 2 * radius + 1;
        if (side * side > heap.length) return false;
        reset();
        int start = (radius + dz) * side + radius + dx;
        seen[start] = serial;
        heap[size++] = start;
        for (int budget = 8 * radius; budget > 0 && size > 0; budget--) {
            int p = heap[--size];
            int a = p % side - radius, b = p / side - radius;
            float value = (float) survey(x + a, z + b, source);
            if (value > limit) continue;
            if (!Float.isFinite(value) || Math.abs(a) == radius || Math.abs(b) == radius) return true;
            // Prefer progress toward the closest side. All four directions
            // remain legal when an adjoining shoulder blocks that route.
            int along = a < 0 ? -1 : 1, across = b < 0 ? -side : side;
            if (Math.abs(a) < Math.abs(b)) {
                int swap = along;
                along = across;
                across = swap;
            }
            push(p - along);
            push(p - across);
            push(p + across);
            push(p + along);
        }
        return false;
    }

    private void push(int p) {
        if (seen[p] == serial) return;
        seen[p] = serial;
        heap[size++] = p;
    }

    // A fast lower bound. The component solve evaluates all lows, including non-seed columns.
    double measure(int i, boolean fine, TerraceDrainage.HeightSource source) {
        return measure(i, fine, source, false);
    }

    double measure(int i, boolean fine, TerraceDrainage.HeightSource source, boolean wide) {
        far = 0;
        drop = Double.POSITIVE_INFINITY;
        extended = wide;
        terrain = source;
        cx = i % w * h;
        cz = i / w * h;
        pitch = fine ? 1 : Math.max(1, h / 4);
        radius = (wide ? Math.min(24 * h, 384) : 8 * h) / pitch;
        edge = radius * 2 + 1;
        reset();
        int half = h / (2 * pitch);
        start = -1;
        for (int z = -half; z <= half; z++) {
            for (int x = -half; x <= half; x++) {
                int q = (z + radius) * edge + x + radius;
                double level = point(q);
                if (!Double.isFinite(level)) return 0;
                if (start < 0 || level < height[start]) {
                    start = q;
                    height[q] = level;
                }
            }
        }
        crest = escape();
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
        if (++serial == 0) {
            java.util.Arrays.fill(seen, 0);
            serial++;
        }
    }

    // The first reachable rim minimises the maximum encountered elevation. Costs are
    // vertex heights, so a vertex can enter the frontier just once, even on flats.
    private int escape() {
        offer(start);
        int saddle = start;
        while (size > 0) {
            int q = pop();
            if (height[q] > height[saddle]) saddle = q;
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
        return saddle;
    }

    private boolean before(int a, int b) {
        return height[a] < height[b] || height[a] == height[b] && a < b;
    }

    private void offer(int q) {
        if (seen[q] == serial) return;
        seen[q] = serial;
        height[q] = point(q);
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
        int near = cell + (a >= 0.5 ? 1 : 0) + (b >= 0.5 ? w : 0);
        int barriers = StoredForm.OWNED | StoredForm.OUTSIDE | StoredForm.LAKE | StoredForm.OCEAN | StoredForm.CHANNEL;
        if ((flags[near] & barriers) != StoredForm.OWNED) return Double.NEGATIVE_INFINITY;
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
            double rowDelta = 0, rowFloor = 0;
            for (int c = 0; c < 4; c++, i++) {
                double t = wx[c] * wz[r];
                if (t == 0) continue;
                if ((flags[i] & (StoredForm.LAKE | StoredForm.OUTSIDE | StoredForm.OCEAN)) != 0
                        || (extra[i] & (StoredForm.ENTRENCHED | StoredForm.TERRACE_MASK)) != 0) {
                    return Double.NEGATIVE_INFINITY;
                }
                rowDelta += wx[c] * StoredForm.quantize(dz[i], StoredForm.DZ_QUANTUM);
                short height = StoredForm.quantize(floor[i], StoredForm.Z_QUANTUM);
                rowFloor += wx[c] * height;
                if ((flags[i] & StoredForm.FLOODPLAIN) != 0) {
                    plainWeight += t;
                    plainHeight += t * height;
                }
                if ((flags[i] & (StoredForm.FLOODPLAIN | StoredForm.FILLED)) != 0
                        || (extra[i] & StoredForm.DEPOSIT) != 0) cover += t;
            }
            delta += wz[r] * rowDelta;
            zf += wz[r] * rowFloor;
        }
        unweighted = delta * StoredForm.DZ_QUANTUM;
        double value = raw + unweighted * support;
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
}
