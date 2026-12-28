package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.ref.WeakReference;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/** A caller's local shore. The halo covers both the outline filter and the whole underwater slope. */
final class LakeBasin {
    private static final int SIZE = 32;
    private static final int HALO = 16;
    private static final int MAX_ROW_SQUARES = 56;
    static final int SIDE = SIZE + 2 * HALO;
    private static final int COUNT = SIDE * SIDE;
    private static final float DIAGONAL = (float) Math.sqrt(2);
    short[] source, lake;
    private short[] work;
    private float[] distance;
    private int[] bend;
    private Contour contour;
    private long[] joined, squares;
    private Object reader;
    private RillPlan plan;
    LakeSpill spill;
    Surface surface;
    int left, top;

    // A new caller can share these results, never the working mask, channel probe or plan.
    static final class Surface {
        private static final int CORE = SIZE * SIZE;
        final int left, top;
        private final WeakReference<RillPlan> plan;
        final short[] raster = new short[COUNT];
        final short[] lake = new short[CORE];
        final int[] joined = new int[SIZE];
        final double[] depth = new double[CORE];
        final int[] outlet = new int[CORE];
        final double[] floor = new double[CORE];
        final short[] owner = new short[CORE];

        Surface(int left, int top, RillPlan rills) {
            this.left = left;
            this.top = top;
            plan = rills == null ? null : new WeakReference<>(rills);
        }

        boolean matches(int left, int top, RillPlan rills) {
            return this.left == left && this.top == top
                && (rills == null ? plan == null : plan != null && plan.refersTo(rills));
        }

        static long bytes() {
            return 168L + AdaptiveLeaves.arrayBytes(4L * SIZE) + AdaptiveLeaves.arrayBytes(2L * COUNT) + 2 * AdaptiveLeaves.arrayBytes(2L * CORE)
                + 2 * AdaptiveLeaves.arrayBytes(8L * CORE) + AdaptiveLeaves.arrayBytes(4L * CORE);
        }
    }

    // Composition visits a whole row of squares before returning to the first one on the next block row.
    record Held(Object reader, Surface surface) {}

    static Held[] row(int width) {
        // One extra square for unaligned edges. Even on large configured tiles keep less than 2 MB per worker.
        return new Held[Math.min(MAX_ROW_SQUARES, Math.ceilDiv(width, SIZE) + 1)];
    }

    private static ShorePatch slot(FluvialReader r, int x, int z) {
        ShorePatch[] slots = r.shorePatches;
        if (slots == null || slots.length < ShorePatch.BASINS) return null;
        int hash = (x >> 5) * 0x9e3779b9 + (z >> 5) * 0x85ebca6b;
        return slots[hash >>> (32 - Integer.numberOfTrailingZeros(ShorePatch.BASINS))];
    }

    static Surface raster(FluvialReader r, int x, int z) {
        ShorePatch slot = slot(r, x, z);
        Surface s = slot == null ? null : slot.basin;
        return s != null && s.left == (x & -SIZE) - HALO && s.top == (z & -SIZE) - HALO ? s : null;
    }

    // Recovered columns can extend beyond the original water edge by the shore reach.
    // Include the outer apron so the last six dry blocks get the same floor on either tile.
    static boolean near(FluvialReader r, StoredForm.Tile t, int first, int flags) {
        if ((flags & StoredForm.LAKE) != 0) return true;
        if (t.lake == null || !r.hasRefinedShore() && r.h.spacing >= 8) return false;
        int start = first - StoredForm.EDGE - 1;
        for (int i = 0; i < 6; i++) {
            int edge = start + i * StoredForm.EDGE;
            if ((t.lake[start + i] | t.lake[start + 5 * StoredForm.EDGE + i] | t.lake[edge] | t.lake[edge + 5]) != 0) return true;
        }
        return false;
    }

    static void locate(FluvialReader r, StoredForm.Tile tile, int x, int z, RillPlan rills, BlockSample out) {
        LakeBasin b = out.basin;
        if (b == null) out.basin = b = new LakeBasin();
        int left = (x & -SIZE) - HALO, top = (z & -SIZE) - HALO;
        if (b.reader != r.identity || b.left != left || b.top != top || b.plan != rills) {
            b.reader = null;
            b.plan = rills;
            b.left = left;
            b.top = top;
            b.surface = b.read(r, tile, slot(r, x, z), out.steps);
            if (b.surface != null) b.lake = b.surface.lake;
            b.reader = r.identity;
        }
        out.basinCell = b.surface == null ? (z - top) * SIDE + x - left : (z & (SIZE - 1)) * SIZE + (x & (SIZE - 1));
    }

