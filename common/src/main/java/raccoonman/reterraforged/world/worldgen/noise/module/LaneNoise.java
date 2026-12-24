package raccoonman.reterraforged.world.worldgen.noise.module;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil.Vec2f;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

/**
 * The noises without inputs, evaluated octave by octave over all lanes of a batch. Most batches lie in a single cell of an
 * octave, which is known from the range of their coordinates: multiplying by a positive factor and NoiseUtil.floor both keep
 * the order of floats. Every method returns false, without a result, for inputs that only the point sampler covers.
 */
final class LaneNoise {
    /** Below this many lanes the point sampler is as fast. */
    static final int FEW = 12;
    /** The most corners prepared for one octave. */
    private static final int CORNERS = 512;
    private static final float SKEW = 0.36602542F, UNSKEW = 0.21132487F;

    final LaneCells groups;
    final float[] sums;
    private final float[] px, pz, dx, dz, tx, tz, noise, weight, spare;
    private final int[] column, row, cell;
    private final float[] gradientX = new float[CORNERS], gradientZ = new float[CORNERS];
    private final float[] cubic = new float[16];
    private float lowX, highX, lowZ, highZ;
    private int west, north, columns, rows;
    /** Octaves, per seed, whose lanes all lay in one cell. */
    long singleCells;

    LaneNoise(int capacity) {
        groups = new LaneCells(capacity);
        sums = new float[capacity];
        px = new float[capacity];
        pz = new float[capacity];
        dx = new float[capacity];
        dz = new float[capacity];
        tx = new float[capacity];
        tz = new float[capacity];
        noise = new float[capacity];
        weight = new float[capacity];
        spare = new float[capacity];
        column = new int[capacity];
        row = new int[capacity];
        cell = new int[capacity];
    }

    private boolean covers(Lanes at, float frequency, int octaves, float lacunarity) {
        if (at.n < FEW || !(frequency > 0.0F && lacunarity > 0.0F)) return false;
        float reach = at.reach() * frequency, most = reach;
        for (int i = 1; i < octaves; i++) {
            reach *= lacunarity;
            most = Math.max(most, reach);
        }
        return most < LaneCells.REACH;
    }

    /** The batch divides by the range. The point samplers answer 1 where an infinite range would divide infinities. */
    private static boolean divides(float min, float max) {
        return max > min && max - min < Float.POSITIVE_INFINITY;
    }

    private void place(Lanes at, float frequency) {
        LaneMath.scale(at.x, at.n, frequency, px);
        LaneMath.scale(at.z, at.n, frequency, pz);
        lowX = at.lowX() * frequency;
        highX = at.highX() * frequency;
        lowZ = at.lowZ() * frequency;
        highZ = at.highZ() * frequency;
    }

    // A coordinate is rounded to float in every octave. One combined factor would lose that.
    private void refine(int n, float lacunarity) {
        LaneMath.scale(px, n, lacunarity, px);
        LaneMath.scale(pz, n, lacunarity, pz);
        lowX *= lacunarity;
        highX *= lacunarity;
        lowZ *= lacunarity;
        highZ *= lacunarity;
    }

    private void range(float lowX, float highX, float lowZ, float highZ) {
        west = NoiseUtil.floor(lowX);
        north = NoiseUtil.floor(lowZ);
        columns = NoiseUtil.floor(highX) - west + 1;
        rows = NoiseUtil.floor(highZ) - north + 1;
    }

    private boolean isSingle() {
        return columns == 1 && rows == 1;
    }

    /** Whether the corners of all cells in range fit the table. It pays only for a few corners per lane. */
    private boolean isCompact(int n) {
        return (columns + 1L) * (rows + 1L) <= Math.min(CORNERS, 2 * n);
    }

    private static Vec2f gradient(boolean use24, int seed, int x, int z) {
        return use24 ? NoiseUtil.coord2D_24(seed, x, z) : NoiseUtil.coord2D(seed, x, z);
    }

    private void corners(boolean use24, int seed) {
        for (int z = 0, i = 0; z <= rows; z++) {
            for (int x = 0; x <= columns; x++, i++) {
                Vec2f g = gradient(use24, seed, west + x, north + z);
                gradientX[i] = g.x();
                gradientZ[i] = g.y();
            }
        }
    }

