package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.LinkedHashMap;
import java.util.List;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.DeltaColumns.*;

/** Resolve the shared shore after the river and all delta and estuary windows have been drawn. */
final class MouthFloor {
    /** How far around a cell with columns of a mouth the floor is graded, blocks, and how far at most before deep water. */
    private static final int PAD = CELL, FARTHEST = 4 * CELL;
    private static final short INLAND = 1, OFFSHORE = 2;
    private static final byte FIXED = 10;
    private static final byte DRY = 1, FLAT = 2, ISLAND = 3, WATER = 4, RIVER = 5, FLOW = 6, POOL = 7, HIGH = 8;
    /** Zones: water that belongs to the open sea, and columns that the mouth has written or whose river bed it goes on from. */
    private static final byte OPEN_SEA = 3, OWN = 4, MORE = 5;
    private static final int UNITS = MouthCones.UNITS;
    /** Depth of a bank that two waters have worn through, blocks. */
    private static final double WORN = .75;
    private final LinkedHashMap<Long, Box> boxes = new LinkedHashMap<>();
    private final HydrologyInput in;
    private final int seaTop;
    private final FluvialReader reader;
    private final Builder columns;
    private final DeltaMouths mouths;
    private final Q4PlacementGate.RillIndex kept;
    private final BlockSample sample = new BlockSample();

    private MouthFloor(HydrologyInput in, FluvialReader reader, Builder columns,
                       DeltaMouths mouths, Q4PlacementGate.RillIndex kept) {
        this.in = in;
        this.seaTop = DeltaColumns.seaTop(in.seaLevel);
        this.reader = reader;
        this.columns = columns;
        this.mouths = mouths;
        this.kept = kept;
    }

    static void finish(HydrologyInput in, FluvialReader reader, Builder columns, DeltaMouths mouths,
                       Q4PlacementGate.RillIndex kept, RiverDeltas.Account account) {
        finish(in, reader, columns, mouths, kept, account, null);
    }

    static void finish(HydrologyInput in, FluvialReader reader, Builder columns, DeltaMouths mouths,
                       Q4PlacementGate.RillIndex kept, RiverDeltas.Account account, RowParallel workers) {
        finish(in, reader, columns, mouths, kept, account, workers, List.of());
    }

    static void finish(HydrologyInput in, FluvialReader reader, Builder columns, DeltaMouths mouths,
                       Q4PlacementGate.RillIndex kept, RiverDeltas.Account account, RowParallel workers, List<DeltaFairway> fairways) {
        var plan = new MouthFloor(in, reader, columns, mouths, kept);
        columns.mouths(plan);
        for (var path : fairways) {
            var box = plan.boxes.get((long) path.mx << 32 | path.mz & 0xffffffffL);
            if (box != null) box.fairway = path;
        }
        var source = workers != null && in.blockBase != null && in.blockBase.source() instanceof RiverDeltas.ParallelSeaFloor sea
            ? sea : null;
        int lanes = source == null ? 0 : workers.threads();
        var regions = ErosionSolver.regions(in.control);
        Survey[] surveys = null;
        long retained = 0;
        for (var box : plan.boxes.values()) {
            in.control.check();
            if (!box.traced) box.tongue = MouthTongue.at(reader, box.mx, box.mz, in.network.seed);
            if (box.tongue != null) {
                box.include(box.tongue.left, box.tongue.top);
                box.include(box.tongue.right, box.tongue.bottom);
            }
            int size = box.width() * box.height();
            long scratch = 2048L + MouthBed.BYTES + 288L * plan.boxes.size() + 3 * regions.array(size) + 2 * regions.array(2L * size)
                + MouthCones.bytes(size, regions) + regions.array(8L * (size / COLUMNS));
            scratch += regions.array(box.height());
            if (box.fairway != null) scratch += 2 * regions.array(size) + box.fairway.workBytes();
            if (lanes > 0) scratch += Survey.bytes(lanes, size);
            long extra = (long) size / COLUMNS * (AdaptiveLeaves.arrayBytes(2L * COLUMNS) + 96);
            if (account != null) account.take(kept.bytes() + columns.bytes() + scratch + extra + retained);
            if (lanes > 0 && surveys == null) {
                surveys = new Survey[lanes];
                for (int i = 0; i < lanes; i++) surveys[i] = new Survey(source.pointSampler());
            }
            retained += plan.new Floor(box).finish(workers, surveys, account, scratch + extra + retained);
        }
        for (var path : fairways) path.open(columns);
    }