    private Surface read(FluvialReader r, StoredForm.Tile tile, ShorePatch slot, SideSteps steps) {
        if (slot == null) {
            fill(r, tile, null);
            return null;
        }
        Held[] row = steps == null ? null : steps.lakeRow();
        int index = row == null ? 0 : Math.floorMod((left + HALO) >> 5, row.length);
        Held held = row == null ? null : row[index];
        if (held != null && held.reader == r.identity && held.surface.matches(left, top, plan)) return held.surface;

        Surface s = slot.basin;
        if (s == null || !s.matches(left, top, plan)) {
            s = new Surface(left, top, plan);
            fill(r, tile, s);
            project(r, s);
            slot.basin = s;
        }
        if (row != null) row[index] = new Held(r.identity, s);
        return s;
    }

    private void project(FluvialReader r, Surface s) {
        for (int row = 0; row < SIZE; row++) {
            // A joined divide is conditional on the base of the requested column.
            s.joined[row] = (int) (joined[row + HALO] >>> HALO);
            int p = (row + HALO) * SIDE + HALO;
            for (int col = 0; col < SIZE; col++, p++) {
                int cell = row * SIZE + col;
                s.lake[cell] = lake[p];
                s.depth[cell] = depth(p);
                spill.project(r, p, s, cell);
            }
        }
    }

    private void fill(FluvialReader r, StoredForm.Tile tile, Surface s) {
        if (work == null) {
            source = new short[COUNT];
            work = new short[COUNT];
            distance = new float[COUNT];
            joined = new long[SIDE];
            spill = new LakeSpill(this);
        }
        lake = work;
        boolean refined = r.hasRefinedShore();
        for (int dz = 0; dz < SIDE; dz++) {
            int z = top + dz;
            for (int dx = 0; dx < SIDE; dx++) {
                int x = left + dx;
                var shore = refined ? r.shoreAt(x, z) : null;
                int id = shore != null ? shore.lake() : LakeColumns.lakeAt(r, x, z, tile);
                source[dz * SIDE + dx] = (short) (id + 1);
                // The nearest-shore rule asks the original lattice even at recovered columns.
                if (s != null) s.raster[dz * SIDE + dx] = shore == null ? (short) (id + 1) : -1;
            }
        }
        boolean uniform = true;
        for (int p = 1; p < COUNT; p++) {
            if (source[p] != source[0]) {
                uniform = false;
                break;
            }
        }
        if (uniform) {
            java.util.Arrays.fill(joined, 0);
            System.arraycopy(source, 0, lake, 0, COUNT);
        } else {
            if (contour == null) {
                contour = new Contour();
                squares = new long[SIDE];
                bend = new int[SIDE];
            }
            contour.fit(this, r, tile, refined);
            trace(r, tile);
            join(r);
        }
        spill.separate(r, plan);
        distances();
    }

    // A dry patch wide enough to stand between water must contain a four-by-four
    // square. Find all such squares together, before the spillway reserves its banks.
    private void join(FluvialReader r) {
        for (int z = 0; z < SIDE; z++) {
            long dry = 0;
            for (int x = 0; x < SIDE; x++) {
                if (lake[z * SIDE + x] == 0) dry |= 1L << x;
            }
            joined[z] = dry;
            long pair = dry & dry >>> 1;
            squares[z] = pair & pair >>> 2;
        }
        for (int z = 0; z <= SIDE - 4; z++) {
            long box = squares[z] & squares[z + 1] & squares[z + 2] & squares[z + 3];
            long pair = box | box << 1;
            long covered = pair | pair << 2;
            for (int dz = 0; dz < 4; dz++) joined[z + dz] &= ~covered;
        }
        // A contact uses the water block, not equality of two surveyed floats.
        // Do not let an added column supply either side of a second crossing.
        for (int z = 3; z < SIDE - 3; z++) {
            for (long bits = joined[z]; bits != 0; bits &= bits - 1) {
                int x = Long.numberOfTrailingZeros(bits);
                if (x < 3 || x >= SIDE - 3) continue;
                int p = z * SIDE + x;
                int owner = 0;
                for (int k = 0; FluvialReader.OFFSET_D[k] <= 3; k++) {
                    int id = lake[p + FluvialReader.OFFSET_X[k] + SIDE * FluvialReader.OFFSET_Z[k]];
                    if (id <= 0) continue;
                    if (owner != 0 && Math.floor(r.v.lakeLevel[owner - 1]) != Math.floor(r.v.lakeLevel[id - 1])) {
                        owner = 0;
                        break;
                    }
                    if (owner == 0 || r.v.lakeLevel[id - 1] > r.v.lakeLevel[owner - 1]) owner = id;
                }
                if (owner != 0) lake[p] = (short) -owner;
                else joined[z] &= ~(1L << x);
            }
        }
        for (int p = 0; p < COUNT; p++) if (lake[p] < 0) lake[p] = (short) -lake[p];
    }