    /** Perlin and Perlin2. A second seed at the same coordinates shares everything but the gradients. */
    boolean octaves(Lanes at, float frequency, int octaves, float lacunarity, float gain, Interpolation curve, float min,
                    float max, boolean use24, int seed, float[] out, int pairSeed, float[] pair) {
        int n = at.n;
        if (!covers(at, frequency, octaves, lacunarity) || !divides(min, max)) return false;
        Arrays.fill(out, 0, n, 0.0F);
        if (pair != null) Arrays.fill(pair, 0, n, 0.0F);
        float amp = gain;
        for (int octave = 0; octave < octaves; octave++) {
            if (octave == 0) place(at, frequency);
            else refine(n, lacunarity);
            boolean near = locate(n, curve);
            add(near, n, curve, use24, seed + octave, amp, out);
            if (pair != null) add(near, n, curve, use24, pairSeed + octave, amp, pair);
            amp *= gain;
        }
        LaneMath.normalize(out, n, min, max, max - min);
        if (pair != null) LaneMath.normalize(pair, n, min, max, max - min);
        return true;
    }

    /** PerlinRidge and, inverted, Billow. */
    boolean ridges(Lanes at, float frequency, int octaves, float lacunarity, float gain, Interpolation curve, float min,
                   float max, float[] spectral, int seed, float[] out) {
        int n = at.n;
        if (!covers(at, frequency, octaves, lacunarity) || !divides(min, max) || !(gain >= 0.0F)) return false;
        Arrays.fill(out, 0, n, 0.0F);
        Arrays.fill(weight, 0, n, 1.0F);
        float amp = 2.0F;
        for (int octave = 0; octave < octaves; octave++) {
            if (octave == 0) place(at, frequency);
            else refine(n, lacunarity);
            sample(locate(n, curve), n, curve, false, seed + octave);
            LaneMath.addRidge(noise, weight, n, amp, spectral[octave], out);
            amp *= gain;
        }
        LaneMath.normalize(out, n, min, max, max - min);
        return true;
    }

    /** Prepares the positions inside the cells and the weights. False when the cells are too many to prepare their corners. */
    private boolean locate(int n, Interpolation curve) {
        range(lowX, highX, lowZ, highZ);
        if (isSingle()) {
            LaneMath.minus(px, n, west, dx);
            LaneMath.minus(pz, n, north, dz);
        } else {
            if (!isCompact(n)) return false;
            LaneMath.cells(px, n, lowX, highX, west, column);
            LaneMath.cells(pz, n, lowZ, highZ, north, row);
            LaneMath.fractions(px, n, column, west, dx);
            LaneMath.fractions(pz, n, row, north, dz);
            LaneMath.index(column, row, n, columns + 1, cell);
        }
        LaneMath.weights(dx, n, curve, tx);
        LaneMath.weights(dz, n, curve, tz);
        return true;
    }

    private void add(boolean near, int n, Interpolation curve, boolean use24, int seed, float amp, float[] out) {
        sample(near, n, curve, use24, seed);
        LaneMath.addScaled(noise, n, amp, out);
    }

    private void sample(boolean near, int n, Interpolation curve, boolean use24, int seed) {
        if (!near) {
            for (int i = 0; i < n; i++) {
                noise[i] = use24 ? Perlin2.sample(px[i], pz[i], seed, curve) : Perlin.sample(px[i], pz[i], seed, curve);
            }
        } else if (isSingle()) {
            singleCells++;
            Vec2f a = gradient(use24, seed, west, north), b = gradient(use24, seed, west + 1, north);
            Vec2f c = gradient(use24, seed, west, north + 1), d = gradient(use24, seed, west + 1, north + 1);
            LaneMath.gradients(dx, dz, tx, tz, n, a.x(), a.y(), b.x(), b.y(), c.x(), c.y(), d.x(), d.y(), spare, noise);
        } else {
            corners(use24, seed);
            LaneMath.gradients(dx, dz, tx, tz, cell, n, gradientX, gradientZ, columns + 1, noise);
        }
    }

    /** Simplex and Simplex2, which differ in the scale of a sample. */
    boolean simplex(Lanes at, float frequency, int octaves, float lacunarity, float gain, float min, float max, float scale,
                    int seed, float[] out) {
        int n = at.n;
        if (!covers(at, frequency, octaves, lacunarity) || !divides(min, max)) return false;
        Arrays.fill(out, 0, n, 0.0F);
        float amp = 1.0F;
        for (int octave = 0; octave < octaves; octave++) {
            if (octave == 0) place(at, frequency);
            else refine(n, lacunarity);
            simplex(n, seed + octave, scale);
            LaneMath.addScaled(noise, n, amp, out);
            amp *= gain;
        }
        LaneMath.normalize(out, n, min, max, max - min);
        return true;
    }

