package raccoonman.reterraforged.world.worldgen.noise.module;

import java.util.Arrays;
import java.util.IdentityHashMap;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.AddWarp;
import raccoonman.reterraforged.world.worldgen.noise.domain.CensusDomain;
import raccoonman.reterraforged.world.worldgen.noise.domain.CompoundWarp;
import raccoonman.reterraforged.world.worldgen.noise.domain.DirectWarp;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.function.CurveFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * Fixed scratch for one worker evaluating immutable native terrain recipes.
 * A lane always denotes its original coordinate, including after a split or warp.
 * Unknown subtrees retain their own point evaluator and any internal memoization.
 */
@SuppressWarnings("deprecation")
public final class CensusNoiseBatch {
    // The native recipes enter a node with up to 14 slots in use. More slots would not fit TerrainBatch.MAX_BYTES.
    private static final int SLOTS = 20;
    /** A node that starts above this slot goes to the point sampler. A node takes up to four slots, only an erosion more. */
    static final int LAST_START = SLOTS - 6;
    // The badlands hold two results at once and one more below a warp.
    private static final int KEPT = 4;

    private final Counts counts;
    private final float[] memo;
    private Noise shared;
    private boolean ready;

    private final int capacity;
    private final float[][] tmp;
    private final LaneNoise leaves;
    private final LaneNoise.Sites sites = new LaneNoise.Sites();
    // Coordinates by the depth of warps, branches and erosion sites around them.
    private final Lanes[] lanes = new Lanes[SLOTS];
    private int depth;

    // Results of repeated nodes, stacked. Those from keptBase up belong to the coordinates being visited.
    private final IdentityHashMap<Noise, Noise[]> recipes = new IdentityHashMap<>();
    private final Noise[] keptNode = new Noise[KEPT];
    private final int[] keptSeed = new int[KEPT];
    private final float[][] kept;
    private Noise[] repeated;
    private int keptBase, keptTop;
    private IdentityHashMap<Noise, Noise[]> shapes;
    private Noise lowerShape, upperShape;

    /** Optional per-slot counters. No coordinate history survives a call. */
    public static final class Counts {
        private int columns, duplicates, scalarColumns;
        private long rowCacheHits, selectorHits;

        public int columns() { return columns; }
        public int duplicates() { return duplicates; }
        public int scalarColumns() { return scalarColumns; }
        public long rowCacheHits() { return rowCacheHits; }
        public long selectorHits() { return selectorHits; }
    }

    public CensusNoiseBatch(int capacity) {
        this(capacity, null);
    }

    public CensusNoiseBatch(int capacity, Counts counts) {
        if (capacity < 1 || capacity > 256) throw new IllegalArgumentException("capacity must be 1..256");
        this.capacity = capacity;
        this.counts = counts;
        memo = new float[capacity];
        tmp = new float[SLOTS][capacity];
        kept = new float[KEPT][capacity];
        leaves = new LaneNoise(capacity);
        Arrays.setAll(lanes, i -> new Lanes());
    }

    public void reset() {
        ready = false;
        shared = lowerShape = upperShape = null;
        if (counts != null) {
            counts.columns = counts.duplicates = counts.scalarColumns = 0;
            counts.rowCacheHits = counts.selectorHits = 0;
        }
    }

    public void begin(float[] x, float[] z, int n) {
        begin(x, z, n, false);
    }

    public void begin(float[] x, float[] z, int n, boolean scalar) {
        reset();
        if (counts == null) return;
        counts.columns = n;
        if (scalar) counts.scalarColumns = n;
        var positions = new long[n];
        for (int i = 0; i < n; i++) positions[i] = PosUtil.packf(x[i], z[i]);
        Arrays.sort(positions);
        for (int i = 1; i < n; i++) if (positions[i] == positions[i - 1]) counts.duplicates++;
    }

    // TerrainProvider.combine uses the very same selector for all three modules.
    public void recipe(Noise height, Noise erosion, Noise weirdness, boolean keepInputs) {
        ready = false;
        shared = height instanceof Max m && m.input1() instanceof Blend h
                && erosion instanceof Blend e && weirdness instanceof Threshold w
                && h.alpha() == e.alpha() && h.alpha() == w.input() && h.alpha() instanceof Warp
                ? h.alpha() : null;
        lowerShape = upperShape = null;
        if (keepInputs) {
            if (shapes == null) shapes = new IdentityHashMap<>(4);
            Noise[] pair = shapes.computeIfAbsent(weirdness, RepeatedNoise::shapes);
            if (pair.length != 0) {
                lowerShape = pair[0];
                upperShape = pair[1];
            }
        }
    }

