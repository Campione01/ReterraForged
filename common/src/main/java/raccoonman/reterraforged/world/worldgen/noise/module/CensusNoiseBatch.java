package raccoonman.reterraforged.world.worldgen.noise.module;

import java.util.Arrays;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil.Vec2f;
import raccoonman.reterraforged.world.worldgen.noise.domain.AddWarp;
import raccoonman.reterraforged.world.worldgen.noise.domain.CensusDomain;
import raccoonman.reterraforged.world.worldgen.noise.domain.CompoundWarp;
import raccoonman.reterraforged.world.worldgen.noise.domain.DirectWarp;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * Fixed scratch for one worker evaluating immutable native terrain recipes.
 * A lane always denotes its original coordinate, including after a split or warp.
 * Unknown subtrees retain their own point evaluator and any internal memoization.
 */
@SuppressWarnings("deprecation")
public final class CensusNoiseBatch {
    private static final int SLOTS = 32;

    private final CensusRows rows = new CensusRows();
    private final float[] memo;
    private Noise shared;
    private boolean ready;

    private final int capacity;
    private final float[][] tmp;
    private final float[] px, pz, dx, dz, tx, tz, weights;

    // One chain of contiguous runs per gradient cell. Only occupied slots are reset.
    private final int[] groups, next, end, heads;
    private final long[] keys;

    public CensusNoiseBatch(int capacity) {
        if (capacity < 1 || capacity > 256) throw new IllegalArgumentException("capacity must be 1..256");
        this.capacity = capacity;
        memo = new float[capacity];
        tmp = new float[SLOTS][capacity];
        px = new float[capacity];
        pz = new float[capacity];
        dx = new float[capacity];
        dz = new float[capacity];
        tx = new float[capacity];
        tz = new float[capacity];
        weights = new float[capacity];
        groups = new int[capacity];
        next = new int[capacity];
        end = new int[capacity];
        int tableSize = Integer.highestOneBit(2 * capacity - 1) << 1;
        heads = new int[tableSize];
        keys = new long[tableSize];
    }

    public void begin(float[] x, float[] z, int n, float terrainFrequency) {
        shared = null;
        rows.begin(x, z, n, terrainFrequency);
    }

    public void bind(float[] x, float[] z, int[] index, int n) {
        shared = null;
        rows.bind(x, z, index, n);
    }

    // TerrainProvider.combine uses the very same selector for all three modules.
    public void recipe(Noise height, Noise erosion, Noise weirdness) {
        ready = false;
        shared = height instanceof Max m && m.input1() instanceof Blend h
                && erosion instanceof Blend e && weirdness instanceof Threshold w
                && h.alpha() == e.alpha() && h.alpha() == w.input() && h.alpha() instanceof Warp
                ? h.alpha() : null;
    }

    public void compact(int from, int to) {
        if (ready) memo[to] = memo[from];
    }

    private void selector(Noise node, float[] x, float[] z, int seed, int n, float[] out, int s) {
        // A nested branch may have different coordinates or a shifted seed.
        if (node != shared || s != 0 || seed != 0) {
            visit(node, x, z, seed, n, out, s);
        } else if (ready) {
            System.arraycopy(memo, 0, out, 0, n);
        } else {
            visit(node, x, z, seed, n, out, s);
            System.arraycopy(out, 0, memo, 0, n);
            ready = true;
        }
    }

    private static Perlin2 mapped24(Noise node) {
        return node instanceof Map m && m.alpha() instanceof Perlin2 p
                && m.from() instanceof Constant a && a.value() == -0.5F
                && m.to() instanceof Constant b && b.value() == 0.5F ? p : null;
    }

    private static boolean paired(Perlin2 a, Perlin2 b) {
        return a != null && b != null && a.frequency() == b.frequency() && a.lacunarity() == b.lacunarity()
                && a.gain() == b.gain() && a.octaves() == b.octaves() && a.interpolation() == b.interpolation()
                && a.min() == b.min() && a.max() == b.max();
    }

