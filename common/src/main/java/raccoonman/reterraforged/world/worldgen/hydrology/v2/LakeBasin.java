package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.ref.WeakReference;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/** A caller's local shore. The halo covers both the outline filter and the whole underwater slope. */
final class LakeBasin {
    static final int SIZE = 32;
    private static final int HALO = 16;
    private static final int MAX_ROW_SQUARES = 56;
    static final int SIDE = SIZE + 2 * HALO;
    private static final int COUNT = SIDE * SIDE;
    private static final float DIAGONAL = (float) Math.sqrt(2);
    private static final double BANK_GRADE = 0.85, TOE = 10, FIRST_WET = 1.5;
    /** One-based lakes. In the finished mask a negative one belongs to a column that is lake if its own ground lies under the level. */
    short[] source, lake;
    /** Lakes that the ground can lead on over a column beyond their line, before the other waters have been parted from them. */
    short[] hollow;
    private short[] work;
    // Before the distance transform the spill can borrow this workspace for the ends of brooks.
    float[] distance;
    private int[] bend;
    private Contour contour;
    private long[] joined;
    /** Columns right beside the first or last point of a river that leaves the lake or enters it. */
    long[] tips;
    private Object reader;
    private RillPlan plan;
    LakeSpill spill;
    private LakeShallows shallows;
    private double surveyedBed;
    double fanCover;
    /** Share of its relief that the floor has at the column asked for, see {@link LakeOutline#away}. */
    double away;
    Surface surface;
    int left, top;

    // A new caller can share these results, never the working mask, channel probe or plan.
    static final class Surface {
        private static final int CORE = SIZE * SIZE;
        int left, top;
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

        boolean samePlan(RillPlan rills) {
            return rills == null ? plan == null : plan != null && plan.refersTo(rills);
        }