    // Restoring surveyed water is not a new cut through a low divide. Its raw
    // terrain can stand above the water even after the lake was carved.
    void restore(int p) {
        lake[p] = source[p];
        joined[p / SIDE] &= ~(1L << (p % SIDE));
    }

    int wet(FluvialReader r, int p, double base) {
        int id = lake[p] - 1;
        if (id < 0) return -1;
        boolean divide = surface == null ? (joined[p / SIDE] & 1L << (p % SIDE)) != 0
            : (surface.joined[p / SIZE] & 1 << (p % SIZE)) != 0;
        return divide && base > r.v.lakeLevel[id] ? -1 : id;
    }

    private void trace(FluvialReader r, StoredForm.Tile tile) {
        java.util.Arrays.fill(lake, (short) 0);
        for (int i = 0; i < SIDE; i++) bend[i] = shear(left + i, 109);
        for (int dz = 3; dz < SIDE - 3; dz++) {
            int offset = shear(top + dz, 373);
            for (int dx = 3; dx < SIDE - 3; dx++) {
                int moved = dx + offset;
                int row = dz + bend[moved];
                lake[dz * SIDE + dx] = contour.shore(this, r, tile, moved, row);
            }
        }
    }

    // Fit the water fraction, not a binary value at the nearest node. The fractions
    // retain the actual level crossings even where the dry corners are exactly level.
    private static final class Contour {
        static final int STEP = 12, KNOTS = 12;
        static final double[][] WEIGHTS = new double[STEP][];
        static {
            for (int i = 0; i < STEP; i++) WEIGHTS[i] = CubicBSpline.weights((i + 0.5) / STEP);
        }

        final int[] wet = new int[KNOTS * KNOTS];
        final double[] knots = new double[KNOTS];
        final float[] rows = new float[KNOTS * SIDE];
        int firstZ;

        void fit(LakeBasin b, FluvialReader r, StoredForm.Tile tile, boolean refined) {
            int firstX = Math.floorDiv(b.left - STEP / 2, STEP) - 2;
            firstZ = Math.floorDiv(b.top - STEP / 2, STEP) - 2;
            for (int j = 0; j < KNOTS; j++) {
                int z0 = (firstZ + j) * STEP;
                for (int i = 0; i < KNOTS; i++) {
                    int x0 = (firstX + i) * STEP, n = 0;
                    // Stagger both axes to give each block row and column equal weight.
                    for (int z = 0; z < STEP; z += 2) {
                        for (int x = 0; x < STEP; x += 2) {
                            int px = x0 + x + (z >> 1 & 1), pz = z0 + z + (x >> 1 & 1);
                            int dx = px - b.left, dz = pz - b.top;
                            if (dx >= 0 && dx < SIDE && dz >= 0 && dz < SIDE) {
                                if (b.source[dz * SIDE + dx] != 0) n++;
                            } else if (refined && r.shoreAt(px, pz) != null || LakeColumns.lakeAt(r, px, pz, tile) >= 0) n++;
                        }
                    }
                    wet[j * KNOTS + i] = n;
                }
            }
            // A two-cell terrace can have two fully wet bins across the tread.
            // Average the controls on either side before fitting the cubic through it.
            for (int j = 1; j < KNOTS - 1; j++) {
                int z = (firstZ + j) * STEP + STEP / 2;
                for (int i = 1; i < KNOTS - 1; i++) {
                    int x = (firstX + i) * STEP + STEP / 2;
                    int p = j * KNOTS + i;
                    double flat = LakeColumns.flatShore(r, tile, x, z);
                    double mean = (line(p - KNOTS) + 2 * line(p) + line(p + KNOTS)) / 16.0;
                    // A control reaches two bins in each direction. Keep the whole
                    // footprint clear of the last twenty blocks beside a channel.
                    double swing = flat == 0 || LakeColumns.channelBandNear(r, x, z, 20 + 2 * STEP * Math.sqrt(2)) ? 0
                        : swing(r, tile, p, x, z);
                    knots[i] = wet[p] + flat * (mean - wet[p] + swing);
                }
                for (int dx = 0; dx < SIDE; dx++) {
                    int u = b.left + dx - STEP / 2 - firstX * STEP;
                    int i = u / STEP - 1;
                    double[] w = WEIGHTS[u % STEP];
                    rows[j * SIDE + dx] = (float) (knots[i] * w[0] + knots[i + 1] * w[1] + knots[i + 2] * w[2] + knots[i + 3] * w[3]);
                }
            }
        }