    public void continent(Noise mx, Noise mz, Noise strength, float[] x, float[] z, int n,
                          float[] a, float[] b, float[] c) {
        Perlin2 u = mapped24(mx), v = mapped24(mz);
        if (paired(u, v)) {
            octaves(x, z, n, a, u.seed(), u.frequency(), u.octaves(), u.lacunarity(), u.gain(),
                    u.interpolation(), u.min(), u.max(), true, null, false, b, v.seed());
            for (int i = 0; i < n; i++) {
                a[i] = -0.5F + a[i];
                b[i] = -0.5F + b[i];
            }
        } else {
            eval(mx, x, z, 0, n, a);
            eval(mz, x, z, 0, n, b);
        }
        eval(strength, x, z, 0, n, c);
    }

    public void eval(Noise node, float[] x, float[] z, int seed, int n, float[] out) {
        if (n < 0 || n > capacity || n > x.length || n > z.length || n > out.length)
            throw new IllegalArgumentException("invalid batch length");
        if (n == 0) return;
        if (out == x || out == z) {
            visit(node, x, z, seed, n, tmp[0], 1);
            System.arraycopy(tmp[0], 0, out, 0, n);
        } else {
            visit(node, x, z, seed, n, out, 0);
        }
    }

    // tmp[0..s) is live in callers. Each child receives its first free slot.
    private void visit(Noise node, float[] x, float[] z, int seed, int n, float[] out, int s) {
        if (s > SLOTS - 6) {
            scalar(node, x, z, seed, n, out);
        } else if (node instanceof Perlin p) {
            octaves(x, z, n, out, p.seed(), p.frequency(), p.octaves(), p.lacunarity(), p.gain(),
                    p.interpolation(), p.min(), p.max(), false, null, false, null, 0);
        } else if (node instanceof Perlin2 p) {
            octaves(x, z, n, out, p.seed(), p.frequency(), p.octaves(), p.lacunarity(), p.gain(),
                    p.interpolation(), p.min(), p.max(), true, null, false, null, 0);
        } else if (node instanceof PerlinRidge p) {
            octaves(x, z, n, out, seed, p.frequency(), p.octaves(), p.lacunarity(), p.gain(),
                    p.interpolation(), p.min(), p.max(), false, p.spectralWeights(), false, null, 0);
        } else if (node instanceof Billow p) {
            octaves(x, z, n, out, seed, p.frequency(), p.octaves(), p.lacunarity(), p.gain(),
                    p.interpolation(), p.min(), p.max(), false, p.spectralWeights(), true, null, 0);
        } else if (node instanceof Warp w) {
            float[] wx = tmp[s], wz = tmp[s + 1];
            domain(w.domain(), x, z, seed, n, wx, wz, s + 2, true);
            visit(w.input(), wx, wz, seed, n, out, s + 2);
        } else if (node instanceof Constant c) {
            Arrays.fill(out, 0, n, c.value());
        } else if (node instanceof ShiftSeed p) {
            visit(p.input(), x, z, seed + p.shift(), n, out, s);
        } else if (node instanceof Cache2d c) {
            cached(c.cache().get(), x, z, seed, n, out, s);
        } else if (node instanceof Cache2d.Cached c) {
            cached(c, x, z, seed, n, out, s);
        } else if (node instanceof Noises.HolderHolder h) {
            visit(h.holder().value(), x, z, seed, n, out, s);
        } else if (node instanceof Multiply p) {
            visit(p.input1(), x, z, seed, n, out, s);
            if (p.input2() instanceof Constant c) {
                float factor = c.value();
                for (int i = 0; i < n; i++) out[i] = out[i] != 0.0F ? out[i] * factor : 0.0F;
            } else {
                float[] b = tmp[s];
                selected(p.input2(), x, z, seed, n, b, s + 1, out, 0.0F, NONZERO);
                for (int i = 0; i < n; i++) out[i] = out[i] != 0.0F ? out[i] * b[i] : 0.0F;
            }
        } else if (node instanceof Add p) {
            visit(p.input1(), x, z, seed, n, out, s);
            if (p.input2() instanceof Constant c) {
                for (int i = 0; i < n; i++) out[i] += c.value();
            } else {
                float[] b = tmp[s];
                visit(p.input2(), x, z, seed, n, b, s + 1);
                for (int i = 0; i < n; i++) out[i] += b[i];
            }
        } else if (node instanceof Blend p) {
            blend(p, x, z, seed, n, out, s);
        } else if (node instanceof Clamp p) {
            visit(p.input(), x, z, seed, n, out, s);
            if (p.min() instanceof Constant lo && p.max() instanceof Constant hi) {
                for (int i = 0; i < n; i++) out[i] = NoiseUtil.clamp(out[i], lo.value(), hi.value());
            } else {
                float[] lo = tmp[s], hi = tmp[s + 1];
                visit(p.min(), x, z, seed, n, lo, s + 1);
                visit(p.max(), x, z, seed, n, hi, s + 2);
                for (int i = 0; i < n; i++) out[i] = NoiseUtil.clamp(out[i], lo[i], hi[i]);
            }
        } else if (node instanceof Map p) {
            float min = p.alpha().minValue(), span = p.alpha().maxValue() - min;
            visit(p.alpha(), x, z, seed, n, out, s);
            if (p.from() instanceof Constant a && p.to() instanceof Constant b) {
                float offset = a.value(), scale = b.value() - offset;
                for (int i = 0; i < n; i++) out[i] = offset + (out[i] - min) / span * scale;
            } else {
                float[] a = tmp[s], b = tmp[s + 1];
                visit(p.from(), x, z, seed, n, a, s + 1);
                visit(p.to(), x, z, seed, n, b, s + 2);
                for (int i = 0; i < n; i++) out[i] = a[i] + (out[i] - min) / span * (b[i] - a[i]);
            }
        } else if (node instanceof Alpha p) {
            visit(p.input(), x, z, seed, n, out, s);
            if (p.alpha() instanceof Constant c) {
                float a = c.value();
                for (int i = 0; i < n; i++) out[i] = out[i] * a + (1.0F - a);
            } else {
                float[] a = tmp[s];
                visit(p.alpha(), x, z, seed, n, a, s + 1);
                for (int i = 0; i < n; i++) out[i] = out[i] * a[i] + (1.0F - a[i]);
            }
        } else {
            transform(node, x, z, seed, n, out, s);
        }
    }