        boolean matches(int left, int top, RillPlan rills) {
            return this.left == left && this.top == top && samePlan(rills);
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

    static Surface raster(FluvialReader r, int x, int z, BlockSample out) {
        if (out != null && out.basinCell >= 0 && out.basin != null && out.basin.reader == r.identity
                && out.basin.left == (x & -SIZE) - HALO && out.basin.top == (z & -SIZE) - HALO) {
            return out.basin.surface;
        }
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
        b.fanCover = 0;
        b.away = 1;
        int left = (x & -SIZE) - HALO, top = (z & -SIZE) - HALO;
        if (b.reader != r.identity || b.left != left || b.top != top || b.plan != rills) {
            Surface west = b.reader == r.identity && b.top == top && (long) b.left + SIZE == left ? b.surface : null;
            b.reader = null;
            b.plan = rills;
            b.left = left;
            b.top = top;
            if (b.shallows != null) b.shallows.reset();
            b.surface = b.read(r, tile, slot(r, x, z), out, west);
            if (b.surface != null) b.lake = b.surface.lake;
            b.reader = r.identity;
        }
        out.basinCell = b.surface == null ? (z - top) * SIDE + x - left : (z & (SIZE - 1)) * SIZE + (x & (SIZE - 1));
    }

    private Surface read(FluvialReader r, StoredForm.Tile tile, ShorePatch slot, BlockSample out, Surface west) {
        if (slot == null) {
            fill(r, tile, null, null, out);
            return null;
        }
        Held[] row = out.steps == null ? null : out.steps.lakeRow();
        if (row != null) {
            // Only this tile's scratch sees the row. Refill its arrays on the next
            // band of cores, never a surface that escaped through a reader slot.
            int index = Math.floorMod((left + HALO) >> 5, row.length);
            Held held = row[index];
            if (held == null || held.reader != r.identity || !held.surface.samePlan(plan)) {
                held = new Held(r.identity, new Surface(left, top, plan));
            } else if (held.surface.left == left && held.surface.top == top) {
                return held.surface;
            }
            row[index] = null;
            Surface s = held.surface;
            fill(r, tile, s, west, out);
            project(r, s);
            s.left = left;
            s.top = top;
            row[index] = held;
            return s;
        }

        Surface s = slot.basin;
        if (s == null || !s.matches(left, top, plan)) {
            s = new Surface(left, top, plan);
            fill(r, tile, s, null, out);
            project(r, s);
            slot.basin = s;
        }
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

    private void fill(FluvialReader r, StoredForm.Tile tile, Surface s, Surface west, BlockSample out) {
        if (work == null) {
            source = new short[COUNT];
            work = new short[COUNT];
            hollow = new short[COUNT];
            distance = new float[COUNT];
            joined = new long[SIDE];
            tips = new long[SIDE];
            spill = new LakeSpill(this);
        }
        java.util.Arrays.fill(tips, 0);
        java.util.Arrays.fill(hollow, (short) 0);
        lake = work;
        boolean refined = r.hasRefinedShore();
        // Adjacent raw rasters overlap by half. Reuse only the lattice,
        // before any contour, divide or spill decision. A negative entry
        // still needs its certified lake from this reader.
        boolean north = s != null && s.left == left && (long) s.top + SIZE == top;
        for (int dz = 0; dz < SIDE; dz++) {
            int z = top + dz;
            int row = dz * SIDE;
            int copied = 0;
            if (north && dz < SIZE) {
                System.arraycopy(s.raster, row + SIZE * SIDE, s.raster, row, SIDE);
                copied = SIDE;
            } else if (west != null) {
                System.arraycopy(west.raster, row + SIZE, s.raster, row, SIZE);
                copied = SIZE;
            }
            if (copied > 0) {
                System.arraycopy(s.raster, row, source, row, copied);
                if (refined) for (int dx = 0; dx < copied; dx++) {
                    if (source[row + dx] < 0) source[row + dx] = (short) (r.shoreAt(left + dx, z).lake() + 1);
                }
            }
            for (int dx = copied; dx < SIDE; dx++) {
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
        // The bay of a wide river can reach a square that holds no node of the lake.
        if (uniform && (source[0] != 0 || !LakeOutline.on(r.rp))) {
            java.util.Arrays.fill(joined, 0);
            System.arraycopy(source, 0, lake, 0, COUNT);
        } else if (LakeOutline.on(r.rp)) {
            line(r, tile, out);
            join(r);
            LakeColumns.dryBank(this, r.adaptiveFacts.blockFacts());
        } else {
            if (contour == null) {
                contour = new Contour();
                bend = new int[SIDE];
            }
            contour.fit(this, r, tile, refined);
            trace(r, tile);
            join(r);
        }
        spill.prepare(r, plan);
        spill.separate(r);
        // Uniform source water can still be cut by a spillway or a rill.
        if (r.rp.softWaters && uniform && spill.isolated()) java.util.Arrays.fill(distance, HALO);
        else distances();
        spill.connect(r);
    }

    // A dry patch wide enough to stand between water must contain a four-by-four
    // square. Find all such squares together, before the spillway reserves its banks.
    private void join(FluvialReader r) {
        long a = 0, b = 0, c = 0;
        for (int z = 0; z < SIDE; z++) {
            long dry = 0;
            for (int x = 0; x < SIDE; x++) {
                if (lake[z * SIDE + x] == 0) dry |= 1L << x;
            }
            joined[z] = dry;
            long pair = dry & dry >>> 1;
            long row = pair & pair >>> 2;
            long box = a & b & c & row;
            a = b;
            b = c;
            c = row;
            if (box == 0) continue;
            long two = box | box << 1;
            long covered = two | two << 2;
            for (int dz = 0; dz < 4; dz++) joined[z - dz] &= ~covered;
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
        restore(p, source[p]);
    }

    void restore(int p, short id) {
        lake[p] = id;
        joined[p / SIDE] &= ~(1L << (p % SIDE));
    }

    /** A joined divide still needs the incoming ground. Only certain water can end a brook's walk. */
    boolean body(int p, int id) {
        return lake[p] == id && (joined[p / SIDE] & 1L << (p % SIDE)) == 0;
    }

    /** A surveyed bank stands on a column. */
    void bank(int p) {
        lake[p] = 0;
        if (hollow != null) hollow[p] = 0;
    }

    boolean leads(int p) {
        return hollow != null && hollow[p] != 0;
    }

    /** Whether the column is lake if its own ground lies under the level, see {@link LakeOutline#beyond}. */
    boolean beyond(int p) {
        return lake[p] < 0;
    }

    FilterMark.Divide divide(FluvialReader r, int p, double base) {
        int id = lake[p] - 1;
        if (id < 0 || !joined(p)) return FilterMark.Divide.NONE;
        return FilterMark.Divide.on(base, r.v.lakeLevel[id]);
    }

    private boolean joined(int p) {
        return surface == null ? (joined[p / SIDE] & 1L << (p % SIDE)) != 0
            : (surface.joined[p / SIZE] & 1 << (p % SIZE)) != 0;
    }

    int wet(FluvialReader r, int p, int x, int z, double base, FilterMark.Divides source) {
        int id = lake[p] - 1;
        if (id < 0 || !joined(p)) return id;
        double level = r.v.lakeLevel[id];
        var mark = source instanceof FilterMark.Divide known ? known
            : FilterMark.needsIncoming(r, x, z) ? source.at(x, z, level) : FilterMark.Divide.NONE;
        if (mark == FilterMark.Divide.NONE) mark = FilterMark.Divide.on(base, level);
        return mark == FilterMark.Divide.DRY ? -1 : id;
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

    // Beside another water every column takes the line that its neighbours see. The outer
    // rows stay dry like those of the traced outline.
    private void line(FluvialReader r, StoredForm.Tile tile, BlockSample out) {
        java.util.Arrays.fill(lake, (short) 0);
        double most = LakeOutline.most(r);
        for (int dz = 3; dz < SIDE - 3; dz++) {
            for (int dx = 3; dx < SIDE - 3; dx++) {
                var line = LakeOutline.line(r, tile, left + dx, top + dz, out);
                if (line == null || line.out >= most) continue;
                int p = dz * SIDE + dx;
                if (line.out >= 0) {
                    line = LakeOutline.at(r, tile, left + dx, top + dz, plan, out);
                    if (line.beyond()) hollow[p] = (short) (line.lake + 1);
                    continue;
                }
                lake[p] = source[p] != 0 ? source[p] : (short) (line.lake + 1);
                if (line.tip) tips[dz] |= 1L << dx;
            }
        }
    }

    // Fit the water fraction, not a binary value at the nearest node. The fractions
    // retain the actual level crossings even where the dry corners are exactly level.
    static final class Contour {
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
            if (length > 0 && longShore(r, tile, x, z, gx / length, gz / length) >= 0) {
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

        static int longShore(FluvialReader r, StoredForm.Tile tile, int x, int z, double nx, double nz) {
            int rx = (int) Math.round(4 * STEP * nx), rz = (int) Math.round(4 * STEP * nz);
            int lake = LakeColumns.lakeAt(r, x - rx, z - rz, tile);
            if (lake < 0) return -1;
            for (int d = -75; d <= 75; d += 150) {
                int u = x - (int) Math.round(nz * d), v = z + (int) Math.round(nx * d);
                if (LakeColumns.lakeAt(r, u - rx, v - rz, tile) != lake || LakeColumns.lakeAt(r, u + rx, v + rz, tile) >= 0) return -1;
            }
            return lake;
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
                double flat = LakeColumns.flatShore(r, tile, x, z);
                half += (4 - 3 * flat) * ShoreCurve.noise(431, x, z, 10);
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

        static short at(LakeBasin b, FluvialReader r, StoredForm.Tile tile, int dx, int dz) {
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
    // influence the bed, so a patch never depends on a shore beyond its halo. The water
    // of a river that runs into the lake is no shore.
    private void distances() {
        for (int p = 0; p < COUNT; p++) {
            distance[p] = lake[p] <= 0 && (spill.entering[p / SIDE] & 1L << (p % SIDE)) == 0 ? 0 : HALO;
        }
        for (int step = 1; step >= -1; step -= 2) {
            for (int i = SIDE + 1; i < COUNT - SIDE - 1; i++) {
                int p = step > 0 ? i : COUNT - 1 - i;
                if (distance[p] == 0) continue;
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

    // A forced inlet retains the surveyed opening, including its bed.
    double shelf(int p, double level, double bed) {
        return shelf(null, null, 0, 0, p, level, bed);
    }

    double shelf(FluvialReader r, StoredForm.Tile tile, int x, int z, int p, double level, double bed) {
        double d = surface == null ? depth(p) : surface.depth[p];
        surveyedBed = bed;
        double shelf = d >= 0 ? grade(d, level, bed) : bed;
        return r != null && r.rp.softWaters ? relief(r, tile, x, z, p, level, shelf) : shelf;
    }

    /** The bed, raised to the grade of the bank within ten blocks of the shore. */
    static double grade(double d, double level, double bed) {
        double bank = level - 1 - Math.max(0, d - 1) * BANK_GRADE;
        return bed + Math.max(0, bank - bed) * Planform.smooth((TOE - d) / 6);
    }

    /** Humps belong to loose ground alone, the cover of a fan and the mud before a river. The rest of the floor is the hill's own. */
    double openRelief(int x, int z, double level, LakeOutline line, double bed) {
        double fan = 0.5 * fanCover;
        double loose = (1 - line.open) * line.loose() * (1 - fan) + line.open * fan;
        double d = line.depth();
        if (loose == 0 || d >= 0 && d <= FIRST_WET) return bed;
        if (shallows == null) shallows = new LakeShallows();
        return bed + loose * shallows.relief(x, z, level, d, bed);
    }

    // Work on the finished wet bed. A fan can expose a bar even on a deep survey.
    double relief(FluvialReader r, StoredForm.Tile tile, int x, int z, int p, double level, double shelf) {
        double d = surface == null ? depth(p) : surface.depth[p];
        if (d >= 0 && d <= FIRST_WET) return shelf;
        if (joined(p) || (surface == null ? spill.marked(p) : surface.outlet[p] != -1)) return shelf;
        if (d > FIRST_WET && d < TOE && fanCover == 0) {
            double grade = descent(d, level, surveyedBed, shelf);
            if (grade != shelf && LakeShallows.inside(r, tile, x, z)) {
                shelf += (grade - shelf) * LakeEnds.shelfRoom(r, x, z, level) * away;
            }
        }
        if (shallows == null) shallows = new LakeShallows();
        double floor = shallows.floor(r, tile, x, z, level, d, shelf, away);
        return fanCover == 0 ? floor : shelf + (floor - shelf) * (1 - 0.5 * fanCover);
    }

    // On a bank that can descend to the survey in two blocks per face, share
    // the descent over the whole submerged run. Keep the first wet block,
    // the surveyed toe, and the shorter shelf against a submerged cliff.
    static double descent(double d, double level, double bed, double shelf) {
        double excess = level - bed - (1 + (TOE - 1) * BANK_GRADE);
        if (excess <= 0 || excess >= 14) return shelf;
        double t = (d - FIRST_WET) / (TOE - FIRST_WET);
        // Spend the extra drop early. Its slope must vanish at the toe,
        // where each step already takes the full change of the surveyed bed.
        double drop = excess * t * (1.5 - 0.5 * t * t);
        double grade = level - 1 - BANK_GRADE * (d - 1) - drop;
        double weight = Planform.smooth(excess / 4) * Planform.smooth((14 - excess) / 5);
        return shelf + weight * (grade - shelf);
    }
}