        private int line(int p) {
            return wet[p - 1] + 2 * wet[p] + wet[p + 1];
        }

        // The wet fractions give the outward normal. A long shore still has
        // this lake on the inside and land on the outside 75 blocks either way.
        private double swing(FluvialReader r, StoredForm.Tile tile, int p, int x, int z) {
            double gx = column(p - 1) - column(p + 1);
            double gz = line(p - KNOTS) - line(p + KNOTS);
            double length = Math.sqrt(gx * gx + gz * gz);
            if (length > 0 && longShore(r, tile, x, z, gx / length, gz / length)) {
                // Move the centre of the 1:2:1 filter by up to half a bin.
                // A constant addition to coverage would move a shallow gradient
                // much farther than the same addition to a steep one.
                double a = gx * gx, b = gz * gz;
                double offset = a * gx * bay(1559, z, x) + b * gz * bay(1613, x, z);
                return offset / ((a + b) * 8 * STEP);
            }
            return 1.6 * (5 * ShoreCurve.noise(1559, x, z, 116) + 2 * ShoreCurve.noise(1613, x, z, 58));
        }

        private int column(int p) {
            return wet[p - KNOTS] + 2 * wet[p] + wet[p + KNOTS];
        }

        private static boolean longShore(FluvialReader r, StoredForm.Tile tile, int x, int z, double nx, double nz) {
            int rx = (int) Math.round(4 * STEP * nx), rz = (int) Math.round(4 * STEP * nz);
            int lake = LakeColumns.lakeAt(r, x - rx, z - rz, tile);
            if (lake < 0) return false;
            for (int d = -75; d <= 75; d += 150) {
                int u = x - (int) Math.round(nz * d), v = z + (int) Math.round(nx * d);
                if (LakeColumns.lakeAt(r, u - rx, v - rz, tile) != lake || LakeColumns.lakeAt(r, u + rx, v + rz, tile) >= 0) return false;
            }
            return true;
        }

        // Noise sets the spacing and amplitude. Alternating signs keep a long
        // reach from receiving a single sustained shift toward land or water.
        private static double bay(int seed, int along, int across) {
            double arc = along + 10 * ShoreCurve.noise(seed, along, across, 120)
                + 4 * ShoreCurve.noise(seed + 1, along, across, 60);
            double station = arc / 96;
            int i = (int) Math.floor(station);
            double a = 5.2 + 0.8 * ValueNoise.at(seed + 2, i, across / 160.0);
            double b = 5.2 + 0.8 * ValueNoise.at(seed + 2, i + 1, across / 160.0);
            double offset = a - (a + b) * Planform.smooth(station - i);
            return (i & 1) == 0 ? offset : -offset;
        }

