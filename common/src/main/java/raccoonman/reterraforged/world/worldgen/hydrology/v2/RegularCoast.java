package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Allocation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.AllocationAdmission;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** Route the additional land under inactive controls, without joining islands
 * just because they share a support. Only mixed supports need native labels. */
final class RegularCoast {
    record Inputs(int[] destinations, long[] area, double[] weight) {}

    private static final int BAND_ROWS = 8;
    private static final int BAND_COMPONENTS = 16384;
    private static final int BAND_CELLS = 1 << 16;

    private final RegularGrid grid;
    private final long material;
    private final RowParallel rows;
    // Null unless workers may read the native census.
    private final AdaptiveSamplingRows runs;
    // Zero denotes no land, negative the component of a uniform land support,
    // positive a one-based offset into labels. Component IDs start at one.
    private final int[] index, labels;
    private final int[] owner, target, queue;
    private int tail;
    /** Components under inactive controls, ascending. */
    private final int[] inactive;
    /** Components of each band of {@code BAND_COMPONENTS} that no active control beside them has claimed. */
    private int[] open;

    /** {@code rows} may be null. All work then stays on the calling thread. */
    static Inputs attach(RegularGrid grid, long material, RowParallel rows) {
        return new RegularCoast(grid, material, rows).route();
    }

    private void admit(long resident, long extra) {
        long total = resident + extra + 4096;
        AllocationAdmission.forward(grid.domain.graphAdmission(), total, resident, material, Allocation.REQUIRED);
        grid.censusPeak = Math.max(grid.censusPeak, total);
    }

    private RegularCoast(RegularGrid grid, long material, RowParallel rows) {
        this.grid = grid;
        this.material = material;
        this.rows = rows;
        runs = grid.domain.source() instanceof AdaptiveSamplingRows source ? source : null;
        var bands = new Band[Math.ceilDiv(grid.height, BAND_ROWS)];
        for (int b = 0; b < bands.length; b++) bands[b] = new Band(b);
        forBands(bands.length, b -> bands[b].measure());
        long mixed = 0;
        int biggest = 0;
        for (var band : bands) {
            band.start = Math.toIntExact(mixed);
            mixed += band.mixed;
            biggest = Math.max(biggest, band.biggest);
        }
        int columns = Math.toIntExact(mixed), scratch = biggest;
        var regions = grid.st.regions;
        long directory = regions.bytes(4L * grid.cells) + regions.bytes(4L * mixed);
        admit(grid.payload(), directory + 4L * scratch * lanes());
        index = new int[grid.cells];
        labels = new int[columns];
        if (runs != null) forBands(bands.length, b -> bands[b].label(new int[scratch]));
        else {
            var shared = new int[scratch];
            for (var band : bands) band.label(shared);
        }
        int count = 0, idle = 0;
        for (var band : bands) {
            if (band.failure != null) throw band.failure;
            band.base = count;
            count += band.count;
            band.next = idle;
            idle += band.inactive;
        }
        int size = Math.addExact(count, 1);
        int slots = Math.max(size, grid.cells);
        admit(grid.payload() + directory, 2 * regions.bytes(4L * size) + regions.bytes(4L * slots) + regions.bytes(4L * idle));
        owner = new int[size];
        target = new int[size];
        queue = new int[slots];
        inactive = new int[idle];
        forBands(bands.length, b -> bands[b].number());
    }

    private int lanes() { return rows == null ? 1 : Math.max(1, rows.threads()); }

    private void forBands(int count, java.util.function.IntConsumer task) {
        if (rows != null) {
            rows.forTasks(count, task);
            return;
        }
        for (int b = 0; b < count; b++) {
            grid.control.check();
            task.accept(b);
        }
    }

    // Component IDs follow the cells in row order and the first columns inside a
    // cell. A band counts from one and learns the IDs before it afterwards.
    private final class Band {
        private final int from, end;
        private long mixed;
        private int biggest, start, count, base, inactive, next;
        private Refusal failure;

        Band(int band) {
            from = band * BAND_ROWS * grid.width;
            end = Math.min(grid.cells, from + BAND_ROWS * grid.width);
        }

        void measure() {
            for (int p = from; p < end; p++) {
                if ((p & 4095) == 0) grid.poll.check();
                long land = grid.census.land(p);
                if (land == 0) continue;
                long area = grid.cell(p).area();
                if (land < area) {
                    mixed += area;
                    biggest = Math.max(biggest, (int) area);
                }
            }
        }

