package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.LinkedHashMap;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.DeltaColumns.*;

/** Resolve the shared shore after the river and all delta and estuary windows have been drawn. */
final class MouthFloor {
    private static final int PAD = CELL;
    private static final short INLAND = 1, OFFSHORE = 2;
    private static final byte DRY = 1, FLAT = 2, ISLAND = 3, WATER = 4, RIVER = 5, FLOW = 6, POOL = 7, HIGH = 8, ROOT = 9;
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
        var plan = new MouthFloor(in, reader, columns, mouths, kept);
        columns.mouths(plan);
        var source = workers != null && in.blockBase != null && in.blockBase.source() instanceof RiverDeltas.ParallelSeaFloor sea
            ? sea : null;
        int lanes = source == null ? 0 : workers.threads();
        var regions = ErosionSolver.regions(in.control);
        Survey[] surveys = null;
        for (var box : plan.boxes.values()) {
            in.control.check();
            box.tongue = MouthTongue.at(reader, box.mx, box.mz, in.network.seed);
            if (box.tongue != null) {
                box.include(box.tongue.left, box.tongue.top);
                box.include(box.tongue.right, box.tongue.bottom);
            }
            int size = box.width() * box.height();
            long scratch = 2048L + 272L * plan.boxes.size() + 3 * regions.array(size) + regions.array(2L * size)
                + regions.array(8L * (size / COLUMNS));
            scratch += regions.array(box.width()) + regions.array(box.height());
            if (lanes > 0) scratch += Survey.bytes(lanes, size);
            long extra = (long) size / COLUMNS * (AdaptiveLeaves.arrayBytes(2L * COLUMNS) + 96);
            if (account != null) account.take(kept.bytes() + columns.bytes() + scratch + extra);
            if (lanes > 0 && surveys == null) {
                surveys = new Survey[lanes];
                for (int i = 0; i < lanes; i++) surveys[i] = new Survey(source.pointSampler());
            }
            plan.new Floor(box).finish(workers, surveys);
        }
    }

    void include(int mx, int mz, int x, int z) {
        long key = (long) mx << 32 | mz & 0xffffffffL;
        boxes.computeIfAbsent(key, k -> new Box(mx, mz)).include(x, z);
    }

    private static final class Box {
        final int mx, mz;
        MouthTongue tongue;
        int left = Integer.MAX_VALUE, top = Integer.MAX_VALUE;
        int right = Integer.MIN_VALUE, bottom = Integer.MIN_VALUE;

        Box(int mx, int mz) { this.mx = mx; this.mz = mz; }
        void include(int x, int z) {
            left = Math.min(left, x - PAD);
            top = Math.min(top, z - PAD);
            right = Math.max(right, x + CELL + PAD);
            bottom = Math.max(bottom, z + CELL + PAD);
        }
        int width() { return right - left; }
        int height() { return bottom - top; }
    }

    // A lane owns its terrain batch and all reader scratch. Each task covers a contiguous slice in input order.
    private static final class Survey {
        static final int BATCH = 256, SLICE = 8 * BATCH;
        final RiverDeltas.ShoreColumns source;
        final int[] x = new int[BATCH], z = new int[BATCH], at = new int[BATCH];
        final float[] base = new float[BATCH];
        final BlockSample sample = new BlockSample();

        Survey(RiverDeltas.ShoreColumns source) { this.source = source; }

        static long bytes(int lanes, int size) {
            // The placement reader can also encounter an inlet with a lake patch and its spill mask.
            long lane = HeightColumns.SCRATCH_BYTES + (128L << 10) + 4 * AdaptiveLeaves.arrayBytes(4L * BATCH);
            return AdaptiveLeaves.arrayBytes(8L * lanes) + lanes * lane + RiverWork.bytes(Math.ceilDiv(size, SLICE));
        }

        void read(Floor floor, int first) {
            int count = 0;
            short owner = 0;
            for (int i = first, stop = Math.min(first + SLICE, floor.size); i < stop; i++) {
                short next = floor.original[i];
                if (next == 0) continue;
                if (count == BATCH || count > 0 && next != owner) {
                    flush(floor, count, owner);
                    count = 0;
                }
                owner = next;
                at[count] = i;
                x[count] = floor.box.left + i % floor.stride;
                z[count++] = floor.box.top + i / floor.stride;
            }
            if (count != 0) flush(floor, count, owner);
        }

        private void flush(Floor floor, int count, short owner) {
            if (owner == OFFSHORE) source.seaHeights(x, z, count, base);
            else source.heights(x, z, count, base);
            for (int i = 0; i < count; i++) {
                floor.original[at[i]] = 0;
                floor.read(at[i], x[i], z[i], base[i], sample);
            }
        }
    }

    private final class Floor {
        private static final int FORWARD = 1, BACKWARD = 2, DIVIDERS = 4;
        final Box box;
        final int stride, size;
        final byte[] kind, depth, zone;
        final short[] original;
        final byte[] across, down;
        final short[][] cells;

        Floor(Box box) {
            this.box = box;
            stride = box.width();
            size = stride * box.height();
            kind = new byte[size];
            depth = new byte[size];
            original = new short[size];
            zone = new byte[size];
            across = new byte[box.height()];
            down = new byte[stride];
            cells = new short[size / COLUMNS][];
            java.util.Arrays.fill(across, (byte) (FORWARD | BACKWARD | DIVIDERS));
            java.util.Arrays.fill(down, (byte) (FORWARD | BACKWARD));
        }

        void finish(RowParallel workers, Survey[] surveys) {
            // Read across cell boundaries, including the original wet channel inside the flare.
            lookupCells();
            for (int z = box.top + PAD; z < box.bottom - PAD; z += CELL) {
                for (int x = box.left + PAD; x < box.right - PAD; x += CELL) {
                    boolean shore = cells[cell(x - box.left, z - box.top)] != null;
                    if (!shore && (box.tongue == null || !box.tongue.touches(x, z))) continue;
                    for (int row = -PAD; row < CELL + PAD; row++) {
                        int off = (z - box.top + row) * stride + x - box.left;
                        for (int col = -PAD; col < CELL + PAD; col++) {
                            boolean core = shore && row >= -2 && row < CELL + 2 && col >= -2 && col < CELL + 2;
                            if (core || zone[off + col] == 0) zone[off + col] = (byte) (core ? 2 : 1);
                        }
                    }
                }
            }
            survey(workers, surveys);
            fringe();
            for (int i = 0; i < size; i++) original[i] = depth[i];
            contacts();
            grade();
            for (int i = 0; i < size; i++) {
                if (depth[i] <= 0 || depth[i] == original[i]) continue;
                int x = box.left + i % stride, z = box.top + i / stride;
                int bed = kind[i] == FLOW ? ARM : kind[i] == POOL || DeltaColumns.kind(code(i)) == OPEN ? OPEN : LAND;
                columns.extend(x, z, encode(bed, seaTop - in.seaLevel + 0.25 - depth[i]), box.mx, box.mz);
            }
        }

        // Follow the actual dry margin, including the sides of a tidal channel. Distance is
        // measured across cells, so an apron does not stop at its allocation rectangle.
        private void fringe() {
            int seed = in.network.seed + box.mx * 73 + box.mz * 137;
            for (int i = stride + 1; i < size - stride; i++) {
                if (kind[i] != FLAT) continue;
                int d = Math.min(front(i - 1), front(i - stride));
                original[i] = (byte) Math.min(17, d + 1);
            }
            for (int i = size - stride - 2; i > stride; i--) {
                if (kind[i] != FLAT) continue;
                int d = Math.min(front(i + 1), front(i + stride));
                original[i] = (byte) Math.min(original[i], d + 1);
            }
            for (int i = stride + 1; i < size - stride; i++) {
                if (kind[i] != FLAT || original[i] > 16) continue;
                int x = box.left + i % stride, z = box.top + i / stride;
                double reach = 6 + 10 * ValueNoise.at(seed, x / 21.0, z / 21.0);
                if (original[i] > reach) continue;
                double tongue = ShoreCurve.noise(seed + 1, x, z, 7) + 0.55 * ShoreCurve.noise(seed + 2, x, z, 3);
                if (original[i] < reach * (0.22 + 0.62 * tongue)) withdraw(i);
            }
            java.util.Arrays.fill(original, (byte) 0);
            do {
                scallop(seed);
            } while (openDividers());
        }

        private int front(int i) {
            if (kind[i] == FLAT) return original[i] & 255;
            return kind[i] == DRY || kind[i] == 0 ? 0 : 17;
        }

        private boolean mud(int i) {
            return kind[i] == FLAT || kind[i] == ISLAND || kind[i] == ROOT;
        }

        private void withdraw(int i) {
            columns.put(box.left + i % stride, box.top + i / stride, (short) 0, 0);
            kind[i] = DRY;
            changedAt(i);
        }

        // At the landward end of a spit, digging an inlet would detach the spit.
        // Tie it into the existing low shore instead. A root cannot start another root.
        private void root(int i) {
            int x = box.left + i % stride, z = box.top + i / stride;
            double base = in.blockBase == null ? MouthPlan.base(in, x, z) : in.blockBase.source().height(x, z);
            reader.sampleForPlacement(x, z, base, sample);
            boolean low = sample.height < in.seaLevel + 0.5;
            columns.extend(x, z, encode(low ? RAISED : LOWERED, low ? 0.58 : 0.42), box.mx, box.mz);
            kind[i] = ROOT;
            changedAt(i);
        }

        private void tidal(int i, int edge) {
            boolean flow = flowing(edge);
            kind[i] = flow ? FLOW : POOL;
            depth[i] = 1;
            int x = box.left + i % stride, z = box.top + i / stride;
            columns.extend(x, z, encode(flow ? ARM : OPEN, -0.75), box.mx, box.mz);
            changedAt(i);
        }

        // Scallops can see two lines to either side, dividers three. Revisit the entire affected line
        // in each direction, since a run along it can move the next cut arbitrarily far.
        private void changedAt(int i) {
            int x = i % stride, z = i / stride;
            for (int k = Math.max(0, x - 2); k <= Math.min(stride - 1, x + 2); k++) down[k] |= FORWARD | BACKWARD;
            for (int k = Math.max(0, z - 3); k <= Math.min(across.length - 1, z + 3); k++) {
                across[k] |= DIVIDERS;
                if (Math.abs(k - z) <= 2) across[k] |= FORWARD | BACKWARD;
            }
        }

        private boolean flowing(int i) {
            return kind[i] == RIVER || kind[i] == FLOW;
        }

        // A dry thread can be two or three columns across on the grid even when it
        // is only a block thick normal to the water. Take each layer simultaneously.
        private boolean openDividers() {
            int first = size, last = -1;
            int[] steps = {1, stride, stride - 1, stride + 1};
            for (int row = 3; row < across.length - 3; row++) {
                if ((across[row] & DIVIDERS) == 0) continue;
                across[row] &= ~DIVIDERS;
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
                columns.extend(box.left + i % stride, box.top + i / stride,
                    encode(kind[i] == FLOW ? ARM : OPEN, -0.75), box.mx, box.mz);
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

        // Cut short rounded coves along a level contour and follow the newly exposed edge.
        private void scallop(int seed) {
            boolean changed;
            do {
                changed = false;
                for (int n : new int[]{1, -1, stride, -stride}) {
                    int step = Math.abs(n) == 1 ? stride : 1;
                    byte[] pending = step == 1 ? across : down;
                    int direction = n > 0 ? FORWARD : BACKWARD;
                    int lines = step == 1 ? size / stride : stride;
                    int count = step == 1 ? stride : size / stride;
                    for (int j = 2; j < lines - 2; j++) {
                        if ((pending[j] & direction) == 0) continue;
                        pending[j] &= ~direction;
                        int run = 0;
                        for (int k = 2; k < count - 2; k++) {
                            int i = j * Math.abs(n) + k * step;
                            if (!mud(i) || mud(i + n)) {
                                run = 0;
                                continue;
                            }
                            if (++run <= 7) continue;
                            double roll = ValueNoise.at(seed + 3, box.left + i % stride, box.top + i / stride);
                            int end = 1 + (int) (roll * 3);
                            int span = 2 + (int) (roll * 2.99);
                            for (int h = 0; h < span; h++) {
                                int p = i - (end + h) * step;
                                boolean wet = depth[p + n] > 0;
                                if (wet) tidal(p, p + n);
                                else if (kind[p] == FLAT) withdraw(p);
                                else if (kind[p] == ISLAND && kind[p + n] == DRY) {
                                    root(p + n);
                                    if (h > 0 && h + 1 < span && kind[p + 2 * n] == DRY) root(p + 2 * n);
                                } else continue;
                                if (h > 0 && h + 1 < span && kind[p - n] == FLAT) {
                                    if (wet) tidal(p - n, p);
                                    else withdraw(p - n);
                                }
                                changed = true;
                                run = end;
                            }
                        }
                    }
                }
            } while (changed);
        }

        private void survey(RowParallel workers, Survey[] surveys) {
            // The ownership oracle belongs to the coordinator. The same scratch holds new bed codes until all readers finish.
            for (int i = 0; i < size; i++) {
                if (zone[i] == 0) continue;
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
                    read(i, x, z, base, sample);
                }
            }
            if (surveys != null) {
                int tasks = Math.ceilDiv(size, Survey.SLICE);
                RiverWork.longest(workers, Math.min(surveys.length, tasks), tasks, i -> 1,
                    (lane, i) -> surveys[lane].read(this, i * Survey.SLICE));
            }
            // Tongue extensions are OPEN, never arms. They cannot change the width seen by another column.
            for (int i = 0; i < size; i++) {
                if (original[i] == 0) continue;
                columns.extend(box.left + i % stride, box.top + i / stride, original[i], box.mx, box.mz);
                original[i] = 0;
            }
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

        private void read(int i, int x, int z, double base, BlockSample sample) {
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
            if (code == 0 && box.tongue != null && Double.isFinite(sample.water)) {
                code = box.tongue.bed(x, z, in.seaLevel, base, sample);
                original[i] = code;
            }
            if (code != 0) {
                int width = DeltaColumns.kind(code) == ARM ? columns.width(x, z) : 0;
                DeltaColumns.apply(code, width, base, in.seaLevel, sample);
            }
            if (Double.isFinite(sample.water)) {
                kind[i] = switch (sample.landform) {
                    case BlockSample.DELTA_ARM -> FLOW;
                    case BlockSample.CHANNEL -> RIVER;
                    default -> DeltaColumns.kind(code) == OPEN ? POOL : WATER;
                };
                depth[i] = (byte) Math.clamp(seaTop - (int) Math.floor((float) sample.height), 1, 127);
            } else if (sample.height <= in.seaLevel + 3) {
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

        // A cell can contain a single changed column. Follow its shore and the river
        // through it, without grading unrelated seabed out to the four cell edges.
        private void contacts() {
            for (int i = 0; i < size; i++) {
                if (zone[i] == 2 && kind[i] != RIVER) zone[i] = 1;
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
                        if (i > stride && i < size - stride - 1 && zone[i] != 0 && contents[row + k] != 0) contact(i);
                    }
                }
            }
        }

        private void contact(int i) {
            zone[i] = zone[i - stride] = zone[i + stride] = 2;
            if (i % stride != 0) zone[i - 1] = 2;
            if (i % stride != stride - 1) zone[i + 1] = 2;
        }

        // The highest bed at distance d gives a lower bound of its height minus d. Propagate
        // those bounds in both directions, without ever taking the last block of water.
        private void grade() {
            boolean changed;
            do {
                changed = false;
                for (int i = stride + 1; i < size - stride - 1; i++) {
                    if (depth[i] != 0 && i % stride != 0) changed |= lift(i, i - 1, i - stride);
                }
                for (int i = size - stride - 2; i > stride; i--) {
                    if (depth[i] != 0 && i % stride != stride - 1) changed |= lift(i, i + 1, i + stride);
                }
            } while (changed);
        }

        private boolean lift(int i, int a, int b) {
            int limit = depth[i];
            if (depth[a] != 0 && (zone[i] == 2 || zone[a] == 2)) limit = Math.min(limit, depth[a] + 1);
            if (depth[b] != 0 && (zone[i] == 2 || zone[b] == 2)) limit = Math.min(limit, depth[b] + 1);
            if (limit >= depth[i]) return false;
            depth[i] = (byte) limit;
            contact(i);
            return true;
        }
    }
}