    void include(int mx, int mz, double apron, boolean traced, boolean turned, int x, int z) {
        long key = (long) mx << 32 | mz & 0xffffffffL;
        var box = boxes.computeIfAbsent(key, k -> new Box(mx, mz));
        box.include(x, z);
        box.traced |= traced;
        box.turned |= turned;
        box.apron = Math.max(box.apron, apron);
    }

    /** So many blocks around this cell a floor that falls one block for each block out can need before it meets the sea floor. */
    private int wayDown(int x, int z) {
        double shallow = Double.POSITIVE_INFINITY;
        for (short code : columns.cell(x, z)) {
            if (code != 0) shallow = Math.min(shallow, flat(DeltaColumns.kind(code)) ? 1 : Math.max(1, -aboveSea(code)));
        }
        int way = PAD;
        while (way < FARTHEST && deeper(x + CELL / 2, z + CELL / 2, way, shallow)) way += CELL;
        return way;
    }

    /** The lattice gives the initial reach. The placement survey decides where the grade continues. */
    private boolean deeper(int x, int z, int way, double shallow) {
        int out = CELL / 2 + way;
        for (int d = 0; d < 8; d++) {
            int dx = Lattice.DX[d], dz = Lattice.DZ[d];
            if (in.seaLevel - MouthPlan.base(in, x + out * dx, z + out * dz) > shallow + way * Math.hypot(dx, dz)) return true;
        }
        return false;
    }

    private static final class Box {
        final int mx, mz;
        MouthTongue tongue;
        DeltaFairway fairway;
        boolean traced, turned;
        double apron;
        int left = Integer.MAX_VALUE, top = Integer.MAX_VALUE;
        int right = Integer.MIN_VALUE, bottom = Integer.MIN_VALUE;

        Box(int mx, int mz) { this.mx = mx; this.mz = mz; }
        // Reserve the full reach before taking the memory grant. Only active cells are sampled.
        void include(int x, int z) {
            left = Math.min(left, x - FARTHEST);
            top = Math.min(top, z - FARTHEST);
            right = Math.max(right, x + CELL + FARTHEST);
            bottom = Math.max(bottom, z + CELL + FARTHEST);
        }
        int width() { return right - left; }
        int height() { return bottom - top; }
    }

    // A lane owns its terrain batch and all reader scratch. Each task covers whole delta cells.
    private static final class Survey {
        static final int BATCH = 256, SLICE = 8 * BATCH;
        final RiverDeltas.ShoreColumns source;
        final int[] x = new int[BATCH], z = new int[BATCH], at = new int[BATCH];
        final float[] base = new float[BATCH];
        final BlockSample sample = new BlockSample();
        final MouthBed relief = new MouthBed();

        Survey(RiverDeltas.ShoreColumns source) { this.source = source; }

        static long bytes(int lanes, int size) {
            // The placement reader can also encounter an inlet with a lake patch and its spill mask.
            long lane = HeightColumns.SCRATCH_BYTES + MouthBed.BYTES + (128L << 10) + 4 * AdaptiveLeaves.arrayBytes(4L * BATCH);
            return AdaptiveLeaves.arrayBytes(8L * lanes) + lanes * lane + RiverWork.bytes(Math.ceilDiv(size, SLICE));
        }

