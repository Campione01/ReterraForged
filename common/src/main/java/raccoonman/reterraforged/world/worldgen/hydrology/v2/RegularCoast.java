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

    private final RegularGrid grid;
    private final long material;
    // Zero denotes no land, negative the component of a uniform land support,
    // positive a one-based offset into labels. Component IDs start at one.
    private final int[] index, labels;
    private final int[] owner, target, queue;
    private int tail;

    static Inputs attach(RegularGrid grid, long material) {
        return new RegularCoast(grid, material).route();
    }

    private void admit(long resident, long extra) {
        long total = resident + extra + 4096;
        AllocationAdmission.forward(grid.domain.graphAdmission(), total, resident, material, Allocation.REQUIRED);
        grid.censusPeak = Math.max(grid.censusPeak, total);
    }

    private RegularCoast(RegularGrid grid, long material) {
        this.grid = grid;
        this.material = material;
        int mixed = 0, biggest = 0;
        for (int p = 0; p < grid.cells; p++) {
            if ((p & 4095) == 0) grid.control.check();
            long land = grid.census.land(p);
            if (land == 0) continue;
            long area = grid.cell(p).area();
            if (land < area) {
                mixed = Math.toIntExact(mixed + area);
                biggest = Math.max(biggest, (int) area);
            }
        }
        long directory = 4L * (grid.cells + (long) mixed);
        admit(grid.payload(), directory + 4L * biggest);
        index = new int[grid.cells];
        labels = new int[mixed];
        int size = Math.addExact(label(new int[biggest]), 1);
        int slots = Math.max(size, grid.cells);
        admit(grid.payload() + directory, 8L * size + 4L * slots);
        owner = new int[size];
        target = new int[size];
        queue = new int[slots];
        for (int p = 0; p < grid.cells; p++) {
            if ((p & 4095) == 0) grid.control.check();
            if (index[p] < 0) owner[-index[p]] = p;
            if (index[p] <= 0) continue;
            int at = index[p] - 1, end = at + (int) grid.cell(p).area();
            for (; at < end; at++) {
                if ((at & 4095) == 0) grid.control.check();
                if (labels[at] > 0) owner[labels[at]] = p;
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

    private int label(int[] scratch) {
        int count = 0, start = 0;
        for (int p = 0; p < grid.cells; p++) {
            if ((p & 4095) == 0) grid.control.check();
            long land = grid.census.land(p);
            if (land == 0) continue;
            Bounds box = grid.cell(p);
            if (land == box.area()) {
                index[p] = -(++count);
                continue;
            }
            index[p] = start + 1;
            int width = box.x1() - box.x0(), height = box.z1() - box.z0();
            mark(box, start, width);
            int found = 0;
            for (int i = 0; i < box.area(); i++) {
                if ((i & 4095) == 0) grid.control.check();
                if (labels[start + i] != -1) continue;
                labels[start + i] = ++count;
                scratch[0] = i;
                int used = 1;
                for (int k = 0; k < used; k++) {
                    if ((k & 4095) == 0) grid.control.check();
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
            if (found != land) throw new Refusal(Reason.INVALID_ACCOUNTING, "coastal census mismatch " + box);
            start += (int) box.area();
        }
        return count;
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

    private Inputs route() {
        for (int id = 1; id < owner.length; id++) {
            if ((id & 1023) == 0) grid.control.check();
            int q = seed(id);
            if (q >= 0) assign(id, q + 1);
        }
        spread(0);
        int head = tail;
        for (int id = 1; id < owner.length; id++) {
            if ((id & 1023) == 0) grid.control.check();
            if (target[id] != 0) continue;
            int pin = outlet(id);
            if (pin >= 0) assign(id, pin + 1);
        }
        spread(head);

        // Reuse the retired queue as a sparse destination directory. The
        // census already accounts for the land of active material supports.
        for (int q = 0; q < grid.cells; q++) {
            if ((q & 16383) == 0) grid.control.check();
            queue[q] = -1;
        }
        for (int id = 1; id < owner.length; id++) {
            if ((id & 4095) == 0) grid.control.check();
            int p = owner[id];
            if (grid.st.active(grid.controlAt(p))) continue;
            if (target[id] == 0) throw new Refusal(Reason.NO_LEGAL_ROUTE, "no registered coastal outlet " + grid.cell(p));
            queue[target[id] - 1] = 0;
        }
        int size = 0;
        for (int q = 0; q < grid.cells; q++) {
            if ((q & 16383) == 0) grid.control.check();
            if (queue[q] == 0) queue[q] = size++;
        }
        long working = 4L * (index.length + (long) labels.length + owner.length + target.length + queue.length);
        admit(grid.payload() + working, 20L * size);
        var result = new Inputs(new int[size], new long[size], new double[size]);
        for (int q = 0; q < grid.cells; q++) {
            if ((q & 16383) == 0) grid.control.check();
            if (queue[q] >= 0) result.destinations[queue[q]] = q;
        }
        for (int id = 1; id < owner.length; id++) {
            if ((id & 4095) == 0) grid.control.check();
            if (!grid.st.active(grid.controlAt(owner[id]))) contribute(id, result);
        }
        return result;
    }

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
        if (!active) grid.pins[q] = true;
        result.area[dest] = Math.addExact(result.area[dest], count);
        result.weight[dest] += active ? count * (double) grid.st.runoff[to] : weight;
    }
}
