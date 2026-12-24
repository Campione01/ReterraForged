package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Domain;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLeaves.arrayBytes;

/** Solve-local multiresolution routing over the admitted material lattice and native column census. */
final class RegularGrid {
    final ErosionState st;
    final EpochDrainage material;
    final AdaptiveEpochInput input;
    final SolveControl control;
    final Domain domain;
    final int s, width, height, ox, oz;
    final float[] base;
    final Coverage coverage;
    final long coastalColumns;
    private final boolean originalBase;
    final RegularCensus census;
    final int cells, capacity;
    /** Fixed outlets that take part in the routing. */
    final CellBits pins;
    private int[] destinations;
    private long[] coastalArea;
    private double[] coastalWeight;
    private BitSet current, entry;
    private RowParallel parallel;
    private int workerCount = 1;
    /** Workers of the owning solve for work outside a route, or null for the calling thread. */
    private final RowParallel setup;
    final RegularPoll poll;
    long censusPeak;

    record Metadata(Bounds bounds, Profile profile) {}
    // A rollback needs the last split frontier, never the intermediate geometric arrays.
    void begin() { entry = current; }
    void abort() { current = entry; entry = null; if (work != null) work.mesh.step = 0; }
    void commit() { entry = null; }
    int workers() { return workerCount; }

    private static int boundary(int n, int part, int parts) { return (int) ((long) n * part / parts); }

    // A pause or a lower worker allowance takes effect between two bands.
    private static final int BAND_NODES = 1 << 15;

    // A worker that starts late or loses its processor holds up a few small bands instead of a whole share.
    private static final int BANDS_PER_WORKER = 4;

    /** Coordinator only, on the workers of the route or else of the owning solve. A range of at most {@code BANDS_PER_WORKER}
     *  items per worker gives one task per item, a longer one bands of at most {@code BAND_NODES} items. */
    void forRange(int n, RowParallel.RowTask task) {
        if (n == 0) return;
        control.check();
        int most = workerCount == 1 ? 1 : BANDS_PER_WORKER * workerCount;
        int bands = Math.min(n, Math.max(most, Math.ceilDiv(n, BAND_NODES)));
        (parallel != null ? parallel : setup).forTasks(bands, i -> task.run(boundary(n, i, bands), boundary(n, i + 1, bands)));
        control.check();
    }

    private void prepare(int count, RowParallel.RowTask task) {
        control.check();
        if (setup == null) task.run(0, count);
        else setup.forRows(count, task);
    }