    private void scalar(Noise node, float[] x, float[] z, int seed, int n, float[] out) {
        for (int i = 0; i < n; i++) out[i] = node.compute(x[i], z[i], seed);
    }

    private void cached(Cache2d.Cached c, float[] x, float[] z, int seed, int n, float[] out, int s) {
        if (c.getClass() != Cache2d.Cached.class) {
            scalar(c, x, z, seed, n, out);
            return;
        }
        // Keep the native initial (-0,+0) sentinel and last raw-position hit, even across calls.
        int hit = 0;
        while (hit < n && PosUtil.packf(x[hit], z[hit]) == c.lastPos) hit++;
        if (hit == n) {
            Arrays.fill(out, 0, n, c.value);
            return;
        }
        visit(c.noise, x, z, seed, n, out, s);
        if (hit != 0) Arrays.fill(out, 0, hit, c.value);
        c.lastPos = PosUtil.packf(x[n - 1], z[n - 1]);
        c.value = out[n - 1];
    }

    private void transform(Noise node, float[] x, float[] z, int seed, int n, float[] out, int s) {
        if (node instanceof Max p) {
            visit(p.input1(), x, z, seed, n, out, s);
            if (p.input2() instanceof Constant b) {
                for (int i = 0; i < n; i++) out[i] = Math.max(out[i], b.value());
            } else {
                visit(p.input2(), x, z, seed, n, tmp[s], s + 1);
                for (int i = 0; i < n; i++) out[i] = Math.max(out[i], tmp[s][i]);
            }
        } else if (node instanceof Min p) {
            visit(p.input1(), x, z, seed, n, out, s);
            visit(p.input2(), x, z, seed, n, tmp[s], s + 1);
            for (int i = 0; i < n; i++) out[i] = Math.min(out[i], tmp[s][i]);
        } else if (node instanceof Curve p) {
            visit(p.input(), x, z, seed, n, out, s);
            for (int i = 0; i < n; i++) out[i] = p.curveFunction().apply(out[i]);
        } else if (node instanceof Invert p) {
            float min = p.input().minValue(), max = p.input().maxValue();
            visit(p.input(), x, z, seed, n, out, s);
            for (int i = 0; i < n; i++) out[i] = max - NoiseUtil.clamp(out[i], min, max);
        } else if (node instanceof Abs p) {
            visit(p.input(), x, z, seed, n, out, s);
            for (int i = 0; i < n; i++) out[i] = Math.abs(out[i]);
        } else if (node instanceof Power p) {
            visit(p.input(), x, z, seed, n, out, s);
            for (int i = 0; i < n; i++) out[i] = NoiseUtil.pow(out[i], p.power());
        } else if (node instanceof PowerCurve p) {
            visit(p.input(), x, z, seed, n, out, s);
            float mid = p.mid();
            for (int i = 0; i < n; i++) {
                float u = out[i] >= mid ? mid + NoiseUtil.pow(out[i] - mid, p.power())
                        : mid - NoiseUtil.pow(mid - out[i], p.power());
                out[i] = NoiseUtil.map(u, p.min(), p.max(), p.max() - p.min());
            }
        } else if (node instanceof Boost p) {
            visit(p.input(), x, z, seed, n, out, s);
            for (int j = 0; j < p.iterations(); j++)
                for (int i = 0; i < n; i++) out[i] = NoiseUtil.pow(out[i], 1.0F - out[i]);
        } else if (node instanceof Frequency p) {
            float[] a = tmp[s], b = tmp[s + 1];
            visit(p.xFreq(), x, z, seed, n, a, s + 1);
            visit(p.zFreq(), x, z, seed, n, b, s + 2);
            for (int i = 0; i < n; i++) {
                a[i] = x[i] * a[i];
                b[i] = z[i] * b[i];
            }
            visit(p.input(), a, b, seed, n, out, s + 2);
        } else if (node instanceof Steps p && p.steps() instanceof Constant count
                && p.slopeMin() instanceof Constant lo && p.slopeMax() instanceof Constant hi) {
            visit(p.input(), x, z, seed, n, out, s);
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
            visit(p.input(), x, z, seed, n, out, s);
            for (int i = 0; i < n; i++) {
                float v = out[i];
                if (v > hi.value()) continue;
                float a = 1.0F - (v - lo.value()) / (hi.value() - lo.value());
                out[i] = NoiseUtil.pow(v, v < lo.value() ? 1.0F - amount.value() : 1.0F - amount.value() * a);
            }
        } else if (node instanceof Threshold p && p.threshold() instanceof Constant cut) {
            selector(p.input(), x, z, seed, n, out, s);
            float[] lo = tmp[s], hi = tmp[s + 1];
            selected(p.lower(), x, z, seed, n, lo, s + 1, out, cut.value(), NOT_ABOVE);
            selected(p.upper(), x, z, seed, n, hi, s + 2, out, cut.value(), ABOVE);
            for (int i = 0; i < n; i++) out[i] = out[i] > cut.value() ? hi[i] : lo[i];
        } else if (node instanceof AdvancedTerrace p && p.slope() instanceof Constant slope) {
            terrace(p, slope.value(), x, z, seed, n, out, s);
        } else {
            scalar(node, x, z, seed, n, out);
        }
    }