        void read(Floor floor, int first, boolean extending) {
            int count = 0;
            short owner = 0;
            // The box and slice are both whole numbers of 16 by 16 cells.
            // Finish each cell before leaving its bank stations and height page.
            int across = floor.stride / CELL;
            int stop = Math.min(first + SLICE, floor.size) / COLUMNS;
            for (int cell = first / COLUMNS; cell < stop; cell++) {
                int left = cell % across * CELL, top = cell / across * CELL;
                for (int row = top; row < top + CELL; row++) {
                    int i = row * floor.stride + left;
                    for (int col = left; col < left + CELL; col++, i++) {
                        short next = floor.original[i];
                        if (next == 0 || extending && floor.zone[i] != MORE && floor.zone[i] != 0) continue;
                        if (count == BATCH || count > 0 && next != owner) {
                            flush(floor, count, owner);
                            count = 0;
                        }
                        owner = next;
                        at[count] = i;
                        x[count] = floor.box.left + col;
                        z[count++] = floor.box.top + row;
                    }
                }
            }
            if (count != 0) flush(floor, count, owner);
        }

        private void flush(Floor floor, int count, short owner) {
            if (owner == OFFSHORE) source.seaHeights(x, z, count, base);
            else source.heights(x, z, count, base);
            for (int i = 0; i < count; i++) {
                floor.original[at[i]] = 0;
                floor.read(at[i], x[i], z[i], base[i], sample, relief);
            }
        }
    }

    private final class Floor {
        final Box box;
        final int stride, size;
        final byte[] zone;
        /** Whole blocks of water over a column, 0 where it is dry. */
        byte[] kind, depth;
        boolean reference;
        /** The same depth in {@link #UNITS} of a block. */
        final short[] bed;
        final short[] original;
        final MouthCones cones;
        final MouthBed relief = new MouthBed();
        /** Lines in which a bank may have become thin. */
        final boolean[] thinned;
        final short[][] cells;

        Floor(Box box) {
            this.box = box;
            stride = box.width();
            size = stride * box.height();
            kind = new byte[size];
            depth = new byte[size];
            bed = new short[size];
            original = new short[size];
            zone = new byte[size];
            cones = new MouthCones(stride, size);
            thinned = new boolean[box.height()];
            cells = new short[size / COLUMNS][];
        }

        long finish(RowParallel workers, Survey[] surveys, RiverDeltas.Account account, long held) {
            // Read across cell boundaries, including the original wet channel inside the flare.
            lookupCells();
            for (int z = box.top + FARTHEST; z < box.bottom - FARTHEST; z += CELL) {
                for (int x = box.left + FARTHEST; x < box.right - FARTHEST; x += CELL) {
                    boolean shore = cells[cell(x - box.left, z - box.top)] != null;
                    if (!shore && (box.tongue == null || !box.tongue.touches(x, z))) continue;
                    int around = shore ? wayDown(x, z) : PAD;
                    int first = Math.max(box.left, x - around), last = Math.min(box.right, x + CELL + around);
                    for (int row = Math.max(box.top, z - around); row < Math.min(box.bottom, z + CELL + around); row++) {
                        int off = (row - box.top) * stride - box.left;
                        for (int col = first; col < last; col++) {
                            boolean core = shore && row >= z - 2 && row < z + CELL + 2 && col >= x - 2 && col < x + CELL + 2;
                            if (core || zone[off + col] == 0) zone[off + col] = (byte) (core ? 2 : 1);
                        }
                    }
                }
            }
            survey(workers, surveys, false);
            byte[] unshifted = fringe();
            contacts();
            grade(workers, surveys);
            for (int i = 0; i < size; i++) {
                if (original[i] == 0) continue;
                int x = box.left + i % stride, z = box.top + i / stride;
                int sort = kind[i] == FLOW ? ARM : kind[i] == POOL || DeltaColumns.kind(code(i)) == OPEN ? OPEN : LAND;
                columns.extend(x, z, encode(sort, above(bed[i])), box.mx, box.mz);
            }
            if (reader.rp.softWaters && box.apron > 0) slope();
            if (unshifted == null) return 0;
            return box.fairway.measure(box.left, box.top, stride, unshifted, depth,
                bytes -> account.take(kept.bytes() + columns.bytes() + held + bytes));
        }