    public void compact(int from, int to) {
        if (from == to) return;
        if (ready) memo[to] = memo[from];
        if (lowerShape != null || upperShape != null) {
            for (int i = 0; i < keptTop; i++) kept[i][to] = kept[i][from];
        }
    }

    /** Immediately after height and compact. Only the outer lanes survive a warp or
     * a selection. Carry their pure values, still keyed by node and seed, across both
     * calls. An ordinary eval always starts with empty slots. */
    public void shapes(Noise erosion, Noise weirdness, float[] x, float[] z, int n, float[] e, float[] w) {
        int inputs = lowerShape != null || upperShape != null ? keptTop : 0;
        eval(erosion, x, z, 0, n, e, inputs);
        eval(weirdness, x, z, 0, n, w, inputs);
        lowerShape = upperShape = null;
    }

    private void selector(Noise node, Lanes at, int seed, float[] out, int s) {
        // A nested branch may have different coordinates or a shifted seed.
        if (node != shared || s != 0 || seed != 0) {
            visit(node, at, seed, out, s);
        } else if (ready) {
            System.arraycopy(memo, 0, out, 0, at.n);
            if (counts != null) counts.selectorHits += at.n;
        } else {
            visit(node, at, seed, out, s);
            System.arraycopy(out, 0, memo, 0, at.n);
            ready = true;
        }
    }

    public void eval(Noise node, float[] x, float[] z, int seed, int n, float[] out) {
        eval(node, x, z, seed, n, out, 0);
    }

    private void eval(Noise node, float[] x, float[] z, int seed, int n, float[] out, int inputs) {
        check(x, z, n, out);
        if (n == 0) return;
        begin(node);
        keptTop = inputs;
        lanes[0].set(x, z, n);
        if (out == x || out == z) {
            visit(node, lanes[0], seed, tmp[0], 1);
            System.arraycopy(tmp[0], 0, out, 0, n);
        } else {
            visit(node, lanes[0], seed, out, 0);
        }
        count();
    }

    /** The positions a domain moves the lanes to, as its getX and getZ return them. */
    public void warp(Domain domain, float[] x, float[] z, int seed, int n, float[] outX, float[] outZ) {
        check(x, z, n, outX);
        check(x, z, n, outZ);
        if (n == 0) return;
        begin(null);
        lanes[0].set(x, z, n);
        domain(domain, lanes[0], seed, outX, outZ, 0, true);
        count();
    }

    private void check(float[] x, float[] z, int n, float[] out) {
        if (n < 0 || n > capacity || n > x.length || n > z.length || n > out.length)
            throw new IllegalArgumentException("invalid batch length");
    }

    private void begin(Noise recipe) {
        repeated = recipe == null ? RepeatedNoise.NONE : recipes.computeIfAbsent(recipe, RepeatedNoise::in);
        keptBase = keptTop = depth = 0;
    }

    private void count() {
        if (counts != null) counts.rowCacheHits += leaves.singleCells;
        leaves.singleCells = 0;
    }

    // tmp[0..s) is live in callers. Each child receives its first free slot.
    private void visit(Noise node, Lanes at, int seed, float[] out, int s) {
        if (!isRepeated(node)) {
            sample(node, at, seed, out, s);
            return;
        }
        for (int i = keptBase; i < keptTop; i++) {
            if (keptNode[i] != node || keptSeed[i] != seed) continue;
            System.arraycopy(kept[i], 0, out, 0, at.n);
            return;
        }
        sample(node, at, seed, out, s);
        if (keptTop < KEPT) {
            System.arraycopy(out, 0, kept[keptTop], 0, at.n);
            keptSeed[keptTop] = seed;
            keptNode[keptTop++] = node;
        }
    }

    private boolean isRepeated(Noise node) {
        if (node == lowerShape || node == upperShape) return true;
        for (Noise candidate : repeated) if (candidate == node) return true;
        return false;
    }

    /** Moves to other coordinates. The caller hands the returned value to {@link #leave}. */
    private int enter(float[] x, float[] z, int n) {
        lanes[++depth].set(x, z, n);
        int outer = keptBase;
        keptBase = keptTop;
        return outer;
    }

