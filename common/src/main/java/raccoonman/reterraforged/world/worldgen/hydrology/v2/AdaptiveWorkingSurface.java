package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.Objects;

/** The live material correction over exact native terrain during one synchronous epoch read. */
public final class AdaptiveWorkingSurface {
    private static final int HELD = NodeFlags.LAKE | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED;

    private final ErosionState state;
    private final Round6Contracts.Topology topology;
    private final Lattice lattice;
    private final BitSet spills;
    private final double datum;

    public AdaptiveWorkingSurface(HydrologyInput input, ErosionState state, Round6Contracts.Topology topology) {
        this.state = Objects.requireNonNull(state);
        this.topology = Objects.requireNonNull(topology);
        this.lattice = state.lattice;
        this.datum = state.adaptiveDatumScale;
        if (input.originX != state.epochOriginX || input.originZ != state.epochOriginZ || input.spacing != lattice.spacing
            || input.width != lattice.width || input.height != lattice.height || topology.nodeCount() != lattice.size) {
            throw new IllegalArgumentException("working surface does not match the live material lattice");
        }
        spills = new BitSet(lattice.size);
        for (int lake = 0; lake < state.lakeCount; lake++) {
            int outlet = state.lakeOutlet[lake];
            if (outlet >= 0) spills.set(outlet);
        }
    }

    /** Ground uses the exact raw block and only the material corrections admitted on the four controls. */
    public double ground(int x, int z, double raw) {
        var xAxis = xAxis(x);
        var zAxis = zAxis(z);
        if (!Double.isFinite(raw) || xAxis == null || zAxis == null) return Double.NaN;
        int a = zAxis.low * lattice.width + xAxis.low;
        int b = zAxis.low * lattice.width + xAxis.high;
        int c = zAxis.high * lattice.width + xAxis.low;
        int d = zAxis.high * lattice.width + xAxis.high;
        return corrected((float) raw, xAxis.fraction, zAxis.fraction, delta(a), delta(b), delta(c), delta(d));
    }

    public AdaptiveDrainage.Sample sample(int x, int z, float raw, double runoff) {
        var xAxis = xAxis(x);
        var zAxis = zAxis(z);
        if (xAxis == null || zAxis == null || !Float.isFinite(raw)) return null;
        return new AdaptiveDrainage.Sample(elevation(xAxis, zAxis, raw), runoff);
    }

    /** Pure during this synchronous epoch. Runoff is the unchanged input to sample. */
    public float elevation(int x, int z, float raw) {
        var bx = xAxis(x);
        var bz = zAxis(z);
        return bx == null || bz == null || !Float.isFinite(raw) ? Float.NaN : elevation(bx, bz, raw);
    }

    private float elevation(Axis xAxis, Axis zAxis, float raw) {
        int a = zAxis.low * lattice.width + xAxis.low;
        int b = zAxis.low * lattice.width + xAxis.high;
        int c = zAxis.high * lattice.width + xAxis.low;
        int d = zAxis.high * lattice.width + xAxis.high;
        double h = corrected(raw, xAxis.fraction, zAxis.fraction, delta(a), delta(b), delta(c), delta(d));
        return withLake(h, a, b, c, d, xAxis.fraction, zAxis.fraction);
    }

    private double corrected(float raw, double x, double z, double da, double db, double dc, double dd) {
        return baselineElevation(raw) + blend(blend(da, db, x), blend(dc, dd, x), z);
    }

    private float withLake(double h, int a, int b, int c, int d, double x, double z) {
        int id = lake(a, b, c, d, x, z);
        if (id >= 0 && h < state.lakeLevel[id]) h = state.lakeLevel[id];
        return (float) h;
    }

    /** Projects a staged native row in place. NaNs mark excluded columns. Returns the first failing array index or -1. */
    public int projectRow(int x0, int z, float[] raw, int from, int to) {
        Axis bz = zAxis(z);
        int low = -1, high = -1, a = 0, b = 0, c = 0, d = 0;
        double da = 0, db = 0, dc = 0, dd = 0;
        boolean wet = false;
        for (int i = from; i < to; i++) {
            if (Float.isNaN(raw[i])) continue;
            Axis bx = xAxis(x0 + (i - from));
            if (bx == null || bz == null || !Float.isFinite(raw[i])) return i;
            if (bx.low != low || bx.high != high) {
                low = bx.low;
                high = bx.high;
                a = bz.low * lattice.width + low;
                b = bz.low * lattice.width + high;
                c = bz.high * lattice.width + low;
                d = bz.high * lattice.width + high;
                da = delta(a);
                db = delta(b);
                dc = delta(c);
                dd = delta(d);
                wet = state.lakeId.get(a) >= 0 || state.lakeId.get(b) >= 0 || state.lakeId.get(c) >= 0 || state.lakeId.get(d) >= 0;
            }
            double h = corrected(raw[i], bx.fraction, bz.fraction, da, db, dc, dd);
            float elevation = wet ? withLake(h, a, b, c, d, bx.fraction, bz.fraction) : (float) h;
            if (!Float.isFinite(elevation)) return i;
            raw[i] = elevation;
        }
        return -1;
    }