        /** Height against the sea of a column that lies so many {@link #UNITS} deep. */
        private double above(int units) {
            // A level that lost a bit on its way through the header would take a whole depth one block lower.
            if (units % UNITS == 0 && in.seaLevel < seaTop) units--;
            return seaTop - in.seaLevel - (double) units / UNITS;
        }

        // Once grading is done, original holds the bed of the shelf.
        private void slope() {
            System.arraycopy(bed, 0, original, 0, size);
            cones.none();
            for (int i = stride + 1; i < size - stride - 1; i++) {
                if (kind[i] == WATER && zone[i] != 0 && interior(i)
                    && (shore(i - 1) || shore(i + 1) || shore(i - stride) || shore(i + stride))) cones.take(i, i);
            }
            measure(WATER, MouthSlope.LONGEST * UNITS);
            reachOfTheSea();
            for (int i = stride + 1; i < size - stride - 1; i++) {
                int first = cones.source(i);
                if (first < 0 || bed[i] <= UNITS || zone[i] != OPEN_SEA) continue;
                int x = box.left + i % stride, z = box.top + i / stride;
                double noise = MouthFans.noise(in.network.seed, x, z), grade = (double) bed[i] / UNITS;
                double target = MouthSlope.depth(grade, box.apron, (double) cones.away(i, first) / UNITS, noise);
                double weight = pin(i - 1) || pin(i + 1) || pin(i - stride) || pin(i + stride) ? .5 : 1;
                original[i] = (short) Math.round(UNITS * (grade + weight * (target - grade)));
            }
            MouthSlope.limit(original, bed, cones, stride);
            for (int i = 0; i < size; i++) {
                if (original[i] >= bed[i]) continue;
                int x = box.left + i % stride, z = box.top + i / stride;
                double above = above(Math.max(UNITS, original[i]));
                short old = code(i);
                if (old != 0 && (DeltaColumns.kind(old) != LAND || above <= aboveSea(old))) continue;
                columns.extend(x, z, encode(LAND, above), box.mx, box.mz);
            }
        }

        // The nodes say which water is the open sea. Close to the shore the nearest one can stand on land, so the sea goes on
        // from there through the columns. The grading has no more use for the zones.
        private void reachOfTheSea() {
            var ocean = mouths.ocean();
            for (int i = 0; i < size; i++) {
                if (kind[i] == WATER && ocean.get(node(box.left + i % stride, box.top + i / stride))) zone[i] = OPEN_SEA;
            }
            boolean changed;
            do {
                changed = false;
                for (int i = stride + 1; i < size - stride - 1; i++) changed |= joinsSea(i, zone[i - 1], zone[i - stride]);
                for (int i = size - stride - 2; i > stride; i--) changed |= joinsSea(i, zone[i + 1], zone[i + stride]);
            } while (changed);
        }

        private boolean joinsSea(int i, byte a, byte b) {
            if (kind[i] != WATER || zone[i] == OPEN_SEA || !interior(i) || a != OPEN_SEA && b != OPEN_SEA) return false;
            zone[i] = OPEN_SEA;
            return true;
        }

        /** Gives every column of this sort the nearest of those taken as sources, through columns of the same sort. */
        private void measure(byte sort, int limit) {
            boolean changed;
            do {
                changed = false;
                for (int i = stride + 1; i < size - stride - 1; i++) {
                    if (kind[i] == sort && interior(i)) changed |= cones.nearer(i, i - 1, limit) | cones.nearer(i, i - stride, limit);
                }
                for (int i = size - stride - 2; i > stride; i--) {
                    if (kind[i] == sort && interior(i)) changed |= cones.nearer(i, i + 1, limit) | cones.nearer(i, i + stride, limit);
                }
            } while (changed);
        }