    private void leave(int outer) {
        depth--;
        keptTop = keptBase;
        keptBase = outer;
    }

    private void sample(Noise node, Lanes at, int seed, float[] out, int s) {
        int n = at.n;
        if (s > LAST_START) {
            scalar(node, at, seed, out);
        } else if (node instanceof Perlin p) {
            if (!leaves.octaves(at, p.frequency(), p.octaves(), p.lacunarity(), p.gain(), p.interpolation(), p.min(), p.max(),
                    false, p.seed(), out, 0, null)) scalar(p, at, seed, out);
        } else if (node instanceof Perlin2 p) {
            if (!leaves.octaves(at, p.frequency(), p.octaves(), p.lacunarity(), p.gain(), p.interpolation(), p.min(), p.max(),
                    true, p.seed(), out, 0, null)) scalar(p, at, seed, out);
        } else if (node instanceof PerlinRidge p) {
            if (!leaves.ridges(at, p.frequency(), p.octaves(), p.lacunarity(), p.gain(), p.interpolation(), p.min(), p.max(),
                    p.spectralWeights(), seed, out)) scalar(p, at, seed, out);
        } else if (node instanceof Billow p) {
            if (leaves.ridges(at, p.frequency(), p.octaves(), p.lacunarity(), p.gain(), p.interpolation(), p.min(), p.max(),
                    p.spectralWeights(), seed, out)) {
                for (int i = 0; i < n; i++) out[i] = 1.0F - out[i];
            } else {
                scalar(p, at, seed, out);
            }
        } else if (node instanceof Simplex p) {
            if (!leaves.simplex(at, p.frequency(), p.octaves(), p.lacunarity(), p.gain(), p.min(), p.max(), Simplex.SCALE,
                    seed, out)) scalar(p, at, seed, out);
        } else if (node instanceof Simplex2 p) {
            if (!leaves.simplex(at, p.frequency(), p.octaves(), p.lacunarity(), p.gain(), p.min(), p.max(), Simplex2.SCALE,
                    seed, out)) scalar(p, at, seed, out);
        } else if (node instanceof Warp w) {
            float[] wx = tmp[s], wz = tmp[s + 1];
            domain(w.domain(), at, seed, wx, wz, s + 2, true);
            int outer = enter(wx, wz, n);
            visit(w.input(), lanes[depth], seed, out, s + 2);
            leave(outer);
        } else if (node instanceof Constant c) {
            Arrays.fill(out, 0, n, c.value());
        } else if (node instanceof ShiftSeed p) {
            visit(p.input(), at, seed + p.shift(), out, s);
        } else if (node instanceof Cache2d c) {
            cached(c.cache().get(), at, seed, out, s);
        } else if (node instanceof Cache2d.Cached c) {
            cached(c, at, seed, out, s);
        } else if (node instanceof Noises.HolderHolder h) {
            visit(h.holder().value(), at, seed, out, s);
        } else if (node instanceof Multiply p) {
            visit(p.input1(), at, seed, out, s);
            if (p.input2() instanceof Constant c && c.value() > 0.0F) {
                LaneMath.timesPositive(out, n, c.value());
            } else {
                float[] b = tmp[s];
                int nonzero = selected(p.input2(), at, seed, b, s + 1, out, 0.0F, NONZERO);
                if (nonzero == n) LaneMath.times(out, b, n);
                else for (int i = 0; i < n; i++) out[i] = out[i] != 0.0F ? out[i] * b[i] : 0.0F;
            }
        } else if (node instanceof Add p) {
            visit(p.input1(), at, seed, out, s);
            if (p.input2() instanceof Constant c) {
                LaneMath.plus(out, n, c.value());
            } else {
                visit(p.input2(), at, seed, tmp[s], s + 1);
                LaneMath.plus(out, tmp[s], n);
            }
        } else if (node instanceof Blend p) {
            blend(p, at, seed, out, s);
        } else if (node instanceof Clamp p) {
            visit(p.input(), at, seed, out, s);
            if (p.min() instanceof Constant lo && p.max() instanceof Constant hi) {
                for (int i = 0; i < n; i++) out[i] = NoiseUtil.clamp(out[i], lo.value(), hi.value());
            } else {
                float[] lo = tmp[s], hi = tmp[s + 1];
                visit(p.min(), at, seed, lo, s + 1);
                visit(p.max(), at, seed, hi, s + 2);
                for (int i = 0; i < n; i++) out[i] = NoiseUtil.clamp(out[i], lo[i], hi[i]);
            }
        } else if (node instanceof Map p) {
            float min = p.alpha().minValue(), span = p.alpha().maxValue() - min;
            visit(p.alpha(), at, seed, out, s);
            if (p.from() instanceof Constant a && p.to() instanceof Constant b) {
                LaneMath.map(out, n, min, span, a.value(), b.value() - a.value());
            } else {
                float[] a = tmp[s], b = tmp[s + 1];
                visit(p.from(), at, seed, a, s + 1);
                visit(p.to(), at, seed, b, s + 2);
                for (int i = 0; i < n; i++) out[i] = a[i] + (out[i] - min) / span * (b[i] - a[i]);
            }
        } else if (node instanceof Alpha p) {
            visit(p.input(), at, seed, out, s);
            if (p.alpha() instanceof Constant c) {
                LaneMath.alpha(out, n, c.value());
            } else {
                float[] a = tmp[s];
                visit(p.alpha(), at, seed, a, s + 1);
                for (int i = 0; i < n; i++) out[i] = out[i] * a[i] + (1.0F - a[i]);
            }
        } else {
            transform(node, at, seed, out, s);
        }
    }