    private void simplex(int n, int seed, float scale) {
        float low = (lowX + lowZ) * SKEW, high = (highX + highZ) * SKEW;
        range(lowX + low, highX + high, lowZ + low, highZ + high);
        if (isSingle()) {
            singleCells++;
            float t = (west + north) * UNSKEW;
            LaneMath.minus(px, n, west - t, dx);
            LaneMath.minus(pz, n, north - t, dz);
            Vec2f a = NoiseUtil.coord2D_24(seed, west, north), b = NoiseUtil.coord2D_24(seed, west + 1, north);
            Vec2f c = NoiseUtil.coord2D_24(seed, west, north + 1), d = NoiseUtil.coord2D_24(seed, west + 1, north + 1);
            LaneMath.simplex(dx, dz, n, a.x(), a.y(), b.x(), b.y(), c.x(), c.y(), d.x(), d.y(), scale, tx, tz, sums, weight, spare,
                noise);
        } else if (isCompact(n)) {
            LaneMath.skew(px, pz, n, SKEW, tx, tz);
            LaneMath.cells(tx, n, lowX + low, highX + high, west, column);
            LaneMath.cells(tz, n, lowZ + low, highZ + high, north, row);
            LaneMath.index(column, row, n, columns + 1, cell);
            LaneMath.unskew(px, pz, column, row, n, west, north, UNSKEW, dx, dz);
            corners(true, seed);
            LaneMath.simplex(dx, dz, cell, n, gradientX, gradientZ, columns + 1, scale, noise);
        } else {
            for (int i = 0; i < n; i++) noise[i] = Simplex.singleSimplex(px[i], pz[i], seed, scale);
        }
    }

    boolean cubic(Lanes at, Cubic p, int seed, float[] out) {
        int n = at.n;
        if (!covers(at, p.frequency(), p.octaves(), p.lacunarity()) || !(p.maxValue() > p.minValue())) return false;
        // The first octave is sampled even if none is asked for, at full weight.
        place(at, p.frequency());
        float amp = 1.0F;
        for (int octave = 0; octave == 0 || octave < p.octaves(); octave++) {
            if (octave != 0) {
                refine(n, p.lacunarity());
                amp *= p.gain();
            }
            if (!groups.group(px, pz, n, lowX, highX, lowZ, highZ)) {
                for (int i = 0; i < n; i++) sums[i] = Cubic.sample(px[i], pz[i], seed + octave);
            } else {
                for (int g = 0; g < groups.groups(); g++) cubic(g, seed + octave);
                groups.scatter(noise, sums);
            }
            if (octave == 0) System.arraycopy(sums, 0, out, 0, n);
            else LaneMath.addScaled(sums, n, amp, out);
        }
        for (int i = 0; i < n; i++) out[i] = NoiseUtil.map(out[i], p.minValue(), p.maxValue(), p.maxValue() - p.minValue());
        return true;
    }

    private void cubic(int group, int seed) {
        int x = groups.cellX(group), z = groups.cellZ(group), from = groups.from(group), to = groups.to(group);
        for (int j = 0, i = 0; j < 4; j++) {
            for (int k = 0; k < 4; k++) cubic[i++] = NoiseUtil.valCoord2D(seed, x - 1 + k, z - 1 + j);
        }
        LaneMath.cubicRow(groups.x, from, to, x, cubic, 0, dx);
        LaneMath.cubicRow(groups.x, from, to, x, cubic, 4, dz);
        LaneMath.cubicRow(groups.x, from, to, x, cubic, 8, tx);
        LaneMath.cubicRow(groups.x, from, to, x, cubic, 12, tz);
        LaneMath.cubicColumn(groups.z, from, to, z, dx, dz, tx, tz, noise);
    }