    private void terrace(AdvancedTerrace p, float slope, float[] x, float[] z, int seed, int n,
                         float[] out, int s) {
        visit(p.source(), x, z, seed, n, out, s);
        float[] mask = tmp[s], mod = tmp[s + 1];
        selected(p.mask(), x, z, seed, n, mask, s + 1, out, p.blendMin(), NOT_AT_MOST);
        for (int i = 0; i < n; i++) if (out[i] <= p.blendMin()) mask[i] = 0.0F;
        selected(p.modulation(), x, z, seed, n, mod, s + 2, mask, 0.0F, NONZERO);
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

    private void blend(Blend p, float[] x, float[] z, int seed, int n, float[] out, int s) {
        float min = p.alpha().minValue(), max = p.alpha().maxValue();
        float mid = min + (max - min) * p.mid();
        float low = Math.max(min, mid - p.range() / 2.0F);
        float high = Math.min(max, mid + p.range() / 2.0F);
        if (low > high) {
            scalar(p, x, z, seed, n, out);
            return;
        }
        selector(p.alpha(), x, z, seed, n, out, s);
        float[] lower = tmp[s], upper = tmp[s + 1];
        selected(p.lower(), x, z, seed, n, lower, s + 1, out, high, NOT_ABOVE);
        selected(p.upper(), x, z, seed, n, upper, s + 2, out, low, NOT_BELOW);
        for (int i = 0; i < n; i++) {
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

    // Compact only a partial branch. Scatter backwards so that a lane cannot clobber a later result.
    private void selected(Noise child, float[] x, float[] z, int seed, int n, float[] out, int s,
                          float[] control, float edge, int mode) {
        int k = 0;
        while (k < n && active(control[k], edge, mode)) k++;
        if (k == n) {
            visit(child, x, z, seed, n, out, s);
            return;
        }
        float[] a = tmp[s], b = tmp[s + 1];
        if (k > 0) {
            System.arraycopy(x, 0, a, 0, k);
            System.arraycopy(z, 0, b, 0, k);
        }
        for (int i = k + 1; i < n; i++) {
            if (!active(control[i], edge, mode)) continue;
            a[k] = x[i];
            b[k++] = z[i];
        }
        if (k == 0) return;
        visit(child, a, b, seed, k, out, s + 2);
        for (int i = n - 1; k > 0; i--) if (active(control[i], edge, mode)) out[i] = out[--k];
    }

    // absolute requests getX/getZ. CompoundWarp uses the first absolute position
    // to sample the second offset, then adds that offset to the ORIGINAL position.
    private void domain(Domain d, float[] x, float[] z, int seed, int n, float[] a, float[] b,
                        int s, boolean absolute) {
        Noise mx = CensusDomain.mappedX(d);
        Noise direction = CensusDomain.direction(d);
        if (s > SLOTS - 3) {
            scalarDomain(d, x, z, seed, n, a, b, absolute);
            return;
        }
        if (mx != null || direction != null) {
            Noise distance = CensusDomain.distance(d);
            if (mx != null) {
                Noise mz = CensusDomain.mappedZ(d);
                Perlin ax = axis(mx), az = axis(mz);
                if (ax != null && az != null && compatible(ax, az)) {
                    octaves(x, z, n, a, ax.seed(), ax.frequency(), ax.octaves(), ax.lacunarity(),
                            ax.gain(), ax.interpolation(), ax.min(), ax.max(), false, null, false, b, az.seed());
                    // Map has [0,1] input and [-0.5,0.5] output on both verified axes.
                    for (int i = 0; i < n; i++) {
                        a[i] = -0.5F + a[i];
                        b[i] = -0.5F + b[i];
                    }
                } else {
                    visit(mx, x, z, seed, n, a, s);
                    visit(mz, x, z, seed, n, b, s);
                }
            } else {
                visit(direction, x, z, seed, n, a, s);
                for (int i = 0; i < n; i++) {
                    float angle = a[i] * 6.2831855F;
                    a[i] = NoiseUtil.sin(angle);
                    b[i] = NoiseUtil.cos(angle);
                }
            }
            if (distance instanceof Constant c) {
                float k = c.value();
                if (absolute) {
                    for (int i = 0; i < n; i++) {
                        a[i] = x[i] + a[i] * k;
                        b[i] = z[i] + b[i] * k;
                    }
                    return;
                }
                for (int i = 0; i < n; i++) {
                    a[i] *= k;
                    b[i] *= k;
                }
            } else {
                float[] k = tmp[s];
                visit(distance, x, z, seed, n, k, s + 1);
                for (int i = 0; i < n; i++) {
                    a[i] *= k[i];
                    b[i] *= k[i];
                }
            }
        } else if (d instanceof AddWarp w) {
            float[] cx = tmp[s], cz = tmp[s + 1];
            domain(w.input1(), x, z, seed, n, a, b, s, false);
            domain(w.input2(), x, z, seed, n, cx, cz, s + 2, false);
            for (int i = 0; i < n; i++) {
                a[i] += cx[i];
                b[i] += cz[i];
            }
        } else if (d instanceof CompoundWarp w) {
            float[] cx = tmp[s], cz = tmp[s + 1];
            domain(w.input1(), x, z, seed, n, cx, cz, s + 2, true);
            domain(w.input2(), cx, cz, seed, n, a, b, s + 2, false);
        } else if (d instanceof DirectWarp) {
            Arrays.fill(a, 0, n, 0.0F);
            Arrays.fill(b, 0, n, 0.0F);
        } else {
            scalarDomain(d, x, z, seed, n, a, b, absolute);
            return;
        }
        if (absolute) {
            for (int i = 0; i < n; i++) {
                a[i] = x[i] + a[i];
                b[i] = z[i] + b[i];
            }
        }
    }

    private void scalarDomain(Domain d, float[] x, float[] z, int seed, int n, float[] a, float[] b,
                              boolean absolute) {
        for (int i = 0; i < n; i++) {
            a[i] = absolute ? d.getX(x[i], z[i], seed) : d.getOffsetX(x[i], z[i], seed);
            b[i] = absolute ? d.getZ(x[i], z[i], seed) : d.getOffsetZ(x[i], z[i], seed);
        }
    }

    private static Perlin axis(Noise noise) {
        return noise instanceof Map m && m.alpha() instanceof Perlin p
                && m.from() instanceof Constant lo && lo.value() == -0.5F
                && m.to() instanceof Constant hi && hi.value() == 0.5F ? p : null;
    }

    private static boolean compatible(Perlin a, Perlin b) {
        return a.octaves() == b.octaves() && a.interpolation() == b.interpolation()
                && Float.compare(a.frequency(), b.frequency()) == 0
                && Float.compare(a.lacunarity(), b.lacunarity()) == 0
                && Float.compare(a.gain(), b.gain()) == 0
                && Float.compare(a.min(), b.min()) == 0 && Float.compare(a.max(), b.max()) == 0;
    }

    // Matching mapped Perlin axes share geometry, never seed-dependent gradients.
    private void octaves(float[] x, float[] z, int n, float[] out, int seed, float frequency, int count,
                         float lacunarity, float gain, Interpolation curve, float min, float max,
                         boolean use24, float[] spectral, boolean billow, float[] pair, int pairSeed) {
        Arrays.fill(out, 0, n, 0.0F);
        if (pair != null) Arrays.fill(pair, 0, n, 0.0F);
        if (spectral != null) Arrays.fill(weights, 0, n, 1.0F);
        float amp = spectral == null ? gain : 2.0F;
        boolean grid = spectral == null && rows.matches(x, z, n, frequency);
        for (int octave = 0; octave < count; octave++) {
            int occupied;
            if (grid) {
                if (rows.prepare(octave, frequency, curve)) {
                    rows.add(n, seed + octave, use24, out, amp);
                    if (pair != null) rows.add(n, pairSeed + octave, use24, pair, amp);
                    frequency = lacunarity;
                    amp *= gain;
                    continue;
                }
                rows.expand(px, pz, n);
                occupied = prepare(px, pz, n, 1.0F, curve);
            } else {
                occupied = prepare(x, z, n, frequency, curve);
            }
            float coefficient = spectral == null ? amp : spectral[octave];
            for (int g = 0; g < occupied; g++) {
                int bucket = groups[g];
                int first = heads[bucket] - 1;
                heads[bucket] = 0;
                long cell = keys[bucket];
                int ix = (int) cell, iz = (int) (cell >>> 32);
                accumulate(first, ix, iz, seed + octave, use24, out, coefficient, spectral != null, amp);
                if (pair != null)
                    accumulate(first, ix, iz, pairSeed + octave, use24, pair, coefficient, false, amp);
            }
            // Each coordinate was rounded to float this octave. Multiplying a
            // precombined frequency by the original coordinate would lose that rounding.
            x = px;
            z = pz;
            frequency = lacunarity;
            amp *= gain;
        }
        float range = spectral == null ? max - min : Math.abs(max - min);
        for (int i = 0; i < n; i++) {
            float v = NoiseUtil.map(out[i], min, max, range);
            out[i] = billow ? 1.0F - v : v;
        }
        if (pair != null) {
            for (int i = 0; i < n; i++) pair[i] = NoiseUtil.map(pair[i], min, max, range);
        }
    }

    private int prepare(float[] x, float[] z, int n, float scale, Interpolation curve) {
        int occupied = 0, start = 0, gx = 0, gz = 0;
        for (int i = 0; i < n; i++) {
            float u = x[i] * scale, v = z[i] * scale;
            px[i] = u;
            pz[i] = v;
            int ix = NoiseUtil.floor(u), iz = NoiseUtil.floor(v);
            if (ix != gx || iz != gz) {
                if (i != 0) occupied = run(gx, gz, start, i, occupied);
                gx = ix;
                gz = iz;
                start = i;
            }
            float a = u - ix, b = v - iz;
            dx[i] = a;
            dz[i] = b;
            if (curve == Interpolation.CURVE3) {
                tx[i] = NoiseUtil.interpHermite(a);
                tz[i] = NoiseUtil.interpHermite(b);
            } else {
                tx[i] = curve.apply(a);
                tz[i] = curve.apply(b);
            }
        }
        return run(gx, gz, start, n, occupied);
    }

    private int run(int gx, int gz, int start, int limit, int occupied) {
        long key = NoiseUtil.seed(gx, gz);
        int mask = heads.length - 1;
        int bucket = (gx * NoiseUtil.X_PRIME ^ gz * NoiseUtil.Y_PRIME) & mask;
        while (heads[bucket] != 0 && keys[bucket] != key) bucket = (bucket + 1) & mask;
        if (heads[bucket] == 0) {
            groups[occupied++] = bucket;
            keys[bucket] = key;
        }
        next[start] = heads[bucket] - 1;
        end[start] = limit;
        heads[bucket] = start + 1;
        return occupied;
    }

    private static Vec2f gradient(boolean use24, int seed, int gx, int gz) {
        return use24 ? NoiseUtil.coord2D_24(seed, gx, gz) : NoiseUtil.coord2D(seed, gx, gz);
    }

    private void accumulate(int first, int gx, int gz, int seed, boolean use24, float[] out,
                            float coefficient, boolean ridge, float amp) {
        Vec2f g00 = gradient(use24, seed, gx, gz), g10 = gradient(use24, seed, gx + 1, gz);
        Vec2f g01 = gradient(use24, seed, gx, gz + 1), g11 = gradient(use24, seed, gx + 1, gz + 1);
        for (int start = first; start >= 0; start = next[start]) {
            int limit = end[start];
            for (int i = start; i < limit; i++) {
                float x0 = dx[i], z0 = dz[i], x1 = x0 - 1.0F, z1 = z0 - 1.0F;
                float low = NoiseUtil.lerp(x0 * g00.x() + z0 * g00.y(), x1 * g10.x() + z0 * g10.y(), tx[i]);
                float high = NoiseUtil.lerp(x0 * g01.x() + z1 * g01.y(), x1 * g11.x() + z1 * g11.y(), tx[i]);
                float signal = NoiseUtil.lerp(low, high, tz[i]);
                if (ridge) {
                    signal = 1.0F - Math.abs(signal);
                    signal *= signal;
                    signal *= weights[i];
                    weights[i] = NoiseUtil.clamp(signal * amp, 0.0F, 1.0F);
                }
                out[i] += signal * coefficient;
            }
        }
    }
}