        void label(int[] scratch) {
            int at = start;
            for (int p = from; p < end; p++) {
                if ((p & 4095) == 0) grid.poll.check();
                long land = grid.census.land(p);
                if (land == 0) continue;
                Bounds box = grid.cell(p);
                boolean idle = !grid.st.active(grid.controlAt(p));
                if (land == box.area()) {
                    index[p] = -(++count);
                    if (idle) inactive++;
                    continue;
                }
                index[p] = at + 1;
                int width = box.x1() - box.x0(), height = box.z1() - box.z0(), first = at;
                if (runs == null) mark(box, at, width);
                else runs.samplingRuns(box, (z, x0, x1, kind) -> {
                    if (kind != Kind.OWNED) return;
                    int row = first + (z - box.z0()) * width - box.x0();
                    java.util.Arrays.fill(labels, row + x0, row + x1, -1);
                });
                int before = count, found = components(at, width, height, scratch);
                if (found != land) {
                    failure = new Refusal(Reason.INVALID_ACCOUNTING, "coastal census mismatch " + box);
                    return;
                }
                if (idle) inactive += count - before;
                at += (int) box.area();
            }
        }

        private int components(int start, int width, int height, int[] scratch) {
            int found = 0;
            for (int i = 0; i < width * height; i++) {
                if ((i & 4095) == 4095) grid.poll.check();
                if (labels[start + i] != -1) continue;
                labels[start + i] = ++count;
                scratch[0] = i;
                int used = 1;
                for (int k = 0; k < used; k++) {
                    if ((k & 4095) == 4095) grid.poll.check();
                    int at = scratch[k];
                    for (int d = 0; d < 8; d++) {
                        int x = at % width + Lattice.DX[d], z = at / width + Lattice.DZ[d];
                        if (x < 0 || x >= width || z < 0 || z >= height) continue;
                        int j = z * width + x;
                        if (labels[start + j] != -1) continue;
                        labels[start + j] = count;
                        scratch[used++] = j;
                    }
                }
                found += used;
            }
            return found;
        }

        void number() {
            for (int p = from; p < end; p++) {
                if ((p & 4095) == 0) grid.poll.check();
                if (index[p] == 0) continue;
                // The components of one support have consecutive numbers.
                int first = 0, most = 0;
                if (index[p] < 0) {
                    index[p] -= base;
                    first = most = -index[p];
                    owner[first] = p;
                } else {
                    int at = index[p] - 1, last = at + (int) grid.cell(p).area();
                    for (; at < last; at++) {
                        if (labels[at] <= 0) continue;
                        labels[at] += base;
                        owner[labels[at]] = p;
                        if (first == 0) first = labels[at];
                        most = Math.max(most, labels[at]);
                    }
                }
                if (grid.st.active(grid.controlAt(p))) continue;
                for (int id = first; id <= most; id++) RegularCoast.this.inactive[next++] = id;
            }
        }
    }

    // Classify rectangles in native coverage, avoiding terrain sampling. Only
    // split a rectangle when it actually contains both land and non-land.
    private void mark(Bounds box, int at, int pitch) {
        long n = grid.domain.source().coverage(box).owned();
        if (n == 0) return;
        int w = box.x1() - box.x0(), h = box.z1() - box.z0();
        if (n == box.area()) {
            for (int j = 0; j < h; j++, at += pitch) {
                if ((j & 1023) == 0) grid.control.check();
                java.util.Arrays.fill(labels, at, at + w, -1);
            }
        } else if (w >= h) {
            int x = box.x0() + w / 2;
            mark(new Bounds(box.x0(), box.z0(), x, box.z1()), at, pitch);
            mark(new Bounds(x, box.z0(), box.x1(), box.z1()), at + w / 2, pitch);
        } else {
            int z = box.z0() + h / 2;
            mark(new Bounds(box.x0(), box.z0(), box.x1(), z), at, pitch);
            mark(new Bounds(box.x0(), z, box.x1(), box.z1()), at + h / 2 * pitch, pitch);
        }
    }

    private int component(int p, Bounds box, int x, int z) {
        int offset = index[p];
        return offset <= 0 ? -offset : labels[offset - 1 + (z - box.z0()) * (box.x1() - box.x0()) + x - box.x0()];
    }

    private int anchor(int p) {
        return index[p] <= 0 ? -index[p] : labels[index[p] - 1];
    }