        private boolean interior(int i) {
            return i > stride && i < size - stride - 1 && i % stride != 0 && i % stride != stride - 1;
        }

        private boolean shore(int i) { return kind[i] == DRY || mud(i); }
        private boolean pin(int i) { return !shore(i) && kind[i] != WATER; }

        private int node(int x, int z) {
            return (int) Math.round((z - in.originZ) / in.spacing) * in.width + (int) Math.round((x - in.originX) / in.spacing);
        }

        // Follow the actual dry margin, including the sides of a tidal channel. Distance is
        // measured across cells, so an apron does not stop at its allocation rectangle.
        private byte[] fringe() {
            int seed = in.network.seed + box.mx * 73 + box.mz * 137;
            cones.none();
            for (int i = stride + 1; i < size - stride - 1; i++) {
                if (kind[i] == FLAT && interior(i) && (upland(i - 1) || upland(i + 1) || upland(i - stride) || upland(i + stride))) cones.take(i, i);
            }
            measure(FLAT, 15 * UNITS);
            for (int i = stride + 1; i < size - stride - 1; i++) {
                int first = cones.source(i);
                if (first < 0) continue;
                double inside = 1 + (double) cones.away(i, first) / UNITS;
                int x = box.left + i % stride, z = box.top + i / stride;
                double reach = 6 + 10 * ValueNoise.at(seed, x / 21.0, z / 21.0);
                if (inside > reach) continue;
                double tongue = ShoreCurve.noise(seed + 1, x, z, 7) + 0.55 * ShoreCurve.noise(seed + 2, x, z, 3);
                if (inside < reach * (0.22 + 0.62 * tongue)) withdraw(i);
            }
            byte[] unshifted = null;
            if (box.fairway != null) {
                // Two arms can wear through the bank between them. Keep that in
                // the reference width without another terrain or volume pass.
                byte[] banks = kind, water = depth;
                kind = banks.clone();
                depth = water.clone();
                box.fairway.stamp(box.left, box.top, stride, original);
                for (int i = 0; i < size; i++) {
                    if (original[i] == 0 || kind[i] != ISLAND && kind[i] != FLOW) continue;
                    kind[i] = original[i] > 0 ? FLOW : ISLAND;
                    depth[i] = original[i] > 0 ? (byte) 1 : 0;
                }
                java.util.Arrays.fill(original, (short) 0);
                reference = true;
                wear();
                reference = false;
                unshifted = depth;
                kind = banks;
                depth = water;
            }
            wear();
            return unshifted;
        }

        /** Takes out the banks that are only a column or two thick between two waters, until none is left. */
        private void wear() {
            java.util.Arrays.fill(thinned, true);
            while (openDividers()) {}
        }

        private boolean upland(int i) { return kind[i] == DRY || kind[i] == 0; }

        private boolean mud(int i) { return kind[i] == FLAT || kind[i] == ISLAND; }

        private void withdraw(int i) {
            columns.put(box.left + i % stride, box.top + i / stride, (short) 0, 0);
            kind[i] = DRY;
        }

        // A bank is looked at from three lines away.
        private void changedAt(int i) {
            int z = i / stride;
            java.util.Arrays.fill(thinned, Math.max(0, z - 3), Math.min(thinned.length, z + 4), true);
        }

        private boolean flowing(int i) {
            return kind[i] == RIVER || kind[i] == FLOW;
        }