    private static void scalar(Noise node, Lanes at, int seed, float[] out) {
        for (int i = 0; i < at.n; i++) out[i] = node.compute(at.x[i], at.z[i], seed);
    }

    private void cached(Cache2d.Cached c, Lanes at, int seed, float[] out, int s) {
        if (c.getClass() != Cache2d.Cached.class) {
            scalar(c, at, seed, out);
            return;
        }
        int n = at.n, hit = 0;
        while (hit < n && c.matches(PosUtil.packf(at.x[hit], at.z[hit]), seed)) hit++;
        if (hit == n) {
            Arrays.fill(out, 0, n, c.value);
            return;
        }
        visit(c.noise, at, seed, out, s);
        if (hit != 0) Arrays.fill(out, 0, hit, c.value);
        c.remember(PosUtil.packf(at.x[n - 1], at.z[n - 1]), seed, out[n - 1]);
    }

    private void transform(Noise node, Lanes at, int seed, float[] out, int s) {
        int n = at.n;
        if (node instanceof Max p) {
            visit(p.input1(), at, seed, out, s);
            if (p.input2() instanceof Constant b) {
                for (int i = 0; i < n; i++) out[i] = Math.max(out[i], b.value());
            } else {
                visit(p.input2(), at, seed, tmp[s], s + 1);
                for (int i = 0; i < n; i++) out[i] = Math.max(out[i], tmp[s][i]);
            }
        } else if (node instanceof Min p) {
            visit(p.input1(), at, seed, out, s);
            visit(p.input2(), at, seed, tmp[s], s + 1);
            for (int i = 0; i < n; i++) out[i] = Math.min(out[i], tmp[s][i]);
        } else if (node instanceof Curve p) {
            visit(p.input(), at, seed, out, s);
            CurveFunction curve = p.curveFunction();
            if (curve instanceof Interpolation known) LaneMath.weights(out, n, known, out);
            else for (int i = 0; i < n; i++) out[i] = curve.apply(out[i]);
        } else if (node instanceof Invert p) {
            float min = p.input().minValue(), max = p.input().maxValue();
            visit(p.input(), at, seed, out, s);
            for (int i = 0; i < n; i++) out[i] = max - NoiseUtil.clamp(out[i], min, max);
        } else if (node instanceof Abs p) {
            visit(p.input(), at, seed, out, s);
            for (int i = 0; i < n; i++) out[i] = Math.abs(out[i]);
        } else if (node instanceof Power p) {
            visit(p.input(), at, seed, out, s);
            for (int i = 0; i < n; i++) out[i] = NoiseUtil.pow(out[i], p.power());
        } else if (node instanceof PowerCurve p) {
            visit(p.input(), at, seed, out, s);
            float mid = p.mid();
            for (int i = 0; i < n; i++) {
                float u = out[i] >= mid ? mid + NoiseUtil.pow(out[i] - mid, p.power())
                        : mid - NoiseUtil.pow(mid - out[i], p.power());
                out[i] = NoiseUtil.map(u, p.min(), p.max(), p.max() - p.min());
            }
        } else if (node instanceof Boost p) {
            visit(p.input(), at, seed, out, s);
            for (int j = 0; j < p.iterations(); j++)
                for (int i = 0; i < n; i++) out[i] = NoiseUtil.pow(out[i], 1.0F - out[i]);
        } else if (node instanceof Frequency p) {
            float[] a = tmp[s], b = tmp[s + 1];
            visit(p.xFreq(), at, seed, a, s + 1);
            visit(p.zFreq(), at, seed, b, s + 2);
            for (int i = 0; i < n; i++) {
                a[i] = at.x[i] * a[i];
                b[i] = at.z[i] * b[i];
            }
            int outer = enter(a, b, n);
            visit(p.input(), lanes[depth], seed, out, s + 2);
            leave(outer);
        } else if (node instanceof Steps p && p.steps() instanceof Constant count
                && p.slopeMin() instanceof Constant lo && p.slopeMax() instanceof Constant hi) {
            visit(p.input(), at, seed, out, s);
            float range = hi.value() - lo.value(), k = count.value();
            for (int i = 0; i < n; i++) {
                if (range <= 0.0F) {
                    out[i] = (int) (out[i] * k) / k;
                } else {
                    float u = 1.0F - out[i], value = (int) (u * k) / k;
                    float a = NoiseUtil.map((u - value) * k, lo.value(), hi.value(), range);
                    out[i] = 1.0F - NoiseUtil.lerp(value, u, p.slopeCurve().apply(a));
                }
            }
        } else if (node instanceof Gradient p && p.lower() instanceof Constant lo
                && p.upper() instanceof Constant hi && p.strength() instanceof Constant amount) {
            visit(p.input(), at, seed, out, s);
            for (int i = 0; i < n; i++) {
                float v = out[i];
                if (v > hi.value()) continue;
                float a = 1.0F - (v - lo.value()) / (hi.value() - lo.value());
                out[i] = NoiseUtil.pow(v, v < lo.value() ? 1.0F - amount.value() : 1.0F - amount.value() * a);
            }
        } else if (node instanceof Threshold p && p.threshold() instanceof Constant cut) {
            selector(p.input(), at, seed, out, s);
            if (LaneMath.high(out, n) <= cut.value()) {
                visit(p.lower(), at, seed, out, s);
                return;
            }
            float[] lo = tmp[s], hi = tmp[s + 1];
            selected(p.lower(), at, seed, lo, s + 1, out, cut.value(), NOT_ABOVE);
            selected(p.upper(), at, seed, hi, s + 2, out, cut.value(), ABOVE);
            for (int i = 0; i < n; i++) out[i] = out[i] > cut.value() ? hi[i] : lo[i];
        } else if (node instanceof AdvancedTerrace p && p.slope() instanceof Constant slope) {
            terrace(p, slope.value(), at, seed, out, s);
        } else if (node instanceof Terrace p && p.ramp() instanceof Constant && p.cliff() instanceof Constant
                && p.rampHeight() instanceof Constant) {
            visit(p.input(), at, seed, out, s);
            for (int i = 0; i < n; i++) out[i] = p.level(out[i], at.x[i], at.z[i], seed);
        } else if (node instanceof ErosionInputCache p) {
            visit(p.source(), at, seed, out, s);
        } else if (node instanceof Cubic p && leaves.cubic(at, p, seed, out)
                || node instanceof WorleyEdge w && leaves.worleyEdge(at, w, seed, out)
                || node instanceof Erosion e && erosion(e, at, seed, out, s)) {
            // The condition has written the lanes.
        } else {
            scalar(node, at, seed, out);
        }
    }

