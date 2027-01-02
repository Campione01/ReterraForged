package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Relief on the submerged floor, including the outer slopes of fans and sills. */
final class LakeShallows {
    private final RiverBedRelief.Field broad = new RiverBedRelief.Field(2711, 45);
    private final RiverBedRelief.Field middle = new RiverBedRelief.Field(2713, 20);
    private final RiverBedRelief.Field fine = new RiverBedRelief.Field(2717, 9);
    private final RiverBedRelief.Field shoals = new RiverBedRelief.Field(2719, 70);
    private double endLevel = Double.NaN;
    private int first;
    private boolean checked, owned;

    // Only the lattice values can follow the caller to another basin.
    void reset() {
        checked = false;
        endLevel = Double.NaN;
    }

    double wave(int x, int z, double flat) {
        double a = broad.at(0.8660254037844386 * x - 0.5 * z, 0.8660254037844386 * z + 0.5 * x);
        double b = middle.at(0.8 * x + 0.6 * z, 0.8 * z - 0.6 * x);
        // On level sand use long banks (70 by 28) in place of the nine-block dimples.
        double c = flat == 1 ? 0 : fine.at(0.6 * x - 0.8 * z, 0.6 * z + 0.8 * x);
        double bank = flat == 0 ? 0 : shoals.at(0.96 * x + 0.28 * z, 2.4 * z - 0.7 * x);
        double wide = 0.54 - 0.08 * flat, mid = 0.36 - 0.15 * flat;
        return 2 * Planform.smooth(0.5 + wide * a + mid * b + 0.22 * (1 - flat) * c + 0.45 * flat * bank) - 1;
    }

    /** Blocks by which the waves move a bed that lies d blocks from the shore, with d negative in open water. */
    double relief(int x, int z, double level, double d, double shelf) {
        // Beyond the bank grade a shallow floor comes from the survey. Give it broad shoals.
        double depth = level - shelf;
        double flat = Planform.smooth(3.5 - depth) * (d < 0 ? 1 : Planform.smooth((d - 5.5) / 4.5));
        double wave = wave(x, z, flat);
        double strength = 1.35 + 0.65 * Planform.smooth((depth - 1) / 4);
        // Taper the amplitude, keeping the crest curved even in two blocks of water.
        if (wave > 0 && depth < 5) strength = 0.4 * depth * Planform.smooth(depth - 1);
        return wave * strength * (d < 0 ? 1 : Planform.smooth((d - 1.5) / 4));
    }

    /** @param share part of the relief that belongs here, 0 to 1 */
    double floor(FluvialReader r, StoredForm.Tile tile, int x, int z, double level, double d, double shelf, double share) {
        if (share == 0) return shelf;
        double change = share * relief(x, z, level, d, shelf);
        if (!movesBlock(shelf, shelf + change)) return shelf;

        int cx = (x & -LakeBasin.SIZE) + LakeBasin.SIZE / 2;
        int cz = (z & -LakeBasin.SIZE) + LakeBasin.SIZE / 2;
        if (!checked) {
            owned = whole(r, tile, cx, cz);
            checked = true;
        }
        if (!owned && !inside(r, tile, x, z)) return shelf;
        if (endLevel != level) ends(r, cx, cz, level);
        double gap = first >= 0 ? lipGap(r, x, z, level, 4, first) : 4;
        return shelf + change * Planform.smooth(gap / 4);
    }

    // A fade can only shrink the change. Allow for conversion to normalized float and back.
    private static boolean movesBlock(double a, double b) {
        if (a == b) return false;
        double unit = Math.floor(a);
        double margin = 2 * Math.ulp((float) (unit + 1));
        return Math.min(a, b) < unit + margin || Math.max(a, b) >= unit + 1 - margin;
    }

    private static final double CORE_RADIUS = LakeBasin.SIZE * Math.sqrt(0.5);

    private static boolean whole(FluvialReader r, StoredForm.Tile tile, int x, int z) {
        int half = LakeBasin.SIZE / 2;
        double u = x - r.h.originX, v = z - r.h.originZ;
        int x0 = (int) Math.floor((u - half) * r.invSpacing + 0.5) - tile.tx * StoredForm.TILE + StoredForm.APRON_LO - 1;
        int z0 = (int) Math.floor((v - half) * r.invSpacing + 0.5) - tile.tz * StoredForm.TILE + StoredForm.APRON_LO - 1;
        int x1 = (int) Math.floor((u + half - 1) * r.invSpacing + 0.5) - tile.tx * StoredForm.TILE + StoredForm.APRON_LO + 1;
        int z1 = (int) Math.floor((v + half - 1) * r.invSpacing + 0.5) - tile.tz * StoredForm.TILE + StoredForm.APRON_LO + 1;
        if (x0 < 0 || z0 < 0 || x1 >= StoredForm.EDGE || z1 >= StoredForm.EDGE) return false;
        for (int j = z0; j <= z1; j++) {
            for (int i = x0; i <= x1; i++) {
                if ((tile.flags[j * StoredForm.EDGE + i] & StoredForm.OWNED) == 0) return false;
            }
        }
        return true;
    }

    static boolean inside(FluvialReader r, StoredForm.Tile tile, int x, int z) {
        int i = (int) Math.floor((x - r.h.originX) * r.invSpacing + 0.5) - tile.tx * StoredForm.TILE;
        int j = (int) Math.floor((z - r.h.originZ) * r.invSpacing + 0.5) - tile.tz * StoredForm.TILE;
        int p = (j + StoredForm.APRON_LO - 1) * StoredForm.EDGE + i + StoredForm.APRON_LO - 1;
        for (int row = 0; row < 3; row++, p += StoredForm.EDGE) {
            if ((tile.flags[p] & tile.flags[p + 1] & tile.flags[p + 2] & StoredForm.OWNED) == 0) return false;
        }
        return true;
    }

    // Only the lip is fixed. The graded toe can carry waves like the rest of the lake.
    private void ends(FluvialReader r, int x, int z, double level) {
        endLevel = level;
        first = LakeEnds.firstAtLevel(r, level);
        if (first < 0) return;
        var v = r.v;
        int[] ends = r.derived().lakeEnds();
        while (first < ends.length && v.water[ends[first]] == level) {
            int q = ends[first];
            if (q == v.start[r.streamOf(q)] && square(x - (double) v.x[q]) + square(z - (double) v.z[q])
                    < square(CORE_RADIUS + 4 + v.width[q] / LakeOutletSill.THROAT)) return;
            first++;
        }
        first = -1;
    }

    private static double lipGap(FluvialReader r, int x, int z, double level, double gap, int first) {
        var v = r.v;
        int[] ends = r.derived().lakeEnds();
        for (int i = first; i < ends.length && v.water[ends[i]] == level; i++) {
            int q = ends[i];
            if (q != v.start[r.streamOf(q)]) continue;
            double a = x - (double) v.x[q], b = z - (double) v.z[q];
            double half = 0.5 * v.width[q] / LakeOutletSill.THROAT;
            if (a * a + b * b >= square(2 * half + gap)) continue;
            double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
            double length = Math.sqrt(dx * dx + dz * dz);
            if (length == 0) continue;
            double t = Math.clamp((a * dx + b * dz) / length, -half, half) / length;
            double d2 = square(a - t * dx) + square(b - t * dz);
            if (d2 <= half * half) return 0;
            if (d2 < square(half + gap)) gap = Math.sqrt(d2) - half;
        }
        return gap;
    }

    private static double square(double x) {
        return x * x;
    }
}