        // A dry thread can be two or three columns across on the grid even when it
        // is only a block thick normal to the water. Take each layer simultaneously.
        private boolean openDividers() {
            int first = size, last = -1;
            int[] steps = {1, stride, stride - 1, stride + 1};
            for (int row = 3; row < thinned.length - 3; row++) {
                if (!thinned[row]) continue;
                thinned[row] = false;
                for (int i = row * stride + 3; i < (row + 1) * stride - 3; i++) {
                    if (zone[i] != 2 || !land(i)) continue;
                    if (depth[i - 1] + depth[i + 1] + depth[i - stride] + depth[i + stride] == 0) continue;
                    if (!opens(i, steps)) continue;
                    // A diagonal finds a thin divider, but only a shared face carries the river into this layer.
                    original[i] = flowing(i - 1) || flowing(i + 1) || flowing(i - stride) || flowing(i + stride) ? FLOW : POOL;
                    first = Math.min(first, i);
                    last = i;
                }
            }
            for (int i = first; i <= last; i++) {
                if (original[i] == 0) continue;
                kind[i] = (byte) original[i];
                original[i] = 0;
                depth[i] = 1;
                if (!reference) {
                    bed[i] = (short) (WORN * UNITS);
                    columns.extend(box.left + i % stride, box.top + i / stride, encode(kind[i] == FLOW ? ARM : OPEN, -WORN), box.mx, box.mz);
                }
                changedAt(i);
            }
            return last >= 0;
        }

        private boolean opens(int i, int[] steps) {
            if (kind[i - 1] == HIGH || kind[i + 1] == HIGH || kind[i - stride] == HIGH || kind[i + stride] == HIGH) return false;
            for (int step : steps) {
                int a = 1, b = 1;
                while (a < 3 && land(i - a * step)) a++;
                while (b < 3 && land(i + b * step)) b++;
                if (a + b > 4) continue;
                int p = i - a * step, q = i + b * step;
                if (depth[p] == 0 || depth[q] == 0) continue;
                if (kind[i] == DRY && kind[p] == WATER && kind[q] == WATER
                    && code(p) == 0 && code(q) == 0) continue;
                return true;
            }
            return false;
        }

        private boolean land(int i) {
            return kind[i] == DRY || mud(i);
        }

        private void survey(RowParallel workers, Survey[] surveys, boolean extending) {
            // The ownership oracle belongs to the coordinator. The same scratch holds new bed codes until all readers finish.
            boolean shelf = reader.rp.softWaters && box.apron > 0;
            for (int i = 0; i < size; i++) {
                if (zone[i] == 0) {
                    if (!shelf || !besideSurvey(i, extending)) continue;
                } else if (extending && zone[i] != MORE) continue;
                int x = box.left + i % stride, z = box.top + i / stride;
                short owner = owner(x, z);
                if (owner == 0) continue;
                if (surveys != null) {
                    original[i] = owner;
                } else {
                    double base;
                    if (in.blockBase == null) base = MouthPlan.base(in, x, z);
                    else if (owner == OFFSHORE && in.blockBase.source() instanceof RiverDeltas.SeaFloor sea) base = sea.seaHeight(x, z);
                    else base = in.blockBase.source().height(x, z);
                    read(i, x, z, base, sample, relief);
                }
            }
            if (surveys != null) {
                int tasks = Math.ceilDiv(size, Survey.SLICE);
                RiverWork.longest(workers, Math.min(surveys.length, tasks), tasks, i -> 1,
                    (lane, i) -> surveys[lane].read(this, i * Survey.SLICE, extending));
            }
            // New tongues are OPEN. A blended entry only updates an existing arm's bed.
            for (int i = 0; i < size; i++) {
                if (extending) {
                    if (zone[i] != MORE) continue;
                    zone[i] = 1;
                }
                if (original[i] == 0) continue;
                columns.extend(box.left + i % stride, box.top + i / stride, original[i], box.mx, box.mz);
                original[i] = 0;
            }
        }

        // A shore discovered in the last extension can still lift the shelf right to its edge.
        // Read one face beyond it for MouthSlope.limit, without giving those columns a zone or a shore.
        private boolean besideSurvey(int i, boolean extending) {
            int first = extending ? MORE : 1;
            return i >= stride && zone[i - stride] >= first || i + stride < size && zone[i + stride] >= first
                || i % stride != 0 && zone[i - 1] >= first || i % stride != stride - 1 && zone[i + 1] >= first;
        }