    boolean worleyEdge(Lanes at, WorleyEdge p, int seed, float[] out) {
        int n = at.n;
        if (p.distanceFunction() != DistanceFunction.EUCLIDEAN || !(Math.abs(p.distance()) <= 16.0F)
            || !covers(at, p.frequency(), 1, 1.0F)) return false;
        place(at, p.frequency());
        if (!groups.group(px, pz, n, lowX, highX, lowZ, highZ)) return false;
        Arrays.fill(dx, 0, n, Float.MAX_VALUE);
        Arrays.fill(dz, 0, n, Float.MAX_VALUE);
        for (int g = 0; g < groups.groups(); g++) {
            for (int z = groups.cellZ(g) - 1; z <= groups.cellZ(g) + 1; z++) {
                for (int x = groups.cellX(g) - 1; x <= groups.cellX(g) + 1; x++) {
                    Vec2f site = NoiseUtil.cell(seed, x, z);
                    LaneMath.nearest(groups.x, groups.z, groups.from(g), groups.to(g), x + site.x() * p.distance(),
                        z + site.y() * p.distance(), dx, dz);
                }
            }
        }
        EdgeFunction edge = p.edgeFunction();
        for (int i = 0; i < n; i++) {
            float value = edge.apply(dx[i], dz[i]);
            noise[i] = NoiseUtil.map(Float.isFinite(value) ? value : edge.min(), edge.min(), edge.max(), edge.range());
        }
        groups.scatter(noise, out);
        return true;
    }

    /** The cells of one erosion octave around all lanes, with two more on every side. */
    static final class Sites {
        /** The coordinates of the lanes are multiplied this often by the lacunarity. */
        int octave;
        float gridSize;
        int west, north, columns, rows;
        /** Per cell its site, then the lowest site around it for all but the outermost cells. */
        float[] x, z, lowX, lowZ;

        int count() { return columns * rows; }
    }

    /** The range of the lanes in cells of one erosion octave. */
    private void reach(Lanes at, float lacunarity, Sites sites) {
        float west = at.lowX(), east = at.highX(), north = at.lowZ(), south = at.highZ();
        for (int i = 0; i < sites.octave; i++) {
            west *= lacunarity;
            east *= lacunarity;
            north *= lacunarity;
            south *= lacunarity;
        }
        lowX = west / sites.gridSize;
        highX = east / sites.gridSize;
        lowZ = north / sites.gridSize;
        highZ = south / sites.gridSize;
    }

    /** False when a lane is too far out for the grid, or the lanes spread too far. */
    boolean sites(Lanes at, float lacunarity, Sites sites) {
        if (!(lacunarity > 0.0F && sites.gridSize >= 1.0F)) return false;
        reach(at, lacunarity, sites);
        if (!(lowX > -LaneCells.REACH && highX < LaneCells.REACH && lowZ > -LaneCells.REACH && highZ < LaneCells.REACH)) return false;
        range(lowX, highX, lowZ, highZ);
        if ((columns + 4L) * (rows + 4L) > noise.length || (long) columns * rows > LaneCells.CELLS) return false;
        sites.west = this.west - 2;
        sites.north = this.north - 2;
        sites.columns = columns + 4;
        sites.rows = rows + 4;
        return true;
    }

    /** Adds the distance to the nearest line from a site to its lowest neighbour, as a share of the grid size, times gain. */
    void erode(Lanes at, float lacunarity, Sites sites, float gain, float[] out) {
        int n = at.n;
        float[] x = at.x, z = at.z;
        for (int i = 0; i < sites.octave; i++, x = px, z = pz) {
            LaneMath.scale(x, n, lacunarity, px);
            LaneMath.scale(z, n, lacunarity, pz);
        }
        LaneMath.divide(x, n, sites.gridSize, tx);
        LaneMath.divide(z, n, sites.gridSize, tz);
        reach(at, lacunarity, sites);
        groups.group(tx, tz, n, lowX, highX, lowZ, highZ);
        groups.gather(x, dx);
        groups.gather(z, dz);
        Arrays.fill(noise, 0, n, Float.MAX_VALUE);
        for (int g = 0; g < groups.groups(); g++) {
            int from = groups.from(g), to = groups.to(g);
            int first = (groups.cellZ(g) - 1 - sites.north) * sites.columns + groups.cellX(g) - 1 - sites.west;
            for (int j = 0; j < 9; j++) {
                int i = first + j / 3 * sites.columns + j % 3;
                float ax = sites.x[i], az = sites.z[i], bx = sites.lowX[i], bz = sites.lowZ[i];
                if (ax == bx && az == bz) LaneMath.point(dx, dz, from, to, ax, az, noise);
                else LaneMath.segment(dx, dz, from, to, ax, az, bx, bz, px, pz, tx, noise);
            }
        }
        LaneMath.shares(noise, n, sites.gridSize);
        groups.scatter(noise, sums);
        LaneMath.addScaled(sums, n, gain, out);
    }
}