    // For seeding, require a contact with the component containing the
    // actual interpolation corner. For propagation, visit each touching piece.
    private boolean contact(int id, int q, int corner) {
        int p = owner[id];
        Bounds a = grid.cell(p), b = grid.cell(q);
        int x0 = Math.max(a.x0(), b.x0() - 1), x1 = Math.min(a.x1() - 1, b.x1());
        int z0 = Math.max(a.z0(), b.z0() - 1), z1 = Math.min(a.z1() - 1, b.z1());
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                if (component(p, a, x, z) != id) continue;
                for (int d = 0; d < 8; d++) {
                    int xx = x + Lattice.DX[d], zz = z + Lattice.DZ[d];
                    if (!b.contains(xx, zz)) continue;
                    int next = component(q, b, xx, zz);
                    if (next == 0) continue;
                    if (next == corner) return true;
                    if (corner == 0 && target[next] == 0) assign(next, target[id]);
                }
            }
        }
        return false;
    }

    private void assign(int id, int encoded) {
        target[id] = encoded;
        queue[tail++] = id;
    }

    private void spread(int head) {
        while (head < tail) {
            if ((head & 1023) == 0) grid.control.check();
            int id = queue[head++], p = owner[id];
            for (int d = 0; d < 8; d++) {
                int x = p % grid.width + Lattice.DX[d], z = p / grid.width + Lattice.DZ[d];
                if (x < 0 || z < 0 || x >= grid.width || z >= grid.height) continue;
                int q = z * grid.width + x;
                if (index[q] == 0 || index[q] < 0 && target[-index[q]] != 0) continue;
                contact(id, q, 0);
            }
        }
    }

    private int outlet(int id) {
        int p = owner[id];
        Bounds box = grid.cell(p);
        int w = grid.st.lattice.width;
        for (int z = box.z0(); z < box.z1(); z++) {
            grid.control.check();
            for (int x = box.x0(); x < box.x1(); x++) {
                if (component(p, box, x, z) != id) continue;
                for (int d = 0; d < 8; d++) {
                    int xx = x + Lattice.DX[d], zz = z + Lattice.DZ[d];
                    if (!grid.domain.bounds().contains(xx, zz)) continue;
                    int q = (zz - grid.oz) / grid.s * grid.width + (xx - grid.ox) / grid.s;
                    if (component(q, grid.cell(q), xx, zz) != 0) continue;
                    var site = grid.domain.source().exactSample(xx, zz);
                    if (site == null || site.terminal() == Terminal.NONE || site.outletId() >= grid.st.lattice.size) continue;
                    int slot = (int) site.outletId();
                    if (slot % w < grid.width && slot / w < grid.height && grid.st.terminal(slot) == site.terminal()) {
                        return slot / w * grid.width + slot % w;
                    }
                }
            }
        }
        return -1;
    }

    private int seed(int id) {
        int p = owner[id], i = grid.controlAt(p);
        if (anchor(p) == id && (grid.st.active(i) || grid.st.terminal(i) == Terminal.AUTHORIZED_PARTITION)) return p;
        int x = p % grid.width, z = p / grid.width;
        for (int dz = 0; dz <= 1 && z + dz < grid.height; dz++) {
            for (int dx = 0; dx <= 1 && x + dx < grid.width; dx++) {
                int q = p + dz * grid.width + dx;
                if (q == p || !grid.st.active(grid.controlAt(q))) continue;
                int corner = anchor(q);
                if (corner != 0 && contact(id, q, corner)) return q;
            }
        }
        return -1;
    }

    private int first(int band) { return (int) Math.min(owner.length, 1L + (long) band * BAND_COMPONENTS); }

    // Only a contact with an unassigned component changes anything, so the first
    // round needs just the assigned components beside one, in ascending order.
    private void seedAll() {
        int count = owner.length - 1;
        open = new int[Math.ceilDiv(count, BAND_COMPONENTS)];
        forBands(open.length, b -> {
            for (int id = first(b), end = first(b + 1); id < end; id++) {
                if ((id & 1023) == 0) grid.poll.check();
                target[id] = seed(id) + 1;
                if (target[id] == 0) open[b]++;
            }
        });
        int all = 0;
        for (int some : open) all += some;
        grid.control.check();
        if (all == 0) return;
        int found = 0;
        for (int b = 0; b < open.length && found >= 0; b++) {
            grid.control.check();
            if (open[b] == 0) continue;
            for (int id = first(b), end = first(b + 1); id < end && found >= 0; id++) {
                if (target[id] == 0) found = besides(owner[id], found, queue.length - all);
            }
        }
        if (found >= 0) {
            java.util.Arrays.sort(queue, 0, found);
            for (int k = 0; k < found; k++) {
                if (tail == 0 || queue[k] != queue[tail - 1]) queue[tail++] = queue[k];
            }
            return;
        }
        // Too many open pieces for a sparse start. Every assigned component is a legal superset.
        for (int id = 1; id <= count; id++) if (target[id] != 0) queue[tail++] = id;
    }

    /** Appends the assigned components in the eight cells around {@code q}, or returns -1 when {@code limit} would be passed. */
    private int besides(int q, int found, int limit) {
        for (int d = 0; d < 8; d++) {
            int x = q % grid.width + Lattice.DX[d], z = q / grid.width + Lattice.DZ[d];
            if (x < 0 || z < 0 || x >= grid.width || z >= grid.height) continue;
            int p = z * grid.width + x;
            if (index[p] == 0) continue;
            int first = -index[p], last = first;
            if (index[p] > 0) {
                first = Integer.MAX_VALUE;
                last = 0;
                int at = index[p] - 1, end = at + (int) grid.cell(p).area();
                for (; at < end; at++) {
                    if (labels[at] <= 0) continue;
                    first = Math.min(first, labels[at]);
                    last = Math.max(last, labels[at]);
                }
            }
            for (int id = first; id <= last; id++) {
                if (target[id] == 0) continue;
                if (found >= limit) return -1;
                queue[found++] = id;
            }
        }
        return found;
    }

    private Inputs route() {
        seedAll();
        spread(0);
        int head = tail;
        for (int b = 0; b < open.length; b++) {
            grid.control.check();
            if (open[b] == 0) continue;
            for (int id = first(b), end = first(b + 1); id < end; id++) {
                if (target[id] != 0) continue;
                int pin = outlet(id);
                if (pin >= 0) assign(id, pin + 1);
            }
        }
        spread(head);

        // Reuse the retired queue as a sparse destination directory. The
        // census already accounts for the land of active material supports.
        int bands = Math.ceilDiv(grid.cells, BAND_CELLS);
        forBands(bands, b -> java.util.Arrays.fill(queue, cell(b), cell(b + 1), -1));
        for (int k = 0; k < inactive.length; k++) {
            if ((k & 4095) == 0) grid.control.check();
            int id = inactive[k];
            if (target[id] == 0) throw new Refusal(Reason.NO_LEGAL_ROUTE, "no registered coastal outlet " + grid.cell(owner[id]));
            queue[target[id] - 1] = 0;
        }
        int[] before = new int[bands + 1];
        forBands(bands, b -> {
            for (int q = cell(b); q < cell(b + 1); q++) if (queue[q] == 0) before[b + 1]++;
        });
        for (int b = 0; b < bands; b++) before[b + 1] += before[b];
        int size = before[bands];
        var regions = grid.st.regions;
        long working = regions.bytes(index) + regions.bytes(labels) + regions.bytes(owner) + regions.bytes(target) + regions.bytes(queue)
            + regions.bytes(inactive);
        admit(grid.payload() + working, RegularGrid.coastBytes(size, regions));
        var result = new Inputs(new int[size], new long[size], new double[size]);
        forBands(bands, b -> {
            int next = before[b];
            for (int q = cell(b); q < cell(b + 1); q++) {
                if (queue[q] != 0) continue;
                result.destinations[next] = q;
                queue[q] = next++;
            }
        });
        for (int k = 0; k < inactive.length; k++) {
            if ((k & 4095) == 0) grid.control.check();
            contribute(inactive[k], result);
        }
        return result;
    }

    private int cell(int band) { return (int) Math.min(grid.cells, (long) band * BAND_CELLS); }

    private void contribute(int id, Inputs result) {
        int p = owner[id], q = target[id] - 1, dest = queue[q], to = grid.controlAt(q);
        Bounds box = grid.cell(p);
        boolean active = grid.st.active(to);
        long count = 0;
        double weight = 0;
        for (int z = box.z0(); z < box.z1(); z++) {
            for (int x = box.x0(); x < box.x1(); x++) {
                if (component(p, box, x, z) != id) continue;
                count++;
                if (active) continue;
                var site = grid.domain.source().exactSample(x, z);
                if (site == null || site.kind() != Kind.OWNED || !(site.base().runoff() >= 0)
                        || !Double.isFinite(site.base().runoff())) {
                    throw new Refusal(Reason.INVALID_ACCOUNTING, "invalid coastal runoff at " + x + ", " + z);
                }
                weight += site.base().runoff();
            }
        }
        if (!active) grid.pins.set(q);
        result.area[dest] = Math.addExact(result.area[dest], count);
        result.weight[dest] += active ? count * (double) grid.st.runoff[to] : weight;
    }
}