        private short owner(int x, int z) {
            int col = (int) Math.floor((x - in.originX) / in.spacing + 0.5);
            int row = (int) Math.floor((z - in.originZ) / in.spacing + 0.5);
            if (col < 0 || col >= in.width || row < 0 || row >= in.height || kept.touches(x, z)) return 0;
            int node = row * in.width + col;
            if (in.owned[node] != 0) return INLAND;
            if (in.nodeKind[node] != HydrologyInput.OCEAN && in.nodeKind[node] != HydrologyInput.UNOWNED_LAND) return 0;
            return mouths.owns(node) ? OFFSHORE : 0;
        }

        private void read(int i, int x, int z, double base, BlockSample sample, MouthBed section) {
            if (!Double.isFinite(base)) return;
            base = reader.sampleForPlacement(x, z, base, sample);
            short[] contents = cells[cell(x - box.left, z - box.top)];
            short code = contents == null ? 0 : contents[(z & (CELL - 1)) * CELL + (x & (CELL - 1))];
            if (!sample.owned) {
                // The cut can cross a dry sand bar on a sea node the mouth is about to claim.
                if (base >= in.seaLevel && DeltaColumns.kind(code) != ARM) return;
                sample.owned = true;
                sample.height = base;
                sample.water = base < in.seaLevel ? in.seaLevel : Double.NaN;
                sample.landform = base < in.seaLevel ? BlockSample.SEA : BlockSample.NONE;
            }
            if (higherWaterBlock(sample.water, seaTop)) {
                kind[i] = HIGH;
                return;
            }
            if (sample.lake >= 0 || sample.relict >= 0 || sample.entrenched >= 0 || sample.cliffBand) return;
            // A cut carries its own bed to sea. A turn replaces only the river section.
            if (zone[i] != 0 && code == 0 && box.tongue != null && Double.isFinite(sample.water)
                    && (!box.turned || sample.landform == BlockSample.SEA)) {
                code = box.tongue.bed(x, z, in.seaLevel, base, sample, reader.rp.softWaters ? section : null);
                original[i] = code;
            } else if (zone[i] != 0 && reader.rp.softWaters && !box.turned && box.tongue != null && DeltaColumns.kind(code) == ARM
                    && sample.landform == BlockSample.CHANNEL && sample.stream == box.tongue.stream
                    && sample.waterSegment >= 0 && sample.water <= in.seaLevel + RIVER_ABOVE_SEA) {
                // The first eligible column can still be in a shallow riffle upstream of the split.
                short joined = box.tongue.entry(reader, sample, code);
                if (joined != code) original[i] = code = joined;
            }
            if (code != 0) {
                int width = DeltaColumns.kind(code) == ARM ? columns.width(x, z) : 0;
                DeltaColumns.apply(code, width, base, in.seaLevel, sample);
            }
            if (Double.isFinite(sample.water)) {
                int blocks = Math.clamp(seaTop - (int) Math.floor((float) sample.height), 1, 127);
                // Never rounded into the block above or below.
                bed[i] = (short) Math.clamp(Math.round(UNITS * (seaTop - sample.height)), (blocks - 1) * UNITS + 1, blocks * UNITS);
                if (zone[i] == 0) return;
                depth[i] = (byte) blocks;
                kind[i] = switch (sample.landform) {
                    case BlockSample.DELTA_ARM -> FLOW;
                    case BlockSample.CHANNEL -> RIVER;
                    default -> DeltaColumns.kind(code) == OPEN ? POOL
                        : reader.rp.softWaters && box.apron > 0 && sample.exactColumn != null ? FIXED : WATER;
                };
            } else if (zone[i] != 0 && sample.height <= in.seaLevel + 3) {
                kind[i] = sample.landform != BlockSample.DELTA ? DRY : DeltaColumns.flat(DeltaColumns.kind(code)) ? FLAT : ISLAND;
            }
        }

        private int cell(int x, int z) {
            return (z / CELL) * (stride / CELL) + x / CELL;
        }