    private static int spacing(ErosionState st) {
        int s = (int) st.lattice.spacing;
        if (s <= 0 || s != st.lattice.spacing || s > Integer.MAX_VALUE / 4) {
            throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "unrepresentable regular spacing " + st.lattice.spacing);
        }
        return s;
    }

    static int width(ErosionState st, AdaptiveEpochInput input) {
        var b = input.domain().bounds();
        return Math.toIntExact(Math.ceilDiv((long) b.x1() - b.x0(), spacing(st)));
    }

    static int height(ErosionState st, AdaptiveEpochInput input) {
        var b = input.domain().bounds();
        return Math.toIntExact(Math.ceilDiv((long) b.z1() - b.z0(), spacing(st)));
    }

    /** Upper bound of the census and its counts while {@code workers} threads build it. */
    static long censusStart(ErosionState st, AdaptiveEpochInput input, int workers) {
        int w = width(st, input), c = Math.multiplyExact(w, height(st, input)), s = spacing(st);
        return 4096L + RegularCensus.buildBytes(w, s, workers) + payloadBound(c, w, s, 0, st.regions);
    }

    long payload() {
        return census.payload() + CellBits.payload(cells) + coastBytes(destinations == null ? 0 : destinations.length, st.regions);
    }

    /** {@link #payload()} before the census is known. */
    static long payloadBound(int cells, int width, int spacing, int destinations, HeapRegions regions) {
        return RegularCensus.bound(cells, width, spacing) + CellBits.payload(cells) + coastBytes(destinations, regions);
    }

    /** Of the three columns with an entry for each support that takes in land beside it. */
    static long coastBytes(int destinations, HeapRegions regions) {
        return regions.bytes(4L * destinations) + 2 * regions.bytes(8L * destinations);
    }

    long masks(int workers) {
        return masks(cells, workers, st.regions);
    }

    // At most six masks at a time: the frontier of the epoch before, of the last commit and of this route, and the marks of
    // one pass with the two copies that merge them.
    static long masks(int cells, int workers, HeapRegions regions) {
        return 6L * (128L + regions.array(8L * Math.ceilDiv(cells, 64))) + 4096L + 4096L * workers
            + RegularAccumulation.scratchBytes(workers);
    }

    RegularGrid(ErosionState st, EpochDrainage material, AdaptiveEpochInput input, SolveControl control) {
        this(st, material, input, control, null, 0L, null);
    }

    /** {@code rows} may be null. The census then stays on the calling thread. */
    RegularGrid(ErosionState st, EpochDrainage material, AdaptiveEpochInput input, SolveControl control, float[] rtf,
                long materialBytes, RowParallel rows) {
        this.st = st;
        this.material = material;
        this.input = input;
        this.control = control;
        setup = rows;
        poll = new RegularPoll(control);
        domain = input.domain();
        s = spacing(st);
        var frame = domain.bounds();
        ox = frame.x0();
        oz = frame.z0();
        width = width(st, input);
        height = height(st, input);
        if (ox != st.epochOriginX || oz != st.epochOriginZ || width > st.lattice.width || height > st.lattice.height) {
            throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "regular frame outside its material lattice " + frame);
        }
        // Uplift has already rescaled z0. Its borrowed RTF column still stores each
        // original land height, and the state tells each fixed outlet's prescribed level.
        base = rtf != null ? rtf : st.initialSurface != null ? st.initialSurface : st.z0;
        originalBase = rtf != null;
        if (base.length != st.lattice.size) throw new IllegalArgumentException("regular base dimension");
        cells = Math.multiplyExact(width, height);
        census = new RegularCensus(width, height, s);
        pins = new CellBits(cells);
        int active;
        if (domain.source() instanceof AdaptiveSamplingRows runs) {
            var counted = RegularCensusRows.count(this, runs, rows);
            coverage = counted.coverage();
            coastalColumns = counted.coastalColumns();
            active = counted.active();
        } else {
            long land = 0, water = 0, other = 0, guard = 0, coast = 0;
            active = 0;
            var tally = census.tally();
            // This source may check the coordinator control or update coastal
            // page caches. Snapshot its immutable counts before entering any worker.
            for (int row = 0; row < height; row++) {
                control.check();
                int band = row / RegularCensus.BAND_ROWS, cell = (row - band * RegularCensus.BAND_ROWS) * width;
                for (int col = 0; col < width; col++) {
                    int p = row * width + col, i = row * st.lattice.width + col;
                    var b = bounds(col, row, col + 1, row + 1);
                    var c = domain.source().coverage(b);
                    if (c.area() != b.area() || st.active(i) && c.owned() == 0) throw invalidSupport(p);
                    tally.add(cell + col, RegularCensus.LAND, c.owned());
                    tally.add(cell + col, RegularCensus.WATER, c.sea());
                    tally.add(cell + col, RegularCensus.OTHER, c.foreign());
                    land += c.owned();
                    water += c.sea();
                    other += c.foreign();
                    guard += c.guard();
                    if (st.active(i)) active++;
                    else {
                        coast += c.owned();
                        if (st.terminal(i) != Terminal.NONE && touchesLand(col, row)) pins.set(p);
                    }
                }
                if (row + 1 == height || (row + 1) % RegularCensus.BAND_ROWS == 0) {
                    census.put(band, tally);
                    tally.clear();
                }
            }
            coverage = new Coverage(land, water, other, guard);
            coastalColumns = coast;
        }
        if (active != st.activeCount || !coverage.equals(domain.source().coverage(frame))) {
            throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "regular census disagrees with the native frame " + frame);
        }
        census.seal();
        censusPeak = payload() + 4096L;
        if (coastalColumns != 0) {
            var attached = RegularCoast.attach(this, materialBytes, rows);
            destinations = attached.destinations();
            coastalArea = attached.area();
            coastalWeight = attached.weight();
        }
        int count = active;
        for (int w = 0; w < pins.words(); w++) {
            if ((w & 255) == 0) control.check();
            count += Long.bitCount(pins.word(w));
        }
        capacity = count;
    }

    int x(int col) { return Math.toIntExact(ox + (long) col * s); }
    int z(int row) { return Math.toIntExact(oz + (long) row * s); }
    private Bounds bounds(int x0, int z0, int x1, int z1) {
        var b = domain.bounds();
        return new Bounds(x(x0), z(z0), x1 == width ? b.x1() : x(x1), z1 == height ? b.z1() : z(z1));
    }

    float baseOutlet(int i) { return originalBase ? st.outletDatum(base, i) : st.z[i]; }
    int controlAt(int p) { return p / width * st.lattice.width + p % width; }

    Refusal invalidSupport(int p) {
        return new Refusal(Reason.UNCERTIFIED_COVERAGE, "invalid regular support " + cell(p));
    }

    boolean touchesLand(int x, int z) {
        for (int d = 0; d < 8; d++) {
            int xx = x + Lattice.DX[d], zz = z + Lattice.DZ[d];
            if (xx >= 0 && zz >= 0 && xx < width && zz < height && st.active(zz * st.lattice.width + xx)) return true;
        }
        return false;
    }

    Bounds cell(int p) {
        int x = p % width, z = p / width;
        return bounds(x, z, x + 1, z + 1);
    }

    // Compact, reusable layout. Pin and root coordinates are material-grid cells,
    // not full-resolution column ordinals. No solver survives via a published leaf.
    static final class Layout {
        final Metadata domain;
        final Coverage coverage;
        final RegularCensus census;
        final int width, depth, ox, oz, s, pitch;
        final long stride;
        final int[] owners, origin;
        // Bits 0 to 4: the shape, 0 for one control, 1 to 4 or 5 to 20 for a square of two or four with the place of its
        // anchor in row order. Bits 5 to 7: 0 for active land, 1 for an inactive control without a terminal, or the sign bit
        // and the ordinal of the terminal less one.
        private final byte[] kind;
        private static final int SHAPE = 31, INACTIVE = 32, FIXED = 128;
        private static final int PAIR = 1, QUAD = 5, SHAPES = 21;
        // Offset of the anchor from the first control of each shape, and of a lattice row beyond the frame.
        private final int[] shift = new int[SHAPES];
        private final int skew;
        // Columns of the solve that never change: height and runoff of active land, level of the fixed outlets.
        private final float[] base, outlets, runoff;
        // Level of every sea outlet, or NaN when outlets has it. The borrowed terrain has the sea floor there.
        private final float sea;
        // Per band of one support: its first node, and its supports or CHANGED once it holds one that has to be split.
        private final int[] counts, visits;
        private static final int CHANGED = -1;
        // Null while no epoch needs a coarser step.
        private int[] pairRoots, quadRoots;
        private final HeapRegions regions;
        private static final Terminal[] TYPES = Terminal.values();
        private static final int EMPTY = -1, SPLIT = -2;
        int step, samples, n;
        RegularGrid grid;

        Layout(RegularGrid g) {
            domain = new Metadata(g.domain.bounds(), g.domain.profile());
            coverage = g.coverage;
            census = g.census;
            ox = g.ox;
            oz = g.oz;
            s = g.s;
            pitch = g.st.lattice.width;
            width = g.width;
            depth = g.height;
            stride = Math.max(128L, 4L * s + 1);
            regions = g.st.regions;
            owners = new int[g.cells];
            Arrays.fill(owners, -1);
            origin = new int[g.capacity];
            kind = new byte[g.capacity];
            for (int k = 0; k < SHAPES - PAIR; k++) {
                int side = k < QUAD - PAIR ? 2 : 4, at = side == 2 ? k : k - (QUAD - PAIR);
                shift[PAIR + k] = at / side * pitch + at % side;
            }
            skew = pitch - width;
            base = g.base;
            outlets = g.originalBase ? g.base : g.st.z;
            sea = g.originalBase && g.base == g.st.borrowedTerrain() ? (float) g.st.seaLevel : Float.NaN;
            runoff = g.st.runoff;
            counts = new int[depth];
            visits = new int[depth];
            grid = g;
            prepareRoots();
            grid = null;
        }

        private void prepareRoots() {
            pairRoots = new int[roots(width, depth, 2)];
            quadRoots = new int[roots(width, depth, 4)];
            prepareRoots(pairRoots, 2);
            prepareRoots(quadRoots, 4);
        }

        void releaseRoots() { pairRoots = quadRoots = null; }

        /** Bytes that a layout of this step must allocate again. */
        long missingRootBytes(int scale) {
            return scale == s || pairRoots != null ? 0 : rootBytes(width, depth, regions);
        }

        private static long rootBytes(int width, int depth, HeapRegions regions) {
            return regions.bytes(4L * roots(width, depth, 2)) + regions.bytes(4L * roots(width, depth, 4));
        }

        private static int roots(int w, int h, int d) {
            return Math.multiplyExact(Math.ceilDiv(w, d), Math.ceilDiv(h, d));
        }

        // Original minima, terminal contacts and immutable coverage survive all
        // epochs. Dynamic requests can only split one of these supports further.
        private void prepareRoots(int[] roots, int span) {
            int across = Math.ceilDiv(width, span);
            grid.prepare(Math.ceilDiv(depth, span), (lo, hi) -> {
                for (int row = lo; row < hi; row++) {
                    grid.poll.check();
                    for (int col = 0; col < across; col++) roots[row * across + col] = root(col * span, row * span, span);
                }
            });
        }

        private int root(int x0, int z0, int span) {
            int x1 = Math.min(width, x0 + span), z1 = Math.min(depth, z0 + span);
            long land = 0;
            int pin = EMPTY, active = 0, best = -1;
            float low = Float.POSITIVE_INFINITY;
            for (int z = z0; z < z1; z++) {
                for (int x = x0; x < x1; x++) {
                    int p = z * width + x, i = z * pitch + x;
                    land += census.land(p);
                    if (grid.st.active(i)) {
                        active++;
                        if (grid.base[i] < low) {
                            best = i;
                            low = grid.base[i];
                        }
                    }
                    if (grid.pins.get(p)) pin = pin == EMPTY ? i : SPLIT;
                }
            }
            boolean mixed = land != 0 && (land != (long) span * s * span * s || active != span * span);
            return mixed ? SPLIT : active == 0 ? pin : best;
        }

        /**
         * Lays out the supports of {@code scale} blocks around the required controls. {@code partly} takes over every band without a
         * support marked by {@link #change} from the layout before, which had the same scale and fewer required controls.
         */
        void rebuild(int scale, BitSet required, boolean partly) {
            // A layout that a failure leaves unfinished is never taken over.
            step = 0;
            if (missingRootBytes(scale) != 0) prepareRoots();
            int span = scale / s, bands = Math.ceilDiv(depth, span), kept = 0;
            int at = 0;
            if (partly) {
                while (kept < bands && visits[kept] != CHANGED) kept++;
                at = kept < bands ? counts[kept] : n;
                for (int b = kept; b < bands; b++) counts[b] = (b + 1 < bands ? counts[b + 1] : n) - counts[b];
            }
            int first = kept;
            grid.forRange(bands - first, (lo, hi) -> {
                for (int band = first + lo; band < first + hi; band++) {
                    if (partly && visits[band] != CHANGED) continue;
                    visits[band] = 0;
                    int count = 0;
                    for (int x = 0; x < width; x += span) {
                        if ((x & 1023) == 0) grid.poll.check();
                        count = place(band, x, band * span, span, required, count, false);
                    }
                    counts[band] = count;
                }
            });
            long seen = 0;
            for (int b = 0; b < bands; b++) {
                if ((b & 16383) == 0) grid.control.check();
                seen += visits[b];
                if (b < first) continue;
                int count = counts[b];
                counts[b] = at;
                at += count;
            }
            n = at;
            if (seen > grid.domain.nodeLimit()) throw new Refusal(Reason.NODE_LIMIT, "regular supports " + seen);
            samples = (int) seen;
            grid.forRange(bands - first, (lo, hi) -> {
                for (int b = first + lo; b < first + hi; b++) {
                    int next = counts[b];
                    for (int x = 0; x < width; x += span) {
                        if ((x & 1023) == 0) grid.poll.check();
                        next = place(b, x, b * span, span, required, next, true);
                    }
                }
            });
            step = scale;
        }

        /** Has the next layout place the band of support {@code i} again. Any worker. */
        void change(int i) { visits[origin[i] / width / (step / s)] = CHANGED; }

        private boolean holds(BitSet required, int i) {
            int span = span(i), x = origin[i] % width, z = origin[i] / width, x1 = Math.min(width, x + span);
            for (int row = z; row < Math.min(depth, z + span); row++) {
                if (marked(required, row * width + x, row * width + x1)) return true;
            }
            return false;
        }

        static boolean marked(BitSet required, int from, int end) {
            // A support row has at most four controls. Never search past that row.
            for (int i = from; i < end; i++) if (required.get(i)) return true;
            return false;
        }

        private int place(int band, int x, int z, int span, BitSet required, int at, boolean write) {
            if (x >= width || z >= depth) return at;
            if (!write) visits[band]++;
            int p = z * width + x, i = z * pitch + x;
            int x1 = Math.min(width, x + span), z1 = Math.min(depth, z + span);
            if (span == 1) {
                if (!grid.st.active(i) && !grid.pins.get(p)) {
                    if (write) owners[p] = -1;
                    return at;
                }
            } else {
                int[] roots = span == 2 ? pairRoots : quadRoots;
                i = roots[z / span * Math.ceilDiv(width, span) + x / span];
                boolean cut = i == SPLIT;
                for (int row = z; row < z1 && !cut; row++) {
                    cut = marked(required, row * width + x, row * width + x1);
                }
                if (cut) {
                    int h = span / 2;
                    at = place(band, x, z, h, required, at, write);
                    at = place(band, x + h, z, h, required, at, write);
                    at = place(band, x, z + h, h, required, at, write);
                    return place(band, x + h, z + h, h, required, at, write);
                }
                if (write) for (int row = z; row < z1; row++)
                    Arrays.fill(owners, row * width + x, row * width + x1, i == EMPTY ? -1 : at);
                if (i == EMPTY) return at;
            }
            if (!write) return at + 1;
            if (span == 1) owners[p] = at;
            origin[at] = p;
            int shape = span == 1 ? 0 : (span == 2 ? PAIR : QUAD) + (i / pitch - z) * span + i % pitch - x;
            if (!grid.st.active(i)) {
                int terminal = grid.st.terminal(i).ordinal();
                shape |= terminal == 0 ? INACTIVE : FIXED | terminal - 1 << 5;
            }
            kind[at] = (byte) shape;
            return at + 1;
        }

        int span(int i) {
            int shape = kind[i] & SHAPE;
            return shape == 0 ? 1 : shape < QUAD ? 2 : 4;
        }

        /** Lattice node whose height and terminal stand for the support. */
        int anchor(int i) {
            int p = origin[i], shape = kind[i] & SHAPE;
            if (skew != 0) p += p / width * skew;
            return shape == 0 ? p : p + shift[shape];
        }

        /** Base height of active land, the prescribed level at a fixed outlet. */
        private float raw(int i) {
            if ((kind[i] & ~SHAPE) == 0) return base[anchor(i)];
            return !Float.isNaN(sea) && terminal(i) == Terminal.SEA ? sea : outlets[anchor(i)];
        }

        /** Mean runoff of the controls of active land, 0 elsewhere. */
        double rain(int i) {
            if ((kind[i] & ~SHAPE) != 0) return 0;
            int span = span(i);
            if (span == 1) return runoff[anchor(i)];
            int x = origin[i] % width, z = origin[i] / width, x1 = Math.min(width, x + span), z1 = Math.min(depth, z + span);
            double sum = 0;
            for (int row = z; row < z1; row++) for (int col = x; col < x1; col++) sum += runoff[row * pitch + col];
            return sum / (span * span);
        }

        boolean owned(int i) { return kind[i] >= 0; }
        Terminal terminal(int i) { return owned(i) ? Terminal.NONE : TYPES[(kind[i] >>> 5 & 3) + 1]; }
        long land(int i) {
            if (!owned(i)) return 0;
            int span = span(i);
            return span == 1 ? census.land(origin[i]) : (long) span * s * span * s;
        }
        int x(int i) { return ox + anchor(i) % pitch * s; }
        int z(int i) { return oz + anchor(i) / pitch * s; }
        long key(int i) { return origin[i] * stride + (long) span(i) * s; }
        int slot(long k) {
            if (k < 0 || k / stride >= owners.length) return -1;
            int i = owners[(int) (k / stride)];
            return i >= 0 && key(i) == k ? i : -1;
        }

        boolean crosses(int a, int b) {
            if (span(a) != span(b)) return true;
            int step = span(a) * s;
            var profile = domain.profile();
            int side = step == 1 ? profile.thalweg() : step == profile.thalweg() ? profile.middle() : profile.coarse();
            return Math.floorDiv(ox + origin[a] % width * s, side) != Math.floorDiv(ox + origin[b] % width * s, side)
                || Math.floorDiv(oz + origin[a] / width * s, side) != Math.floorDiv(oz + origin[b] / width * s, side);
        }

        Bounds box(int i) {
            int step = span(i) * s;
            int x = ox + origin[i] % width * s, z = oz + origin[i] / width * s;
            var frame = domain.bounds();
            return new Bounds(x, z, (int) Math.min((long) x + step, frame.x1()),
                (int) Math.min((long) z + step, frame.z1()));
        }

        Leaf leaf(int i) {
            int span = span(i), step = span * s, x = origin[i] % width, z = origin[i] / width;
            var box = box(i);
            long own = 0, sea = 0, other = 0;
            for (int row = z; row < Math.min(depth, z + span); row++) {
                for (int col = x; col < Math.min(width, x + span); col++) {
                    int p = row * width + col;
                    own += census.land(p);
                    sea += census.water(p);
                    other += census.other(p);
                }
            }
            Terminal terminal = terminal(i);
            Kind siteKind = switch (terminal) {
                case NONE -> Kind.OWNED;
                case SEA -> Kind.SEA;
                case FOREIGN_FIXED, UNOWNED_FIXED -> Kind.FOREIGN;
                case AUTHORIZED_PARTITION -> Kind.GUARD;
            };
            var c = new Coverage(own, sea, other, box.area() - own - sea - other);
            if (!owned(i) && own != 0) {
                box = new Bounds(x(i), z(i), x(i) + 1, z(i) + 1);
                c = new Coverage(0, siteKind == Kind.SEA ? 1 : 0, siteKind == Kind.FOREIGN ? 1 : 0, siteKind == Kind.GUARD ? 1 : 0);
            }
            var site = new AdaptiveDrainage.Site(x(i), z(i), new AdaptiveDrainage.Sample(raw(i), rain(i)),
                siteKind, terminal, owned(i) ? Round6Contracts.NO_KEY : anchor(i));
            return new Leaf(box, step, c, site);
        }

        static long bytes(int cells, int nodes, int width, int depth, HeapRegions regions) {
            return regions.bytes(4L * cells) + regions.bytes(4L * nodes) + regions.bytes(nodes) + 8L * depth + rootBytes(width, depth, regions);
        }
        long retainedPayloadBytes() { return bytes(owners.length, origin.length, width, depth, regions) - missingRootBytes(4 * s); }
    }

    private void mark(CellBits required, Layout mesh, int i) {
        int span = mesh.span(i), first = mesh.origin[i];
        if (span == 1) {
            required.set(first);
            return;
        }
        int w = Math.min(span, width - first % width), h = Math.min(span, height - first / width);
        for (int r = 0; r < h; r++) for (int c = 0; c < w; c++) required.set(first + r * width + c);
    }

    private boolean protectedControl(int i) {
        return st.lakeId.get(i) >= 0 || st.corridor != null && st.corridor[i] != 0
            || st.floorRecord != null && st.floorRecord.step(i) != 0;
    }

    private void retainControls(BitSet required) {
        int w = st.lattice.width;
        long[] words = new long[Math.ceilDiv(cells, 64)];
        forRange(words.length, (lo, hi) -> {
            for (int k = lo; k < hi; k++) {
                if ((k & 255) == 0) poll.check();
                long bits = 0;
                int end = (int) Math.min(cells, (k + 1L) * 64);
                for (int p = k * 64; p < end; p++) {
                    int x = p % width, z = p / width, i = z * w + x;
                    boolean right = x + 1 < w, bottom = z + 1 < st.lattice.height;
                    if (protectedControl(i) || right && protectedControl(i + 1)
                            || bottom && (protectedControl(i + w) || right && protectedControl(i + w + 1))) {
                        bits |= 1L << (p & 63);
                    }
                }
                words[k] = bits;
            }
        });
        required.or(BitSet.valueOf(words));
        for (int lake = 0; lake < st.lakeCount; lake++) {
            if ((lake & 4095) == 0) control.check();
            int i = st.lakeOutlet[lake];
            if (i < 0) continue;
            int x = i % w, z = i / w;
            for (int row = Math.max(0, z - 1); row <= z && row < height; row++) {
                required.set(row * width + Math.max(0, x - 1), row * width + Math.min(width, x + 1));
            }
        }
    }

    /**
     * True if a support of more than one control holds a required one. The next layout then places its band again. With
     * {@code invalidate} the faces on and around the support are dropped as well.
     */
    boolean needsSplit(Layout mesh, BitSet required, boolean invalidate) {
        if (mesh.step == s) return false;
        var split = new AtomicBoolean();
        forRange(mesh.n, (lo, hi) -> {
            boolean found = false;
            for (int i = lo; i < hi; i++) {
                if ((i & 4095) == 0) poll.check();
                if (mesh.span(i) == 1 || !mesh.holds(required, i)) continue;
                found = true;
                mesh.change(i);
                if (invalidate) work.faces.invalidate(i);
            }
            if (found) split.set(true);
        });
        return split.get();
    }

    private boolean refined;
    boolean refined() { return refined; }

    private void refine(RegularFlow f, BitSet required) {
        refined = true;
        var requests = new CellBits(cells);
        forRange(f.n, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                if ((i & 4095) == 0) poll.check();
                int j = f.recv[i];
                if (j < 0) continue;
                if (f.weight[i] >= input.channelArea() || incompatibleTurn(f, i, j)) {
                    mark(requests, f.mesh, i);
                    mark(requests, f.mesh, j);
                }
            }
        });
        requests.addTo(required);
    }

    // Resolve a coarse port with no forward component on an otherwise
    // admissible material descent before allowing it to affect the projection.
    private boolean incompatibleTurn(RegularFlow f, int i, int j) {
        if (!f.owned(j)) return false;
        if (f.mesh.span(i) == 1 && f.mesh.span(j) == 1 || !f.mesh.crosses(i, j)) return false;
        long pair = f.grid.pair(i, j);
        int u = (int) (pair >>> 32), v = (int) pair;
        int r = material.receiver(u);
        if (r < 0 || r == v || !(material.spill(r) < material.spill(u))
                || !(material.spill(v) < material.spill(u)) || !(st.z[v] < st.z[u])) return false;
        if (AdaptiveMaterialRouting.locked(st, u) || AdaptiveMaterialRouting.locked(st, r)
                || AdaptiveMaterialRouting.locked(st, v) || material.basinKey(v) != material.basinKey(r)) return false;
        int w = st.lattice.width;
        return (v % w - u % w) * (r % w - u % w) + (v / w - u / w) * (r / w - u / w) <= 0;
    }

    RegularFlow.Storage work;

    /**
     * Adds the coastal land of the nodes from {@code lo} to {@code hi}, which are whole rows of the widest support. Any worker.
     * Returns the first destination without a node, or -1 if there is none.
     */
    int addCoast(RegularFlow flow, int lo, int hi) {
        if (destinations == null || lo == hi) return -1;
        var mesh = flow.mesh;
        // The destinations are cells in row order, and so are the strips of a layout.
        int strip = width * (mesh.step / s), from = mesh.origin[lo] / strip * strip;
        int end = hi == flow.n ? cells : mesh.origin[hi] / strip * strip, k = Arrays.binarySearch(destinations, lo == 0 ? 0 : from);
        for (k = k < 0 ? ~k : k; k < destinations.length && destinations[k] < end; k++) {
            if ((k & 4095) == 0) poll.check();
            int i = mesh.owners[destinations[k]];
            if (i < 0) return destinations[k];
            flow.area[i] += coastalArea[k];
            flow.weight[i] += coastalWeight[k];
        }
        return -1;
    }

    // The support grows with the distance to the last epoch.
    private static final int LAST_QUAD_EPOCH = 12, LAST_PAIR_EPOCH = 20;

    /** Coarsest support of an epoch in blocks. */
    int step(int epoch) { return epoch <= LAST_QUAD_EPOCH ? 4 * s : epoch <= LAST_PAIR_EPOCH ? 2 * s : s; }

    RegularFlow route(EpochKey key, boolean base, RowParallel workers) {
        if (parallel != null) throw new IllegalStateException("nested regular route");
        parallel = Objects.requireNonNull(workers);
        workerCount = Math.max(1, workers.threads());
        try {
            control.check();
            int e = key.epoch();
            int step = step(e);
            BitSet exact = new BitSet(cells);
            if (!base && current != null) exact.or(current);
            if (!base && step > s) retainControls(exact);
            Layout mesh = work.mesh;
            mesh.grid = this;
            if (step == s) mesh.releaseRoots();
            work.restore(st.epochColumns);
            work.faces.bind(this, base);
            boolean partly = mesh.step == step && needsSplit(mesh, exact, false), build = partly || mesh.step != step;
            int rounds = 0, builds = 0;
            long vertices = 0, reused = 0, pending = 0, global = 0;
            while (true) {
                EvolutionMetrics.mark(workers, "routing");
                if (build) {
                    mesh.rebuild(step, exact, partly);
                    builds++;
                }
                var flow = new RegularFlow(key, work);
                flow.flood(workers);
                rounds++;
                vertices += flow.n;
                reused += flow.reused;
                pending += flow.unresolved;
                global += flow.global;
                if (step > s && !base) {
                    EvolutionMetrics.mark(workers, "refinement");
                    refine(flow, exact);
                    if (needsSplit(mesh, exact, true)) {
                        build = partly = true;
                        continue;
                    }
                    if (e == LAST_PAIR_EPOCH) {
                        step = s;
                        build = true;
                        partly = false;
                        Arrays.fill(work.faces.hint, Integer.MIN_VALUE);
                        continue;
                    }
                }
                EvolutionMetrics.mark(workers, "enginePorts");
                flow.interfaces();
                control.check();
                current = exact;
                if (Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
                    System.err.println("RTF_REGULAR epoch=" + e + " rounds=" + rounds + " layouts=" + builds
                        + " vertices=" + vertices + " reused=" + reused + " pending=" + pending + " global=" + global
                        + " final=" + flow.n + " ports=" + flow.portCount + " arena=" + work.payload());
                }
                return flow;
            }
        } finally {
            work.mesh.grid = null;
            parallel = null;
        }
    }
}