    /** The monotone datum transform also applies between native lattice controls. */
    public float baselineElevation(float raw) { return ErosionSolver.baseAt(raw, state.seaLevel, datum); }

    /**
     * A finite result certifies every owned height for raw in [-rawLimit,rawLimit]. Its value is an
     * upper bound on the variation a raw radial rise must overcome, expressed in raw elevation units.
     * Infinity certifies finite samples but no radial ordering. NaN certifies neither.
     */
    public double requiredRawRise(AdaptiveDrainage.Bounds box, float rawLimit) {
        var left = xAxis(box.x0());
        var right = xAxis(box.x1() - 1);
        var top = zAxis(box.z0());
        var bottom = zAxis(box.z1() - 1);
        if (left == null || right == null || top == null || bottom == null || !(datum > 0)
                || !Double.isFinite(datum) || !Float.isFinite(rawLimit) || rawLimit < 0) return Double.NaN;
        double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        int firstLake = state.lakeId.get(top.low * lattice.width + left.low);
        boolean onePlane = true;
        double shoreHi = Double.NEGATIVE_INFINITY;
        for (int row = top.low; row <= bottom.high; row++) {
            for (int col = left.low; col <= right.high; col++) {
                int node = row * lattice.width + col;
                double d = delta(node);
                if (!Double.isFinite(d)) return Double.NaN;
                lo = Math.min(lo, d);
                hi = Math.max(hi, d);
                int id = state.lakeId.get(node);
                onePlane &= id == firstLake;
                if (id >= 0) {
                    if (id >= state.lakeCount || !Float.isFinite((float) state.lakeLevel[id])) return Double.NaN;
                    shoreHi = Math.max(shoreHi, state.groundAt(node) - state.lakeLevel[id]);
                }
            }
        }
        // Nonnegative coefficients make the actual rounded blend monotone in each argument.
        // Evaluate the extremal inputs at every actual x fraction, then every actual z fraction.
        double west = lo, east = hi, shore = shoreHi;
        for (int x = box.x0(); x < box.x1(); x++) {
            double f = xAxis(x).fraction;
            west = Math.min(west, blend(lo, lo, f));
            east = Math.max(east, blend(hi, hi, f));
            if (onePlane && firstLake >= 0) shore = Math.max(shore, blend(shoreHi, shoreHi, f));
        }
        lo = west;
        hi = east;
        shoreHi = shore;
        for (int z = box.z0(); z < box.z1(); z++) {
            double f = zAxis(z).fraction;
            lo = Math.min(lo, blend(west, west, f));
            hi = Math.max(hi, blend(east, east, f));
            if (onePlane && firstLake >= 0) shoreHi = Math.max(shoreHi, blend(shore, shore, f));
        }
        if (!Float.isFinite((float) (baselineElevation(-rawLimit) + lo))
                || !Float.isFinite((float) (baselineElevation(rawLimit) + hi))) return Double.NaN;
        // A uniformly submerged, strictly wet control rectangle applies one common lake clamp.
        if (!onePlane || firstLake >= 0 && !(shoreHi < 0.0)) return Double.POSITIVE_INFINITY;
        double width = Math.nextUp(hi - lo);
        if (datum == 1.0) return width;
        // Outward bounds for raw-sea, its scaled product, the translation back and the binary32 cast.
        // Each ulp bounds the absolute rounding error at every smaller magnitude (including subnormals).
        double difference = Math.nextUp(rawLimit + Math.abs(state.seaLevel));
        double scaled = Math.nextUp(difference * datum);
        double translated = Math.nextUp(scaled + Math.abs(state.seaLevel));
        double error = Math.nextUp(Math.ulp(difference) * datum);
        error = Math.nextUp(error + Math.ulp(scaled));
        error = Math.nextUp(error + Math.ulp(translated));
        error = Math.nextUp(error + Math.ulp((float) translated));
        return Math.nextUp(Math.nextUp(width + 2 * error) / datum);
    }

