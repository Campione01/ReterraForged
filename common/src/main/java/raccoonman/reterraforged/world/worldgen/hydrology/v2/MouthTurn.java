package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Round a sideways tidal connection from the last running section into the neck. */
final class MouthTurn {
    private final double ax, az, bx, bz, width, extra, reach;
    private final MouthBanks banks;
    private final MouthBed bed;
    private final int pieces;
    private double t, offset;

    MouthTurn(double heading, int dx, int dz, double width, double extra, MouthBanks banks, MouthBed bed) {
        this.width = width;
        this.extra = extra;
        this.banks = banks;
        this.bed = bed;
        ax = -1.5 * width * StrictMath.cos(heading);
        az = -1.5 * width * StrictMath.sin(heading);
        bx = dx;
        bz = dz;
        reach = Math.hypot(bx, bz);
        pieces = (int) Math.ceil(2 * Math.max(1.5 * width, reach) / .75);
    }

    // The two tangents meet at the old end. Use the closest chord rather than
    // letting the last overlapping cross-section stamp a pit across the bend.
    private void project(int x, int z) {
        double best = Double.POSITIVE_INFINITY, u = ax, v = az;
        for (int i = 1; i <= pieces; i++) {
            double f = (double) i / pieces, a = (1 - f) * (1 - f), b = f * f;
            double px = a * ax + b * bx, pz = a * az + b * bz;
            double dx = px - u, dz = pz - v;
            double h = ColumnComposer.projectionT(x - u, z - v, dx, dz, dx * dx + dz * dz);
            double rx = x - u - h * dx, rz = z - v - h * dz;
            double d = rx * rx + rz * rz;
            if (d < best) {
                best = d;
                t = (i - 1 + h) / pieces;
                offset = Math.copySign(Math.sqrt(d), dx * rz - dz * rx);
            }
            u = px;
            v = pz;
        }
    }

    short floor(int x, int z, int dx, int dz, double core, double old, boolean shoulder) {
        project(dx, dz);
        if (t <= 0 || t >= 1) return 0;
        double back = (1 - t) * (1.5 * width + reach);
        double open = MouthFans.smooth(1 - back / (3 * width));
        double arc = reach - back;
        double half = .5 * (width + extra * open) + banks.swing(offset > 0, arc);
        double dist = Math.abs(offset);
        // Round the outside of the bend all the way to the old bank. Protect the
        // finite throat, not its continuation backwards through the mud.
        double clear = (width + extra) / 6 + 1;
        double outside = half + width * (1 - MouthFans.smooth(t * 3));
        if (shoulder && offset * (ax * bz - az * bx) > 0 && dist > outside
                && ShoreCurve.distance(dx, dz, 0, 0, bx, bz) > clear) {
            return DeltaColumns.encode(DeltaColumns.LOWERED, .28 + .19 * MouthFans.noise(41, x, z));
        }
        if (dist > 1.5 * width) return 0;
        double target = MouthBed.joined(core, 1.1, Math.max(0, 1.35 * width - back), width);
        double depth = bed.depth(x, z, offset, half, target, 1, banks.wall(offset > 0, arc));
        double blend = MouthFans.smooth(4 * t);
        double result = old + (depth - old) * blend;
        return DeltaColumns.encode(shoulder ? DeltaColumns.ARM : DeltaColumns.OPEN, -result);
    }
}