        private void lookupCells() {
            for (int z = 0; z < box.height(); z += CELL) {
                for (int x = 0; x < stride; x += CELL) cells[cell(x, z)] = columns.cell(box.left + x, box.top + z);
            }
        }

        private short code(int i) {
            return columns.at(box.left + i % stride, box.top + i / stride);
        }

        // A cell can contain a single changed column. Take it and the river
        // through the cell, not the unrelated seabed out to the four cell edges.
        private void contacts() {
            for (int i = 0; i < size; i++) {
                if (zone[i] == 2) zone[i] = kind[i] == RIVER ? OWN : 1;
            }
            // The tide and tongue may have claimed new cells, including the apron.
            lookupCells();
            for (int z = 1; z < box.height() - 1; z++) {
                int start = z * stride, row = z % CELL * CELL;
                for (int x = 0; x < stride; x += CELL) {
                    short[] contents = cells[cell(x, z)];
                    if (contents == null) continue;
                    for (int k = 0; k < CELL; k++) {
                        int i = start + x + k;
                        if (zone[i] != 0 && contents[row + k] != 0) zone[i] = OWN;
                    }
                }
            }
        }

        // The highest bed at distance d gives a lower bound of its height minus d. Propagate
        // those bounds in both directions, without ever taking the last block of water. What the mouth
        // has dug keeps this measure from any ground, the sea floor only from what the mouth has laid:
        // its own slopes are no matter of the mouth, however steep. What was lifted is marked in original.
        private void grade(RowParallel workers, Survey[] surveys) {
            cones.own();
            grade(false);
            cones.own();
            grade(true);
            // Keep the original cone across each new cell. Starting a new cone at the border
            // would reset its distance and would also let a natural sea slope propagate.
            while (extend()) {
                survey(workers, surveys, true);
                grade(true);
            }
        }

        private boolean extend() {
            boolean more = false;
            for (int i = stride + 1; i < size - stride - 1; i++) {
                if (original[i] == 0 || !interior(i)) continue;
                int source = cones.source(i);
                if (zone[source] != OWN) continue;
                if (zone[i - 1] == 0) more |= include(i - 1, source);
                if (zone[i + 1] == 0) more |= include(i + 1, source);
                if (zone[i - stride] == 0) more |= include(i - stride, source);
                if (zone[i + stride] == 0) more |= include(i + stride, source);
            }
            return more;
        }

        private boolean include(int index, int source) {
            int left = index % stride / CELL * CELL, top = index / stride / CELL * CELL;
            if (Math.abs(left - source % stride / CELL * CELL) > FARTHEST
                || Math.abs(top - source / stride / CELL * CELL) > FARTHEST) return false;
            for (int row = top; row < top + CELL; row++) {
                int first = row * stride + left;
                java.util.Arrays.fill(zone, first, first + CELL, MORE);
                java.util.Arrays.fill(bed, first, first + CELL, (short) 0);
            }
            return true;
        }

        private void grade(boolean everywhere) {
            boolean changed;
            do {
                changed = false;
                for (int i = stride + 1; i < size - stride - 1; i++) {
                    if (bed[i] != 0 && i % stride != 0 && (everywhere || zone[i] == OWN)) changed |= lift(i, i - 1, everywhere) | lift(i, i - stride, everywhere);
                }
                for (int i = size - stride - 2; i > stride; i--) {
                    if (bed[i] != 0 && i % stride != stride - 1 && (everywhere || zone[i] == OWN)) changed |= lift(i, i + 1, everywhere) | lift(i, i + stride, everywhere);
                }
            } while (changed);
        }

        private boolean lift(int i, int a, boolean fromOwn) {
            if (bed[a] == 0 || bed[a] >= bed[i] || zone[i] == 0 || zone[a] == 0) return false;
            int s = cones.source(a);
            if (fromOwn && zone[s] != OWN) return false;
            int limit = bed[s] + cones.away(i, s);
            if (limit >= bed[i]) return false;
            bed[i] = (short) limit;
            original[i] = 1;
            cones.take(i, s);
            return true;
        }
    }
}