    private void terrace(AdvancedTerrace p, float slope, Lanes at, int seed, float[] out, int s) {
        int n = at.n;
        visit(p.source(), at, seed, out, s);
        float[] mask = tmp[s], mod = tmp[s + 1];
        selected(p.mask(), at, seed, mask, s + 1, out, p.blendMin(), NOT_AT_MOST);
        for (int i = 0; i < n; i++) if (out[i] <= p.blendMin()) mask[i] = 0.0F;
        selected(p.modulation(), at, seed, mod, s + 2, mask, 0.0F, NONZERO);
        float max = p.source().maxValue() + p.modulation().maxValue();
        for (int i = 0; i < n; i++) {
            if (mask[i] == 0.0F) continue;
            float v = out[i], t = v;
            for (int j = 1; j <= p.octaves(); j++) {
                int steps = p.steps() * j;
                float stepped = (float) NoiseUtil.round(t * steps) / steps;
                t = stepped + (v - stepped) * slope;
            }
            float a = v > p.blendMax() ? 1.0F : (v - p.blendMin()) / (p.blendMax() - p.blendMin());
            if (mask[i] != 1.0F) a *= mask[i];
            out[i] = NoiseUtil.lerp(v, (t + mod[i]) / max, a);
        }
    }

    // Only the memo of the native recipes promises an input without position memory, which can be read in any order.
    private boolean erosion(Erosion p, Lanes at, int seed, float[] out, int s) {
        if (!(p.input() instanceof ErosionInputCache memo) || at.n < LaneNoise.FEW || p.octaves() < 1 || s > SLOTS - 13) return false;
        float[] sum = tmp[s], heights = tmp[s + 5];
        sites.x = tmp[s + 1];
        sites.z = tmp[s + 2];
        sites.lowX = tmp[s + 3];
        sites.lowZ = tmp[s + 4];
        sites.gridSize = p.gridSize();
        for (sites.octave = 0; sites.octave < p.octaves(); sites.octave++, sites.gridSize *= p.distanceFallOff()) {
            if (!leaves.sites(at, p.lacunarity(), sites)) return false;
        }
        visit(memo.source(), at, seed, out, s);
        Arrays.fill(sum, 0, at.n, 0.0F);
        float gain = 1.0F, max = 0.0F;
        sites.gridSize = p.gridSize();
        for (sites.octave = 0; sites.octave < p.octaves(); sites.octave++, sites.gridSize *= p.distanceFallOff()) {
            leaves.sites(at, p.lacunarity(), sites);
            heights(p, memo, heights, s + 6);
            lowestNeighbours(heights);
            leaves.erode(at, p.lacunarity(), sites, gain, sum);
            max += gain;
            gain *= p.amplitude();
        }
        for (int i = 0; i < at.n; i++) {
            float value = out[i], erosion = sum[i] / max;
            out[i] = NoiseUtil.lerp(erosion, value, p.blendMode().blend(value, erosion, p.strength()));
        }
        return true;
    }

