package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import static raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.Massif.*;

import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/** Change and remaining flow thickness in blocks. The low four bits of deposits hold sector
 * exposure in tenths, then two bits of eruption age, then fan and slump marks. */
record Flank(VolcanoField.Vent vent, int step, int side, float[] change, float[] rock, byte[] deposits) {
    static final float EDGE = 1.06f;
    static final int SECTOR = 15;
    static final int FLOW = 3 << 4;
    static final int FAN = 64;
    static final int SCREE = 128;
    private static final float BED_DEPTH = 8;

    enum Ground { ASH, LAVA, ROCK, SCREE, FAN }

    // The cover pass uses the same i,a,b as sample(). Never interpolate the packed byte.
    int deposit(int i, float a, float b) {
        int nearest = i + side + 1 + (a >= .5f ? 1 : 0) + (b >= .5f ? side : 0);
        return deposits[nearest] & 255;
    }

    static Ground ground(int deposit, float change, float basalt) {
        if (basalt > 0) return Ground.LAVA;
        if (change < -BED_DEPTH) return Ground.ROCK;
        if (change > 0 && (deposit & SCREE) != 0) return Ground.SCREE;
        if (change > 0 && (deposit & FAN) != 0) return Ground.FAN;
        return Ground.ASH;
    }

    // Sector exposure is stored in tenths up to 1.5. A recent eruption counts only
    // while some basalt survives, even if a later gully crossed the same cells.
    float weathering(int i, float a, float b) {
        return fraction(i, a, b, SECTOR) / SECTOR;
    }

    float recent(int i, float a, float b) {
        return fraction(i, a, b, FLOW);
    }

    private float fraction(int i, float a, float b, int mask) {
        int j = i + side + 1;
        float north = cover(j, mask) * (1 - a) + cover(j + 1, mask) * a;
        float south = cover(j + side, mask) * (1 - a) + cover(j + side + 1, mask) * a;
        return north * (1 - b) + south * b;
    }

    private int cover(int i, int mask) {
        if (mask == SECTOR) return deposits[i] & SECTOR;
        return (deposits[i] & FLOW) == FLOW && rock[i] > 0 ? 1 : 0;
    }

    static float detail(Massif m, float x, float z, float delta, float basalt) {
        int seed = m.vent.seed();
        float cover = 0;
        if (basalt > 0) {
            cover = smooth(0, 7, basalt);
            float crags = wave(x, z, seed + 47, .049f) + (.39f + .23f * m.detail) * wave(x, z, seed + 48, .132f);
            delta += cover * 2.2f * crags;
        }
        if (delta < -BED_DEPTH && basalt < 7) {
            float band = wave(x, z, seed + 49, .015f);
            float bed = wave((x + z) * .004f, delta * .043f + .07f * band, seed + 50, 1);
            delta += (1 - cover) * smooth(BED_DEPTH, 25, -delta) * (1.6f * bed + .45f * band);
        }
        return delta;
    }

    static float shift(float x, float z, int seed, int step) {
        return .21f * wave(x, z, seed, .0057f) + .17f * wave(x, z, seed + 400, .36f / step);
    }

    // The same four B-spline weights serve all eight rows. Keep each division after the sum.
    long sample(int i, float a, float b) {
        float s = 1 - a;
        float w0 = s * s * s, w1 = middle(a), w2 = middle(s), w3 = a * a * a;
        return PosUtil.packf(sample(change, i, b, w0, w1, w2, w3), sample(rock, i, b, w0, w1, w2, w3));
    }

    private float sample(float[] data, int i, float b, float w0, float w1, float w2, float w3) {
        float north = row(data, i, w0, w1, w2, w3);
        float inner = row(data, i + side, w0, w1, w2, w3);
        float outer = row(data, i + side * 2, w0, w1, w2, w3);
        float south = row(data, i + side * 3, w0, w1, w2, w3);
        float s = 1 - b;
        return (s * s * s * north + middle(b) * inner + middle(s) * outer + b * b * b * south) / 6;
    }

    private static float middle(float t) {
        return 4 - 6 * t * t + 3 * t * t * t;
    }

    private static float row(float[] data, int i, float w0, float w1, float w2, float w3) {
        return (w0 * data[i] + w1 * data[i + 1] + w2 * data[i + 2] + w3 * data[i + 3]) / 6;
    }
}
