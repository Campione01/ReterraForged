package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;
import java.util.function.LongConsumer;

/** Compare the two graded shores at the same stations of the accepted arms.
 * No cut is published until every mouth has finished grading. */
final class DeltaFairway {
    final int mx, mz;
    private final double target;
    private final List<DeltaArms.Arm> arms;
    private int left, top, stride;
    private long[] cuts;
    private int used;
    private static final int FIRST = 1 << 8;

    DeltaFairway(int mx, int mz, double parentWidth, List<DeltaArms.Arm> arms) {
        this.mx = mx;
        this.mz = mz;
        this.target = parentWidth / 3 + 1;
        this.arms = arms;
    }

    // The grown arms keep both coordinate arrays. Only the trunk can also
    // contain the approach vertices copied from the parent.
    static long bytes(int arms, double run, double width, int vertices) {
        long points = (long) Math.ceil(Math.max(3 * width, 1.2 * width + 1.08 * run) / DeltaArms.STEP) + 2;
        return 128 + arms * (256 + 2 * AdaptiveLeaves.arrayBytes(8L * Math.max(32L, 2 * points))) + 32L * vertices;
    }

    long workBytes() {
        int count = 0;
        for (var arm : arms) count = Math.max(count, stations(arm));
        return 128 + 8 * AdaptiveLeaves.arrayBytes(8L * count);
    }

    // Mark only the strip where a bank can have moved. A bend or a fork
    // belongs to the union of the unshifted sections, including the caps.
    void stamp(int x0, int z0, int width, short[] mask) {
        int height = mask.length / width;
        for (var arm : arms) {
            double half = arm.width / 2, reach = half + RiverEdges.amplitude(arm.width);
            for (int q = 1; q < arm.points; q++) {
                double x = arm.x[q - 1] - x0, z = arm.z[q - 1] - z0;
                double dx = arm.x[q] - arm.x[q - 1], dz = arm.z[q] - arm.z[q - 1];
                double square = dx * dx + dz * dz;
                if (square == 0) continue;
                int lo = Math.max(0, (int) Math.floor(Math.min(x, x + dx) - reach));
                int hi = Math.min(width, (int) Math.ceil(Math.max(x, x + dx) + reach));
                int end = Math.min(height, (int) Math.ceil(Math.max(z, z + dz) + reach));
                for (int j = Math.max(0, (int) Math.floor(Math.min(z, z + dz) - reach)); j < end; j++) {
                    for (int i = lo; i < hi; i++) {
                        int at = j * width + i;
                        if (mask[at] > 0) continue;
                        double a = i + .5 - x, b = j + .5 - z;
                        double t = Math.clamp((a * dx + b * dz) / square, 0, 1);
                        a -= t * dx;
                        b -= t * dz;
                        double d = a * a + b * b;
                        if (d < half * half) mask[at] = 1;
                        else if (d < reach * reach) mask[at] = -1;
                    }
                }
            }
        }
    }

    long measure(int x0, int z0, int width, byte[] old, byte[] wet, LongConsumer reserve) {
        left = x0;
        top = z0;
        stride = width;
        for (var arm : arms) if (arm.length > 0) measure(arm, old, wet, reserve);
        return cuts == null ? 0 : AdaptiveLeaves.arrayBytes(8L * cuts.length);
    }

    private record Shore(byte[] wet, int width, LongConsumer reserve) {}

    // Keep the order from the channel outwards. Ownership can still change before open().
    private void append(Shore shore, int at, boolean first) {
        if (cuts == null || used == cuts.length) {
            int size = cuts == null ? 32 : 2 * used;
            long old = cuts == null ? 0 : AdaptiveLeaves.arrayBytes(8L * used);
            shore.reserve.accept(old + AdaptiveLeaves.arrayBytes(8L * size));
            cuts = cuts == null ? new long[size] : Arrays.copyOf(cuts, size);
        }
        cuts[used++] = ((long) at << 9) | (first ? FIRST : 0) | shore.width;
    }

    private static int stations(DeltaArms.Arm arm) {
        return (int) Math.ceil(2 * arm.length) + 1;
    }