    // The neighbour columns are free until the lowest sites are chosen, so they hold what the memo does not know yet.
    private void heights(Erosion p, ErosionInputCache memo, float[] heights, int s) {
        var state = memo.threadState();
        float[] x = sites.x, z = sites.z, missingX = sites.lowX, missingZ = sites.lowZ, found = tmp[s];
        int count = sites.count(), missing = 0;
        for (int i = 0; i < count; i++) {
            int cellX = sites.west + i % sites.columns, cellZ = sites.north + i / sites.columns;
            var site = NoiseUtil.cell(p.seed(), cellX, cellZ);
            x[i] = (cellX + site.x()) * sites.gridSize;
            z[i] = (cellZ + site.y()) * sites.gridSize;
            int at = state.find(x[i], z[i], 0);
            if (at >= 0) {
                heights[i] = state.value(at);
            } else {
                missingX[missing] = x[i];
                missingZ[missing++] = z[i];
            }
        }
        if (missing == 0) return;
        int outer = enter(missingX, missingZ, missing);
        visit(memo.source(), lanes[depth], 0, found, s + 1);
        leave(outer);
        for (int i = 0, k = 0; k < missing; i++) {
            if (x[i] != missingX[k] || z[i] != missingZ[k]) continue;
            heights[i] = found[k];
            state.put(x[i], z[i], 0, found[k++]);
        }
    }

    private void lowestNeighbours(float[] heights) {
        for (int row = 1; row < sites.rows - 1; row++) {
            for (int column = 1; column < sites.columns - 1; column++) {
                int i = row * sites.columns + column, best = i;
                float lowest = Float.MAX_VALUE;
                for (int j = 0; j < 9; j++) {
                    int k = i + (j / 3 - 1) * sites.columns + j % 3 - 1;
                    if (heights[k] < lowest) {
                        lowest = heights[k];
                        best = k;
                    }
                }
                sites.lowX[i] = sites.x[best];
                sites.lowZ[i] = sites.z[best];
            }
        }
    }

