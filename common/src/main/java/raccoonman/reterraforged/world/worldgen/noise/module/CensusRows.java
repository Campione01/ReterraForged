package raccoonman.reterraforged.world.worldgen.noise.module;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil.Vec2f;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

/** One 16x16 domain, including sparse subsets. Coordinates are floats throughout. */
final class CensusRows {
    private final int[] original = new int[256], lane = new int[256];
    private final float[] rawX = new float[16], rawZ = new float[16];
    private final float[] scaledX = new float[16], scaledZ = new float[16];
    private final float[] u = new float[16], v = new float[16];
    private final float[] fx = new float[16], fz = new float[16], wx = new float[16], wz = new float[16];
    private final float[] sa = new float[16], sb = new float[16], sc = new float[16], sd = new float[16];
    private float[] inputX, inputZ, startX, startZ;
    private boolean valid, dense, ordered;
    private int gx, gz;

    void begin(float[] x, float[] z, int n, float terrainFrequency) {
        valid = false;
        if (n <= 32) return;
        float left = x[0], top = z[0];
        for (int i = 1; i < n; i++) {
            left = Math.min(left, x[i]);
            top = Math.min(top, z[i]);
        }
        for (int i = 0; i < 16; i++) {
            rawX[i] = left + i;
            rawZ[i] = top + i;
            scaledX[i] = rawX[i] * terrainFrequency;
            scaledZ[i] = rawZ[i] * terrainFrequency;
        }
        // Clipped and sparse tiles can start anywhere. Use the ordinary grouped evaluator
        // unless the reconstructed axes exactly match every input, including signed zero.
        ordered = n == 256;
        for (int i = 0; i < n; i++) {
            int xx = (int) (x[i] - left), zz = (int) (z[i] - top);
            if (((xx | zz) >>> 4) != 0 || Float.floatToRawIntBits(rawX[xx]) != Float.floatToRawIntBits(x[i])
                    || Float.floatToRawIntBits(rawZ[zz]) != Float.floatToRawIntBits(z[i])) return;
            original[i] = lane[i] = xx + (zz << 4);
            ordered &= lane[i] == i;
        }
        valid = true;
        dense = ordered;
        inputX = x;
        inputZ = z;
        startX = rawX;
        startZ = rawZ;
    }

    void bind(float[] x, float[] z, int[] index, int n) {
        if (!valid) return;
        inputX = x;
        inputZ = z;
        startX = scaledX;
        startZ = scaledZ;
        dense = ordered && n == 256;
        for (int i = 0; i < n; i++) {
            lane[i] = original[index[i]];
            dense &= lane[i] == i;
        }
    }

    boolean matches(float[] x, float[] z, int n, float frequency) {
        return valid && inputX == x && inputZ == z && n > 32 && frequency > 0 && frequency <= 0.0625F;
    }

    // Each octave takes the previous rounded coordinates, including after a grid crossing.
    boolean prepare(int octave, float scale, Interpolation curve) {
        float[] x = octave == 0 ? startX : u, z = octave == 0 ? startZ : v;
        for (int i = 0; i < 16; i++) {
            u[i] = x[i] * scale;
            v[i] = z[i] * scale;
        }
        gx = NoiseUtil.floor(u[0]);
        gz = NoiseUtil.floor(v[0]);
        if (gx != NoiseUtil.floor(u[15]) || gz != NoiseUtil.floor(v[15])) return false;
        for (int i = 0; i < 16; i++) {
            fx[i] = u[i] - gx;
            fz[i] = v[i] - gz;
            wx[i] = curve.apply(fx[i]);
            wz[i] = curve.apply(fz[i]);
        }
        return true;
    }

    void expand(float[] x, float[] z, int n) {
        for (int i = 0; i < n; i++) {
            int h = lane[i];
            x[i] = u[h & 15];
            z[i] = v[h >>> 4];
        }
    }

    private static Vec2f gradient(boolean use24, int seed, int x, int z) {
        return use24 ? NoiseUtil.coord2D_24(seed, x, z) : NoiseUtil.coord2D(seed, x, z);
    }

    void add(int n, int seed, boolean use24, float[] out, float amp) {
        Vec2f a = gradient(use24, seed, gx, gz), b = gradient(use24, seed, gx + 1, gz);
        Vec2f c = gradient(use24, seed, gx, gz + 1), d = gradient(use24, seed, gx + 1, gz + 1);
        // Only factor independent products. Distributing lerp over the dot product changes rounding.
        for (int j = 0; j < 16; j++) {
            float x = fx[j], y = x - 1.0F;
            sa[j] = x * a.x();
            sb[j] = y * b.x();
            sc[j] = x * c.x();
            sd[j] = y * d.x();
        }
        if (dense) {
            for (int r = 0; r < 16; r++) {
                float z = fz[r], t = z - 1.0F;
                float az = z * a.y(), bz = z * b.y(), cz = t * c.y(), dz = t * d.y(), w = wz[r];
                for (int j = 0; j < 16; j++) {
                    float lo = NoiseUtil.lerp(sa[j] + az, sb[j] + bz, wx[j]);
                    float hi = NoiseUtil.lerp(sc[j] + cz, sd[j] + dz, wx[j]);
                    out[(r << 4) + j] += NoiseUtil.lerp(lo, hi, w) * amp;
                }
            }
        } else {
            for (int i = 0; i < n; i++) {
                int h = lane[i], r = h >>> 4, j = h & 15;
                float z = fz[r], t = z - 1.0F;
                float lo = NoiseUtil.lerp(sa[j] + z * a.y(), sb[j] + z * b.y(), wx[j]);
                float hi = NoiseUtil.lerp(sc[j] + t * c.y(), sd[j] + t * d.y(), wx[j]);
                out[i] += NoiseUtil.lerp(lo, hi, wz[r]) * amp;
            }
        }
    }
}
