package raccoonman.reterraforged.world.worldgen.cell.terrain;

import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

/** On broad ranges the foot follows spurs and valleys in the relief of the chain. */
public final class MountainFoot {
    private static final float LOW = 0.3F, HIGH = 0.8F;
    private static final float PEAK = 0.125F;
    static final float END = 0.2F;
    private static final float TURN = 1.0F / 32;
    private static final float MAX_LOSS = 1.0F / 64;

    private final int seed;
    private final float frequency, breadth;
    private final Domain warp;
    private final Noise detail;

    public static Blender chain(int seed, int warpSeed, int scale, float horizontal, boolean ease,
                                CellPopulator ground, CellPopulator mountains) {
        Noise sites = Noises.worleyEdge(seed, scale, EdgeFunction.DISTANCE_2_ADD, DistanceFunction.EUCLIDEAN);
        Domain warp = Domains.domainPerlin(warpSeed, 333, 2, 250.0F);
        Noise shape = Noises.curve(Noises.warp(sites, warp), Interpolation.CURVE3);
        Noise control = Noises.map(Noises.clamp(shape, 0.0F, 0.9F), 0.0F, 1.0F);
        // The ordinary 2,250-block chain only needs easing. At 5,000 the same arc
        // can run for a kilometre across two nearly flat recipes.
        float breadth = NoiseUtil.clamp((scale * horizontal - 2250) / 2750, 0, 1);
        MountainFoot foot = ease && breadth > 0 ? new MountainFoot(seed, scale, breadth, warp) : null;
        return new Blender(control, ground, mountains, LOW, HIGH, 0.575F, ease, foot);
    }

    private MountainFoot(int seed, int scale, float breadth, Domain warp) {
        this.seed = seed;
        this.frequency = 1.0F / scale;
        this.breadth = breadth;
        this.warp = warp;
        this.detail = Noises.simplex(seed, 80, 3, 2.8F, 0.46F);
    }

    public Domain warp() { return warp; }

    /** Same nine sites as DISTANCE_2_ADD. Keep the runner-up to the second site
     * in the same walk. Only height uses the rounded turn, never branch choice. */
    public long sample(float x, float z) {
        x *= frequency;
        z *= frequency;
        int ix = NoiseUtil.floor(x), iz = NoiseUtil.floor(z);
        float a = Float.MAX_VALUE, b = Float.MAX_VALUE, c = Float.MAX_VALUE;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            int u = ix + dx, v = iz + dz;
            var site = NoiseUtil.cell(seed, u, v);
            float du = u + site.x() - x, dv = v + site.y() - z;
            float d = du * du + dv * dv;
            if (d < a) {
                c = b;
                b = a;
                a = d;
            } else if (d < b) {
                c = b;
                b = d;
            } else if (d < c) c = d;
        }
        float s = selector(b + a);
        float loss = 0;
        float gap = TURN - (c - b);
        if (s > LOW && s < LOW + END * (HIGH - LOW) && gap > 0) {
            // Round the minimum of a+b, a+c and b+c. At b=c each side has
            // half the slope. When all three compete the third pair joins too.
            float third = Math.max(0, gap - 2 * (b - a));
            float cut = (gap * gap + third * third / 3) / (4 * TURN);
            loss = Math.min(MAX_LOSS, Math.max(0, (s - selector(b + a - cut)) / (HIGH - LOW)));
        }
        return (long) Float.floatToRawIntBits(s) << 32 | (Float.floatToRawIntBits(loss) & 0xffffffffL);
    }

    public static float control(long pair) { return Float.intBitsToFloat((int) (pair >>> 32)); }
    public static float turn(long pair) { return Float.intBitsToFloat((int) pair); }

    private static float selector(float sum) {
        var edge = EdgeFunction.DISTANCE_2_ADD;
        float d = NoiseUtil.map(sum - 1, edge.min(), edge.max(), edge.range());
        return NoiseUtil.map(NoiseUtil.interpHermite(d), 0, 0.9F, 0.9F);
    }

    private static float tail(float t) {
        return t <= PEAK ? 1 : NoiseUtil.interpHermite((END - t) / (END - PEAK));
    }

    // The largest setback has slope at most .06 * 1.5 / .125 = .72 on
    // the way in and falls on the way out. Even the latest profile rises.
    private static float setback(float r) {
        return 0.06F * (r < PEAK ? NoiseUtil.interpHermite(r / PEAK) : tail(r));
    }

    static float minimum(float t) {
        float r = Math.max(0, t - MAX_LOSS);
        return r - setback(r);
    }

    float advance(float t, float turn, float mountain, float x, float z) {
        if (t <= 0 || t >= END) return t;
        float r = Math.max(0, t - turn * breadth * tail(t));
        float m = NoiseUtil.clamp((mountain - 0.5F) / 3.5F, 0, 1);
        float delay = 0.55F - 0.43F * m + 0.52F * (detail.compute(x, z, 0) - 0.5F);
        // A taller spur always comes earlier. Leave the slope of the lower
        // recipe intact where the mountain barely contributes to the height.
        return r - breadth * Math.max(0, delay) * setback(r);
    }
}