    private void blend(Blend p, Lanes at, int seed, float[] out, int s) {
        float min = p.alpha().minValue(), max = p.alpha().maxValue();
        float mid = min + (max - min) * p.mid();
        float low = Math.max(min, mid - p.range() / 2.0F);
        float high = Math.min(max, mid + p.range() / 2.0F);
        if (low > high) {
            scalar(p, at, seed, out);
            return;
        }
        selector(p.alpha(), at, seed, out, s);
        // Most batches lie on one side of the blend.
        if (LaneMath.high(out, at.n) < low) {
            visit(p.lower(), at, seed, out, s);
            return;
        }
        if (LaneMath.low(out, at.n) > high) {
            visit(p.upper(), at, seed, out, s);
            return;
        }
        float[] lower = tmp[s], upper = tmp[s + 1];
        selected(p.lower(), at, seed, lower, s + 1, out, high, NOT_ABOVE);
        selected(p.upper(), at, seed, upper, s + 2, out, low, NOT_BELOW);
        for (int i = 0; i < at.n; i++) {
            float a = out[i];
            out[i] = a < low ? lower[i] : a > high ? upper[i]
                    : NoiseUtil.lerp(lower[i], upper[i], p.interpolation().apply((a - low) / (high - low)));
        }
    }

    private static final int NONZERO = 0, NOT_ABOVE = 1, NOT_BELOW = 2, ABOVE = 3, NOT_AT_MOST = 4;

    private static boolean active(float value, float edge, int mode) {
        return switch (mode) {
            case NONZERO -> value != 0.0F;
            case NOT_ABOVE -> !(value > edge);
            case NOT_BELOW -> !(value < edge);
            case ABOVE -> value > edge;
            case NOT_AT_MOST -> !(value <= edge);
            default -> throw new AssertionError();
        };
    }

    // The range of the control answers for most batches at once. False only means that the lanes have to be asked.
    private static boolean allActive(float[] control, int n, float edge, int mode) {
        return switch (mode) {
            case NONZERO, ABOVE, NOT_AT_MOST -> LaneMath.low(control, n) > edge;
            case NOT_ABOVE -> LaneMath.high(control, n) <= edge;
            case NOT_BELOW -> LaneMath.low(control, n) >= edge;
            default -> throw new AssertionError();
        };
    }

    // Compact only a partial branch. Scatter backwards so that a lane cannot clobber a later result.
    // Returns the number of active lanes. The others keep what was in out.
    private int selected(Noise child, Lanes at, int seed, float[] out, int s, float[] control, float edge, int mode) {
        int n = at.n, k = allActive(control, n, edge, mode) ? n : 0;
        while (k < n && active(control[k], edge, mode)) k++;
        if (k == n) {
            visit(child, at, seed, out, s);
            return n;
        }
        float[] a = tmp[s], b = tmp[s + 1];
        if (k > 0) {
            System.arraycopy(at.x, 0, a, 0, k);
            System.arraycopy(at.z, 0, b, 0, k);
        }
        for (int i = k + 1; i < n; i++) {
            if (!active(control[i], edge, mode)) continue;
            a[k] = at.x[i];
            b[k++] = at.z[i];
        }
        if (k == 0) return 0;
        int outer = enter(a, b, k), active = k;
        // What is known at all lanes is also known at the active ones.
        for (int j = outer; j < keptBase && keptTop < KEPT; j++) {
            float[] from = kept[j], to = kept[keptTop];
            for (int i = 0, m = 0; m < k; i++) if (active(control[i], edge, mode)) to[m++] = from[i];
            keptSeed[keptTop] = keptSeed[j];
            keptNode[keptTop++] = keptNode[j];
        }
        visit(child, lanes[depth], seed, out, s + 2);
        leave(outer);
        for (int i = n - 1; k > 0; i--) if (active(control[i], edge, mode)) out[i] = out[--k];
        return active;
    }