    private void measure(DeltaArms.Arm arm, byte[] old, byte[] wet, LongConsumer reserve) {
        int n = stations(arm);
        double step = arm.length / (n - 1);
        double[] x = new double[n], z = new double[n], nx = new double[n], nz = new double[n];
        double[] l = new double[n], r = new double[n], moreL = new double[n], moreR = new double[n];
        int i = 0;
        double from = 0;
        for (int q = 1; q < arm.points; q++) {
            double dx = arm.x[q] - arm.x[q - 1], dz = arm.z[q] - arm.z[q - 1];
            double length = Math.sqrt(dx * dx + dz * dz);
            if (length == 0) continue;
            for (; i < n && (i * step <= from + length || q == arm.points - 1); i++) {
                double f = (i * step - from) / length;
                x[i] = arm.x[q - 1] - left + f * dx;
                z[i] = arm.z[q - 1] - top + f * dz;
                nx[i] = -dz / length;
                nz[i] = dx / length;
                l[i] = ray(wet, x[i], z[i], -nx[i], -nz[i], target, null);
                r[i] = ray(wet, x[i], z[i], nx[i], nz[i], target, null);
                double need = target - l[i] - r[i];
                if (need <= 0) continue;
                double a = ray(old, x[i], z[i], -nx[i], -nz[i], target, null) - l[i];
                double b = ray(old, x[i], z[i], nx[i], nz[i], target, null) - r[i];
                need = Math.min(need, a + b);
                if (need <= 0) continue;
                moreL[i] = Math.min(Math.max(0, a), Math.min(need, Math.max(need / 2, need - b)));
                moreR[i] = need - moreL[i];
            }
            from += length;
        }
        // Ease each shortfall to zero over one width in each direction.
        // A ray stops at the old shore even in the easing interval.
        var shore = new Shore(wet, (int) Math.clamp(Math.round(arm.width), 1, 255), reserve);
        int reach = (int) Math.ceil(arm.width / step);
        for (int k = 0; k < i; k++) {
            double a = 0, b = 0;
            for (int j = Math.max(0, k - reach); j <= Math.min(i - 1, k + reach); j++) {
                if (moreL[j] <= a && moreR[j] <= b) continue;
                double f = Planform.smooth(1 - Math.abs(j - k) * step / arm.width);
                a = Math.max(a, f * moreL[j]);
                b = Math.max(b, f * moreR[j]);
            }
            if (a > 0) ray(old, x[k], z[k], -nx[k], -nz[k], l[k] + a, shore);
            if (b > 0) ray(old, x[k], z[k], nx[k], nz[k], r[k] + b, shore);
        }
    }

    // Cross actual block faces. Counting samples along a diagonal overstates
    // the clearance of a one-column pinch.
    private double ray(byte[] water, double x, double z, double dx, double dz, double limit, Shore shore) {
        int i = (int) Math.floor(x), j = (int) Math.floor(z);
        int sx = dx < 0 ? -1 : 1, sz = dz < 0 ? -1 : 1;
        double tx = dx == 0 ? Double.POSITIVE_INFINITY : ((dx < 0 ? i : i + 1) - x) / dx;
        double tz = dz == 0 ? Double.POSITIVE_INFINITY : ((dz < 0 ? j : j + 1) - z) / dz;
        double ax = 1 / Math.abs(dx), az = 1 / Math.abs(dz);
        boolean first = true;
        for (double d = 0; d < limit; ) {
            if (i < 0 || i >= stride || j < 0 || j >= water.length / stride) return d;
            int at = j * stride + i;
            double next = Math.min(tx, tz);
            if (next > d) {
                if (water[at] == 0) return d;
                if (shore != null && shore.wet[at] == 0) {
                    append(shore, at, first);
                    first = false;
                }
            }
            if (tx == next) { i += sx; tx += ax; }
            if (tz == next) { j += sz; tz += az; }
            d = next;
        }
        return limit;
    }

    void open(DeltaColumns.Builder columns) {
        if (cuts == null) return;
        boolean blocked = false;
        for (int n = 0; n < used; n++) {
            long cut = cuts[n];
            if ((cut & FIRST) != 0) blocked = false;
            if (blocked) continue;
            int i = (int) (cut >>> 9), x = left + i % stride, z = top + i / stride;
            short code = columns.at(x, z);
            if (!columns.belongs(x, z, mx, mz)) {
                blocked = true;
            } else if (DeltaColumns.kind(code) == DeltaColumns.ARM) {
                // Another ray already opened this row. Keep the wider arm in the cell.
                columns.put(x, z, code, cut & 255);
            } else if (DeltaColumns.kind(code) == DeltaColumns.LAND && DeltaColumns.aboveSea(code) >= 0) {
                columns.put(x, z, DeltaColumns.encode(DeltaColumns.ARM, -.75), cut & 255);
            } else blocked = true;
        }
        cuts = null;
        used = 0;
    }
}
