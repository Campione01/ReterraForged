package raccoonman.reterraforged.world.worldgen.cell.terrain;

import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

/**
 * A recipe has two scales. The heightmap divides the coordinates by global.
 * The landform may also multiply a period by baked. Neither includes a
 * regional variant's own proportions. These choices end at construction.
 */
// noise/module/SubOctaveEnhancer.java fd5cb426 and da4b47d8, cell/terrain/{provider/TerrainProvider,Populators}.java fc15ee3b86, MIT, FreeTerraForged Contributors.
public final class TerrainDetail {
    public static final TerrainDetail NONE = new TerrainDetail(1.0F, 1.0F, 0.0F);

    private final float global;
    private final float baked;
    private final float minimum;

    private TerrainDetail(float global, float baked, float minimum) {
        this.global = global;
        this.baked = baked;
        this.minimum = minimum;
    }

    public static TerrainDetail of(boolean enabled, float global, float baked) {
        if (!enabled) return NONE;
        float b = Math.max(0.01F, baked);
        return global <= 1.05F && global * b <= 1.05F ? NONE : new TerrainDetail(global, b, 0.0F);
    }

    // On steep slopes smaller added wavelengths roughen the entire face.
    // Keep every native octave, including when the local recipe already has fine grain.
    TerrainDetail mountain() {
        return this == NONE ? this : new TerrainDetail(global, baked, 48.0F);
    }

    /** Periods that the local slider did not multiply. */
    TerrainDetail fixed() {
        return baked == 1.0F ? this : new TerrainDetail(global, 1.0F, minimum);
    }

    int octaves(int period, int count, float ratio) {
        if (global * baked <= 1.05F || period <= 0 || ratio <= 1.05F || count >= 8) return count;
        float frequency = 1.0F / period;
        float finest = 1.0F / (frequency * (float) Math.pow(ratio, count - 1));
        return extend(count, Math.min(count + 4, 8), ratio, finest * global, Math.max(12.0F, finest / baked));
    }

    // The fancy mountain grid is 128 units at the first pass and shrinks by 3.1 / 0.8.
    int erosionPasses() {
        float ratio = 3.1F / 0.8F;
        float finest = 128.0F / ratio;
        return extend(2, 4, ratio, finest * global, Math.max(16.0F, finest));
    }

    private int extend(int count, int limit, float ratio, float wavelength, float target) {
        float next = Math.max(target * (float) Math.sqrt(ratio), minimum * ratio);
        while (count < limit && wavelength >= next) {
            count++;
            wavelength /= ratio;
        }
        return count;
    }

    public Noise perlin(int seed, int scale, int count) {
        return Noises.perlin(seed, scale, octaves(scale, count, 2.0F));
    }

    Noise perlin(int seed, int scale, int count, float ratio) {
        return Noises.perlin(seed, scale, octaves(scale, count, ratio), ratio);
    }

    public Noise perlinRidge(int seed, int scale, int count) {
        return Noises.perlinRidge(seed, scale, octaves(scale, count, 2.0F));
    }

    public Noise perlinRidge(int seed, int scale, int count, float ratio, float gain) {
        return Noises.perlinRidge(seed, scale, octaves(scale, count, ratio), ratio, gain);
    }

    Noise billow(int seed, int scale, int count) {
        return Noises.billow(seed, scale, octaves(scale, count, 2.0F));
    }

    public Noise billow(int seed, int scale, int count, float ratio, float gain) {
        return Noises.billow(seed, scale, octaves(scale, count, ratio), ratio, gain);
    }

    Noise cubic(int seed, int scale, int count) {
        return Noises.cubic(seed, scale, octaves(scale, count, 2.0F));
    }

    public Noise simplex(int seed, int scale, int count) {
        return Noises.simplex(seed, scale, octaves(scale, count, 2.0F));
    }

    public Noise warpPerlin(Noise height, int seed, int scale, int count, float strength) {
        return Noises.warpPerlin(height, seed, scale, octaves(scale, count, 2.0F), strength);
    }
}
