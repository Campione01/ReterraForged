package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * The ridges of sand on the front of a delta. Waves heap them up where the front takes the open sea, one long ridge and one or two shorter
 * ones, and the shores of its bays keep their mud. How open a place is follows from the front itself: how much of the sea it sees between
 * the land on both sides. Made once for a mouth from its stored columns, then never changed.
 */
final class FrontSand {
    static final long BYTES = 24 + AdaptiveLeaves.arrayBytes(3 * 4 * Float.BYTES);

    /** Land shelters a place from so far to either side, blocks. */
    private static final int SHELTER = 96;
    /** The share of the half circle before it that a ridge has to see. */
    private static final double OPEN = 0.5;
    /** Blocks of open front that carry one ridge, two, and mostly three. */
    private static final int ONE = 8, TWO = 28, THREE = 70;
    /** The first ridge takes this share of the open front and up to so much more, the others such a share of the first. */
    private static final double SHARE = 0.16, SHARE_MORE = 0.12, SECOND = 0.42, SECOND_MORE = 0.22, THIRD = 0.20, THIRD_MORE = 0.11;
    /** Blocks along the front. */
    private static final double FIRST_LEAST = 8, OTHER_LEAST = 5, LONGEST = 44;
    /** A ridge lies on the outermost land. Behind it a front that is farther back than this has none, blocks. */
    private static final double BEHIND = 5;

    /** The dry columns that have the sea right before them, seen along the outflow. */
    interface Shore { boolean faces(int x, int z); }

    private final int seed;
    /** Of every ridge its middle and half its length across the outflow, and how far out the land has to stand, blocks from the mouth. */
    private final float[] ridges;

    private FrontSand(int seed, float[] ridges) {
        this.seed = seed;
        this.ridges = ridges;
    }

    /** How many blocks deep the sand lies on the front here, 0 without any. Both ways in blocks from the mouth, along and across the outflow. */
    int depth(double along, double across) {
        for (int k = 0; k < ridges.length; k += 3) {
            double t = (across - ridges[k]) / ridges[k + 1];
            if (Math.abs(t) < 1 && along >= ridges[k + 2]) {
                return 2 + (int) ((1 - t * t) * (1.2 + 1.7 * ValueNoise.at(seed, across / 6, k)));
            }
        }
        return 0;
    }

    /** @param dx direction of the outflow, a unit vector together with {@code dz} */
    static FrontSand of(DeltaColumns d, int mouth, double dx, double dz, Shore shore) {
        int mx = d.mouths()[2 * mouth], mz = d.mouths()[2 * mouth + 1], seed = mx * 31 + mz;
        float[] front = front(d, mouth, mx, mz, dx, dz, shore);
        if (front == null) return new FrontSand(seed, new float[0]);
        int first = Math.round(front[front.length - 1]), size = front.length - 1;
        double[] sum = new double[size + 1];
        int[] count = new int[size + 1];
        int open = 0;
        for (int b = 0; b < size; b++) {
            double seen = Float.isNaN(front[b]) ? 0 : seen(front, size, b);
            sum[b + 1] = sum[b] + seen;
            count[b + 1] = count[b] + (Float.isNaN(front[b]) ? 0 : 1);
            if (seen >= OPEN) open++;
        }
        int number = open >= THREE ? ValueNoise.at(seed, 0, 40) < 0.35 ? 2 : 3 : open >= TWO ? 2 : open >= ONE ? 1 : 0;
        double longest = Math.clamp((SHARE + SHARE_MORE * ValueNoise.at(seed, 1, 40)) * open, FIRST_LEAST, LONGEST);
        float[] ridges = new float[3 * number];
        int found = 0;
        for (int k = 0; k < number; k++) {
            double drawn = ValueNoise.at(seed, 1 + k, 40);
            double length = k == 0 ? longest
                : Math.max(OTHER_LEAST, longest * (k == 1 ? SECOND + SECOND_MORE * drawn : THIRD + THIRD_MORE * drawn));
            int blocks = (int) Math.round(length), best = -1;
            double most = OPEN;
            for (int b = 0; b + blocks <= size; b++) {
                int land = count[b + blocks] - count[b];
                // An arm between two islands breaks a ridge, a single missing column does not.
                if (land < 0.8 * blocks || beside(ridges, found, first + b + 0.5 * blocks, 0.5 * blocks + Math.max(10, 0.5 * longest))) continue;
                double seen = (sum[b + blocks] - sum[b]) / land;
                if (seen < OPEN) continue;
                seen += 0.1 * ValueNoise.at(seed + 1 + k, b / 11.0, 40);
                if (seen <= most) continue;
                most = seen;
                best = b;
            }
            if (best < 0) break;
            float back = Float.POSITIVE_INFINITY;
            for (int b = best; b < best + blocks; b++) if (front[b] < back) back = front[b];
            ridges[found++] = (float) (first + best + 0.5 * blocks);
            ridges[found++] = 0.5f * blocks;
            ridges[found++] = (float) (back - BEHIND);
        }
        return new FrontSand(seed, found == ridges.length ? ridges : Arrays.copyOf(ridges, found));
    }