    /** A registered fixed pin is a native material control, even when uplift moves its gate. */
    public float terminalElevation(int x, int z, Round6Contracts.Terminal terminal) {
        var bx = xAxis(x);
        var bz = zAxis(z);
        if (bx == null || bz == null || bx.low != bx.high || bz.low != bz.high) {
            throw new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.UNCERTIFIED_TERMINAL,
                "fixed adaptive outlet is not a material control at (" + x + ", " + z + ")");
        }
        int node = bz.low * lattice.width + bx.low;
        if (topology.terminal(node) != terminal) {
            throw new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.UNCERTIFIED_TERMINAL,
                "fixed adaptive outlet changed terminal class at (" + x + ", " + z + ")");
        }
        return topology.spill(node);
    }

    /** True when a support is touched by a material delta or a live registered water plane. */
    public boolean changes(AdaptiveDrainage.Bounds bounds) {
        var left = xAxis(bounds.x0());
        var right = xAxis(bounds.x1() - 1);
        var top = zAxis(bounds.z0());
        var bottom = zAxis(bounds.z1() - 1);
        if (left == null || right == null || top == null || bottom == null) return true;
        for (int row = top.low; row <= bottom.high; row++) {
            for (int col = left.low; col <= right.high; col++) {
                int i = row * lattice.width + col;
                if (state.lakeId.get(i) >= 0 || delta(i) != 0.0) return true;
            }
        }
        return false;
    }

    /** All contributing material controls must lead to the same registered receiver and allow a dry corridor. */
    public long corridorBasin(int x, int z) {
        var bx = xAxis(x);
        var bz = zAxis(z);
        if (bx == null || bz == null) return Round6Contracts.NO_KEY;
        long basin = Round6Contracts.NO_KEY;
        for (int row = bz.low; row <= bz.high; row++) {
            for (int col = bx.low; col <= bx.high; col++) {
                int node = row * lattice.width + col;
                if (!state.active(node) || spills.get(node) || (state.flags[node] & HELD) != 0
                    || state.floorRecord != null && state.floorRecord.step(node) != 0) return Round6Contracts.NO_KEY;
                long next = topology.basinKey(node);
                if (next < 0 || basin >= 0 && basin != next) return Round6Contracts.NO_KEY;
                basin = next;
            }
        }
        return basin;
    }

    private double delta(int node) {
        return state.active(node) ? (double) state.groundAt(node) - state.z0[node] : 0.0;
    }

    private int lake(int a, int b, int c, int d, double x, double z) {
        int id = -1;
        double best = 0.0;
        if (state.lakeId.get(a) >= 0) {
            best = (1.0 - x) * (1.0 - z);
            if (best > 0.0) id = state.lakeId.get(a);
        }
        double weight = x * (1.0 - z);
        if (state.lakeId.get(b) >= 0 && weight > best) {
            best = weight;
            id = state.lakeId.get(b);
        }
        weight = (1.0 - x) * z;
        if (state.lakeId.get(c) >= 0 && weight > best) {
            best = weight;
            id = state.lakeId.get(c);
        }
        if (state.lakeId.get(d) >= 0 && x * z > best) id = state.lakeId.get(d);
        if (id < 0) return -1;
        double level = state.lakeLevel[id];
        double sign = blend(blend(shoreSign(a, id, level), shoreSign(b, id, level), x),
            blend(shoreSign(c, id, level), shoreSign(d, id, level), x), z);
        return sign < 0.0 ? id : -1;
    }

    private double shoreSign(int node, int id, double level) {
        double difference = state.groundAt(node) - level;
        return state.lakeId.get(node) == id ? difference : Math.max(0.0, difference);
    }

    private Axis xAxis(int x) { return axis(x, state.epochOriginX, lattice.spacing, lattice.width); }
    private Axis zAxis(int z) { return axis(z, state.epochOriginZ, lattice.spacing, lattice.height); }

    private record Axis(int low, int high, double fraction) {}

    private static Axis axis(int coordinate, double origin, double spacing, int count) {
        double normalized = (coordinate - origin) / spacing;
        if (normalized < 0.0 || normalized > count - 1) return null;
        int low = (int) normalized;
        double fraction = normalized - low;
        return new Axis(low, fraction == 0.0 ? low : low + 1, fraction);
    }

    private static double blend(double first, double second, double fraction) {
        return first * (1.0 - fraction) + second * fraction;
    }
}