    // absolute requests getX/getZ. CompoundWarp uses the first absolute position
    // to sample the second offset, then adds that offset to the ORIGINAL position.
    private void domain(Domain d, Lanes at, int seed, float[] a, float[] b, int s, boolean absolute) {
        Noise mx = CensusDomain.mappedX(d);
        Noise direction = CensusDomain.direction(d);
        float[] x = at.x, z = at.z;
        int n = at.n;
        if (s > SLOTS - 3) {
            scalarDomain(d, at, seed, a, b, absolute);
            return;
        }
        if (mx != null || direction != null) {
            Noise distance = CensusDomain.distance(d);
            if (mx != null) {
                Noise mz = CensusDomain.mappedZ(d);
                if (!centred(mx, mz, at, a, b)) {
                    visit(mx, at, seed, a, s);
                    visit(mz, at, seed, b, s);
                }
            } else {
                visit(direction, at, seed, a, s);
                for (int i = 0; i < n; i++) {
                    float angle = a[i] * 6.2831855F;
                    a[i] = NoiseUtil.sin(angle);
                    b[i] = NoiseUtil.cos(angle);
                }
            }
            if (distance instanceof Constant c) {
                float k = c.value();
                if (absolute) {
                    LaneMath.move(x, a, n, k);
                    LaneMath.move(z, b, n, k);
                    return;
                }
                LaneMath.scale(a, n, k, a);
                LaneMath.scale(b, n, k, b);
            } else {
                visit(distance, at, seed, tmp[s], s + 1);
                LaneMath.times(a, tmp[s], n);
                LaneMath.times(b, tmp[s], n);
            }
        } else if (d instanceof AddWarp w) {
            float[] cx = tmp[s], cz = tmp[s + 1];
            domain(w.input1(), at, seed, a, b, s, false);
            domain(w.input2(), at, seed, cx, cz, s + 2, false);
            LaneMath.plus(a, cx, n);
            LaneMath.plus(b, cz, n);
        } else if (d instanceof CompoundWarp w) {
            float[] cx = tmp[s], cz = tmp[s + 1];
            domain(w.input1(), at, seed, cx, cz, s + 2, true);
            int outer = enter(cx, cz, n);
            domain(w.input2(), lanes[depth], seed, a, b, s + 2, false);
            leave(outer);
        } else if (d instanceof DirectWarp) {
            Arrays.fill(a, 0, n, 0.0F);
            Arrays.fill(b, 0, n, 0.0F);
        } else {
            scalarDomain(d, at, seed, a, b, absolute);
            return;
        }
        if (absolute) {
            LaneMath.move(x, a, n);
            LaneMath.move(z, b, n);
        }
    }

    private static void scalarDomain(Domain d, Lanes at, int seed, float[] a, float[] b, boolean absolute) {
        for (int i = 0; i < at.n; i++) {
            float x = at.x[i], z = at.z[i];
            a[i] = absolute ? d.getX(x, z, seed) : d.getOffsetX(x, z, seed);
            b[i] = absolute ? d.getZ(x, z, seed) : d.getOffsetZ(x, z, seed);
        }
    }

    /** Two axes that differ only in the seed share their coordinates, never the gradients. */
    private boolean centred(Noise mx, Noise mz, Lanes at, float[] a, float[] b) {
        Noise u = centred(mx), v = centred(mz);
        boolean known = u instanceof Perlin p && v instanceof Perlin q && alike(p, q)
            ? leaves.octaves(at, p.frequency(), p.octaves(), p.lacunarity(), p.gain(), p.interpolation(), p.min(), p.max(),
                false, p.seed(), a, q.seed(), b)
            : u instanceof Perlin2 p2 && v instanceof Perlin2 q2 && alike(p2, q2)
                && leaves.octaves(at, p2.frequency(), p2.octaves(), p2.lacunarity(), p2.gain(), p2.interpolation(), p2.min(), p2.max(),
                    true, p2.seed(), a, q2.seed(), b);
        if (!known) return false;
        // The map from [0, 1] to [-0.5, 0.5] divides and multiplies by one.
        LaneMath.plus(a, at.n, -0.5F);
        LaneMath.plus(b, at.n, -0.5F);
        return true;
    }

    private static Noise centred(Noise mapped) {
        return mapped instanceof Map m && m.from() instanceof Constant lo && lo.value() == -0.5F
            && m.to() instanceof Constant hi && hi.value() == 0.5F ? m.alpha() : null;
    }

    private static boolean alike(Perlin a, Perlin b) {
        return a.octaves() == b.octaves() && a.interpolation() == b.interpolation() && a.frequency() == b.frequency()
            && a.lacunarity() == b.lacunarity() && a.gain() == b.gain() && a.min() == b.min() && a.max() == b.max();
    }

    private static boolean alike(Perlin2 a, Perlin2 b) {
        return a.octaves() == b.octaves() && a.interpolation() == b.interpolation() && a.frequency() == b.frequency()
            && a.lacunarity() == b.lacunarity() && a.gain() == b.gain() && a.min() == b.min() && a.max() == b.max();
    }
}