        short shore(LakeBasin b, FluvialReader r, StoredForm.Tile tile, int dx, int dz) {
            int p = dz * SIDE + dx;
            short old = b.source[p];
            int x = b.left + dx, z = b.top + dz;
            int v = z - STEP / 2 - firstZ * STEP;
            int a = (v / STEP - 1) * SIDE + dx;
            double[] w = WEIGHTS[v % STEP];
            double coverage = rows[a] * w[0] + rows[a + SIDE] * w[1]
                + rows[a + SIDE * 2] * w[2] + rows[a + SIDE * 3] * w[3];
            double half = STEP * STEP / 8.0;
            if (Math.abs(coverage - half) < 4) {
                double detail = 4 - 3 * LakeColumns.flatShore(r, tile, x, z);
                half += detail * ShoreCurve.noise(431, x, z, 10);
            }
            boolean water = coverage >= half;
            if (water == (old != 0)) return old;
            short id = old;
            if (id == 0) {
                for (int d = 1; d <= STEP && id == 0; d++) {
                    id = at(b, r, tile, dx - d, dz);
                    if (id == 0) id = at(b, r, tile, dx + d, dz);
                    if (id == 0) id = at(b, r, tile, dx, dz - d);
                    if (id == 0) id = at(b, r, tile, dx, dz + d);
                }
                if (id == 0) return 0;
            }
            double share = LakeColumns.contourShare(r, id - 1);
            if (share == 0 || LakeColumns.steep(r, x, z, tile, id - 1)) return b.outline(r, p);
            // On a small lake the broad fit can sample the opposite bank. Blend
            // the two wet fractions before deciding which side of the shore wins.
            if (share < 1) {
                double local = b.weight(p, id) / 81.0 - 0.5;
                double broad = (coverage - half) / (STEP * STEP / 4.0);
                water = local + share * (broad - local) >= 0;
            }
            return water ? id : 0;
        }

        private short at(LakeBasin b, FluvialReader r, StoredForm.Tile tile, int dx, int dz) {
            if (dx >= 0 && dx < SIDE && dz >= 0 && dz < SIDE) return b.source[dz * SIDE + dx];
            int x = b.left + dx, z = b.top + dz;
            var shore = r.shoreAt(x, z);
            return (short) (1 + (shore == null ? LakeColumns.lakeAt(r, x, z, tile) : shore.lake()));
        }
    }

    static int shear(int along, int seed) {
        double arc = along + 3 * ValueNoise.along(seed, along / 25.0);
        int slot = (int) Math.floor(arc / 5);
        double phase = arc / 5 - slot;
        double width = 0.21 + 0.14 * ValueNoise.along(seed + 1, slot);
        return Math.abs(phase - 0.5) > width ? 0 : (slot & 1) == 0 ? -1 : 1;
    }

    private short outline(FluvialReader r, int p) {
        short id = source[p];
        if (id == source[p - 1] && id == source[p + 1] && id == source[p - SIDE] && id == source[p + SIDE]) return id;
        short which = id;
        if (which == 0) {
            which = source[p - 1];
            if (which == 0) which = source[p + 1];
            if (which == 0) which = source[p - SIDE];
            if (which == 0) which = source[p + SIDE];
        }
        if (r.v.lakeNodes[which - 1] * r.h.spacing * r.h.spacing < LakeMargin.POND * LakeMargin.POND) return id;
        return weight(p, which) > 40 ? which : 0;
    }

    private int weight(int p, short which) {
        int weight = 0;
        for (int k = -2; k <= 2; k++) {
            int j = p + k * SIDE;
            for (int i = -2; i <= 2; i++) {
                if (source[j + i] == which) weight += (3 - Math.abs(i)) * (3 - Math.abs(k));
            }
        }
        return weight;
    }

    // The distance to shore is continuous across rows. Only distances below ten blocks
    // influence the bed, so a patch never depends on a shore beyond its halo.
    private void distances() {
        for (int p = 0; p < COUNT; p++) distance[p] = lake[p] == 0 ? 0 : HALO;
        for (int step = 1; step >= -1; step -= 2) {
            for (int i = SIDE + 1; i < COUNT - SIDE - 1; i++) {
                int p = step > 0 ? i : COUNT - 1 - i;
                if (lake[p] == 0) continue;
                int row = p - step * SIDE;
                float direct = Math.min(distance[p - step], distance[row]) + 1;
                float corner = Math.min(distance[row - 1], distance[row + 1]) + DIAGONAL;
                distance[p] = Math.min(distance[p], Math.min(direct, corner));
            }
        }
    }

    private double depth(int p) {
        if (distance[p] >= 11) return -1;
        double d = 0;
        for (int z = -1; z <= 1; z++) {
            int a = p + z * SIDE;
            d += (2 - Math.abs(z)) * (distance[a - 1] + 2 * distance[a] + distance[a + 1]);
        }
        return d * (1.0 / 16);
    }

    double shelf(int p, double level, double bed) {
        double d = surface == null ? depth(p) : surface.depth[p];
        if (d < 0) return bed;
        double bank = level - 1 - Math.max(0, d - 1) * 0.85;
        return bed + Math.max(0, bank - bed) * Planform.smooth((10 - d) / 6);
    }
}