    private static boolean beside(float[] ridges, int found, double middle, double reach) {
        for (int k = 0; k < found; k += 3) if (Math.abs(middle - ridges[k]) < reach + ridges[k + 1]) return true;
        return false;
    }

    /** The share of the half circle towards the sea that no land of this front covers. */
    private static double seen(float[] front, int size, int b) {
        double left = 0, right = 0;
        for (int c = 1; c <= SHELTER; c++) {
            if (b - c >= 0 && front[b - c] - front[b] > left * c) left = (front[b - c] - (double) front[b]) / c;
            if (b + c < size && front[b + c] - front[b] > right * c) right = (front[b + c] - (double) front[b]) / c;
        }
        return 1 - (Math.atan(left) + Math.atan(right)) / Math.PI;
    }

    /** How far out the land stands for each block across the outflow, NaN without a shore, and behind them the first of these blocks. */
    private static float[] front(DeltaColumns d, int mouth, int mx, int mz, double dx, double dz, Shore shore) {
        int[] cells = d.cells();
        short[] owners = d.cellMouths();
        double least = Double.POSITIVE_INFINITY, most = Double.NEGATIVE_INFINITY;
        for (int k = 0; k < owners.length; k++) {
            if (owners[k] != mouth) continue;
            for (int corner = 0; corner < 4; corner++) {
                double u = (cells[2 * k] + (corner & 1)) * DeltaColumns.CELL - (double) mx;
                double v = (cells[2 * k + 1] + (corner >> 1)) * DeltaColumns.CELL - (double) mz;
                least = Math.min(least, v * dx - u * dz);
                most = Math.max(most, v * dx - u * dz);
            }
        }
        if (!(least <= most)) return null;
        int first = (int) Math.floor(least), size = (int) Math.floor(most) - first + 1;
        float[] front = new float[size + 1];
        Arrays.fill(front, Float.NaN);
        front[size] = first;
        for (int k = 0; k < owners.length; k++) {
            if (owners[k] != mouth) continue;
            for (int i = 0; i < DeltaColumns.COLUMNS; i++) {
                if (!dry(d.columns()[k * DeltaColumns.COLUMNS + i])) continue;
                int x = cells[2 * k] * DeltaColumns.CELL + i % DeltaColumns.CELL, z = cells[2 * k + 1] * DeltaColumns.CELL + i / DeltaColumns.CELL;
                double u = x - (double) mx, v = z - (double) mz, along = u * dx + v * dz;
                int b = (int) Math.floor(v * dx - u * dz) - first;
                if (front[b] >= along || !shore.faces(x, z)) continue;
                front[b] = (float) along;
            }
        }
        return front;
    }

    static boolean dry(short column) {
        int kind = DeltaColumns.kind(column);
        return DeltaColumns.flat(kind) || kind == DeltaColumns.LAND && DeltaColumns.aboveSea(column) >= 0;
    }
}
