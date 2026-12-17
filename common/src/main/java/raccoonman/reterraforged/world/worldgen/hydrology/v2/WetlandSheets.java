package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

/** Certifies four-connected relict water on the final, quantized block terrain. */
final class WetlandSheets {
    private WetlandSheets() {}

    /** All members of a single relict have the same source and quantized water plane. */
    static Paged open(BlockCompositionAssembly.Lease lease, WetKind kind, int level) {
        if (kind != WetKind.DRY && kind != WetKind.WETLAND && kind != WetKind.OXBOW && kind != WetKind.OPEN_BRANCH) {
            throw new IllegalArgumentException("Relict water kind");
        }
        lease.reserveRequired(Paged.PART, Paged.BASE);
        var ground = new Paged(lease, kind, level);
        lease.allocated(Paged.PART, Paged.CURSOR);
        return ground;
    }

    record Summary(int count, int wetColumns, int dryMembers) {}

    /**
     * Each 8 x 8 ground page is also its own AVL directory entry. Once the footprint is complete,
     * thread the pages in key order and interleave their rows to recover the original signed z,x walk.
     * A halo cell may be visited before it becomes a member of a later piece.
     */
    private static final class Page {
        final long key;
        final int[] top = new int[64], sheet = new int[64];
        long present, members, wet, allowed, matching, mouth, drySurface;
        Page left, right, next;
        int height = 1;

        Page(long key) {
            this.key = key;
            Arrays.fill(top, NO_Y);
        }

        private static int height(Page p) { return p == null ? 0 : p.height; }
        private void update() { height = 1 + Math.max(height(left), height(right)); }

        private Page rotateLeft() {
            Page p = right;
            right = p.left;
            p.left = this;
            update();
            p.update();
            return p;
        }

        private Page rotateRight() {
            Page p = left;
            left = p.right;
            p.right = this;
            update();
            p.update();
            return p;
        }

        Page insert(Page page) {
            if (page.key < key) left = left == null ? page : left.insert(page);
            else right = right == null ? page : right.insert(page);
            update();
            if (height(left) - height(right) > 1) {
                if (page.key > left.key) left = left.rotateLeft();
                return rotateRight();
            }
            if (height(right) - height(left) > 1) {
                if (page.key < right.key) right = right.rotateRight();
                return rotateLeft();
            }
            return this;
        }

        Page thread(Page after) {
            next = right == null ? after : right.thread(after);
            return left == null ? this : left.thread(this);
        }
    }

    private static final class Queue {
        static final int CAPACITY = 256;
        final long[] keys = new long[CAPACITY];
        Queue next;
    }

    static final class Paged implements AutoCloseable {
        private static final String PART = "wetland";
        // 32-byte header allowance plus 16-aligned payload. The cursor has nine references
        // (8 bytes each), three longs, eleven ints and a flag. Reserve the three-int summary up front.
        private static final long CURSOR = 176, SUMMARY = 48, BASE = CURSOR + SUMMARY;

        private static long pageBytes() {
            // Eight longs, five references (including the directory), one int and two arrays.
            return Math.addExact(144L, Math.multiplyExact(2L, BlockCompositionAssembly.Lease.array(64L * Integer.BYTES)));
        }

        private static long queueBytes() {
            return Math.addExact(48L, BlockCompositionAssembly.Lease.array(Queue.CAPACITY * (long) Long.BYTES));
        }

        static long bytes(long pages, long queues) {
            if (pages < 0 || queues < 0) throw new IllegalArgumentException("Negative wetland page count");
            long columns = Math.multiplyExact(pages, pageBytes());
            return Math.addExact(BASE, Math.addExact(columns, Math.multiplyExact(queues, queueBytes())));
        }

        private final BlockCompositionAssembly.Lease lease;
        private final WetKind kind;
        private final int level;
        private Page root, first, band, current, recent;
        private Queue fifo;
        private Summary summary;
        private long retained = BASE, bits, checks;
        private int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        private int members, count, wetColumns, row, slot, lake = -1;
        private boolean multipleLakes;

        private Paged(BlockCompositionAssembly.Lease lease, WetKind kind, int level) {
            this.lease = lease;
            this.kind = kind;
            this.level = level;
        }

        long bytes() { return retained; }

        @Override
        public void close() {
            if (retained == 0) return;
            root = first = band = current = recent = null;
            fifo = null;
            long unused = summary == null ? SUMMARY : 0;
            summary = null;
            long live = retained - unused;
            retained = 0;
            if (unused != 0) lease.releaseReserved(PART, unused);
            lease.retire(PART, live);
        }

        private Page find(long key) {
            if (recent != null && recent.key == key) return recent;
            Page p = root;
            while (p != null && p.key != key) p = key < p.key ? p.left : p.right;
            recent = p;
            return p;
        }

        private static long pageKey(int x, int z) { return BlockWindow.key(x >> 3, z >> 3); }
        private static int index(int x, int z) { return ((z & 7) << 3) | (x & 7); }

        private void mark(int x, int z, boolean member) {
            long key = pageKey(x, z);
            Page page = find(key);
            if (page == null) {
                long bytes = pageBytes(), total = Math.addExact(retained, bytes);
                lease.reserveRequired(PART, bytes);
                page = new Page(key);
                root = root == null ? page : root.insert(page);
                recent = page;
                retained = total;
                lease.allocated(PART, bytes);
            }
            long bit = 1L << index(x, z);
            page.present |= bit;
            if (member && (page.members & bit) == 0) {
                members = Math.incrementExact(members);
                page.members |= bit;
            }
        }

        void include(PointMembershipIndex.Coverage piece, SolveControl control) {
            if (first != null || retained == 0) throw new IllegalStateException("Closed wetland footprint");
            var bounds = piece.bounds();
            if (bounds.minX() == Integer.MIN_VALUE || bounds.minZ() == Integer.MIN_VALUE
                    || bounds.maxX() == Integer.MAX_VALUE || bounds.maxZ() == Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Wetland halo outside block coordinates");
            }
            // The dense window included the full piece bounds and halo, even for an empty band.
            minX = Math.min(minX, bounds.minX() - 1);
            minZ = Math.min(minZ, bounds.minZ() - 1);
            maxX = Math.max(maxX, bounds.maxX() + 1);
            maxZ = Math.max(maxZ, bounds.maxZ() + 1);
            for (int z = bounds.minZ(); z <= bounds.maxZ(); z++) {
                control.check();
                int left = bounds.minX(), right = bounds.maxX();
                if (piece instanceof PointMembershipIndex.Band b && b.z0() != b.z1()) {
                    // Restrict a diagonal band to this row's possible centers. One extra block on
                    // both axes covers interpolation roundoff. station() remains the membership test.
                    double radius = Math.max(b.r0(), b.r1()) + 1;
                    double a = (z - b.z0() - radius) / (b.z1() - b.z0());
                    double c = (z - b.z0() + radius) / (b.z1() - b.z0());
                    double x0 = b.x0() + (b.x1() - b.x0()) * Math.clamp(a, 0.0, 1.0);
                    double x1 = b.x0() + (b.x1() - b.x0()) * Math.clamp(c, 0.0, 1.0);
                    left = Math.max(left, (int) Math.floor(Math.min(x0, x1) - radius));
                    right = Math.min(right, (int) Math.ceil(Math.max(x0, x1) + radius));
                }
                for (int x = left; x <= right; x++) {
                    if (Double.isNaN(piece.station(x, z))) continue;
                    mark(x, z, true);
                    mark(x, z - 1, false);
                    mark(x - 1, z, false);
                    mark(x + 1, z, false);
                    mark(x, z + 1, false);
                }
            }
        }

        void rewind() {
            if (first == null && root != null) first = root.thread(null);
            band = current = first;
            row = 0;
            checks = 0;
            bits = current == null ? 0 : current.present & 0xffL;
        }

        boolean next(SolveControl control) {
            return next(control, 12); // Measurement and placement poll every 4096 dense cells.
        }

        private boolean next(SolveControl control, int shift) {
            while (bits == 0 && current != null) {
                current = current.next;
                if (current == null || BlockWindow.z(current.key) != BlockWindow.z(band.key)) {
                    if (row == 56) {
                        row = 0;
                        band = current;
                    } else {
                        row += 8;
                        current = band;
                    }
                }
                if (current != null) bits = current.present & (0xffL << row);
            }
            if (current == null) {
                if (minX <= maxX) checkThrough(control, maxX, maxZ, shift);
                return false;
            }
            slot = Long.numberOfTrailingZeros(bits);
            checkThrough(control, x(), z(), shift);
            bits &= bits - 1;
            return true;
        }

        private void checkThrough(SolveControl control, int x, int z, int shift) {
            long width = (long) maxX - minX + 1;
            // The zero-based index fits an unsigned long even across the entire signed coordinate range.
            long index = ((long) z - minZ) * width + ((long) x - minX);
            long due = (index >>> shift) + 1;
            if (checks >= due) return;
            // Replay every dense checkpoint, never the intervening cells. A window too large for
            // BlockWindow has no dense precedent. Poll once per crossing there, even for a huge gap.
            if (width > Integer.MAX_VALUE / ((long) maxZ - minZ + 1)) checks = due - 1;
            while (checks < due) {
                control.check();
                checks++;
            }
        }

        int x() { return (BlockWindow.x(current.key) << 3) | (slot & 7); }
        int z() { return (BlockWindow.z(current.key) << 3) | (slot >> 3); }
        boolean member() { return (current.members & (1L << slot)) != 0; }
        int solid() { return current.top[slot]; }
        boolean dry() { return (current.wet & (1L << slot)) == 0; }
        boolean drySurface() { return (current.drySurface & (1L << slot)) != 0; }
        boolean admitted() { return allowed(current, 1L << slot); }
        int sheet() { return current.sheet[slot] > 0 ? current.sheet[slot] - 1 : -1; }
        int water() { return sheet() < 0 ? NO_Y : level; }

        void measure(int solid, WetKind wet) {
            current.top[slot] = solid;
            if (wet != WetKind.DRY) current.wet |= 1L << slot;
        }

        void riverMouth() { current.mouth |= 1L << slot; }

        void matchingLake(int candidate) {
            if (lake >= 0 && lake != candidate) multipleLakes = true;
            lake = candidate;
            current.matching |= 1L << slot;
            current.allowed |= 1L << slot;
        }

        void land(boolean admitted, boolean drySurface) {
            if (admitted) current.allowed |= 1L << slot;
            if (drySurface) current.drySurface |= 1L << slot;
        }

        private boolean allowed(Page p, long bit) {
            // A certified native oxbow lake keeps its original interval and dry fringe.
            return (p.allowed & bit) != 0 && (lake < 0 || !multipleLakes && (p.matching & bit) != 0);
        }

        private boolean candidate(Page p, int i, long bit) {
            return (p.members & bit) != 0 && allowed(p, bit) && level != NO_Y
                && (p.wet & ~p.matching & bit) == 0 && p.top[i] != NO_Y && p.top[i] < level;
        }

        private Queue newQueue() {
            long bytes = queueBytes(), total = Math.addExact(retained, bytes);
            lease.reserveRequired(PART, bytes);
            Queue queue = new Queue();
            retained = total;
            lease.allocated(PART, bytes);
            return queue;
        }

        Summary certify(SolveControl control) {
            if (summary != null) return summary;
            if (kind != WetKind.DRY) {
                for (rewind(); next(control, 13); ) { // Dense seed scan polls every 8192 cells.
                    if (current.sheet[slot] == 0 && candidate(current, slot, 1L << slot)) flood(control);
                }
            }
            summary = new Summary(count, wetColumns, members - wetColumns);
            lease.allocated(PART, SUMMARY);
            return summary;
        }

        // 0 means unseen, -1 means enqueued but not accepted. No page commits independently.
        private void flood(SolveControl control) {
            if (fifo == null) fifo = newQueue();
            Queue head = fifo, tail = fifo;
            current.sheet[slot] = -1;
            head.keys[0] = BlockWindow.key(x(), z());
            int size = 1;
            boolean sealed = true, joinsRiver = false;
            for (int at = 0; at < size; at++) {
                if ((at & 8191) == 0) control.check();
                if (at != 0 && at % Queue.CAPACITY == 0) head = head.next;
                long key = head.keys[at % Queue.CAPACITY];
                int x = BlockWindow.x(key), z = BlockWindow.z(key);
                Page page = find(pageKey(x, z));
                if (kind == WetKind.WETLAND && (long) page.top[index(x, z)] + 1 != level) sealed = false;
                for (int side = 0; side < 4; side++) {
                    // Same north, west, east, south order as BlockWindow.neighbor.
                    int nx = side == 1 ? x - 1 : side == 2 ? x + 1 : x;
                    int nz = side == 0 ? z - 1 : side == 3 ? z + 1 : z;
                    long neighbor = pageKey(nx, nz);
                    Page p = neighbor == page.key ? page : find(neighbor);
                    int i = index(nx, nz);
                    long bit = 1L << i;
                    if (p == null || p.top[i] == NO_Y) {
                        sealed = false;
                    } else if ((p.mouth & bit) != 0) {
                        joinsRiver = true;
                    } else if ((p.wet & ~p.matching & bit) != 0) {
                        sealed = false;
                    } else if (p.top[i] < level) {
                        if (!candidate(p, i, bit)) {
                            sealed = false;
                        } else if (p.sheet[i] == 0) {
                            if (size % Queue.CAPACITY == 0) {
                                if (tail.next == null) tail.next = newQueue();
                                tail = tail.next;
                            }
                            tail.keys[size % Queue.CAPACITY] = BlockWindow.key(nx, nz);
                            p.sheet[i] = -1;
                            size = Math.incrementExact(size);
                        }
                    }
                }
            }
            if (!sealed || kind == WetKind.OPEN_BRANCH && !joinsRiver) return;
            count = Math.incrementExact(count);
            wetColumns = Math.addExact(wetColumns, size);
            head = fifo;
            for (int at = 0; at < size; at++) {
                if (at != 0 && at % Queue.CAPACITY == 0) head = head.next;
                long key = head.keys[at % Queue.CAPACITY];
                int x = BlockWindow.x(key), z = BlockWindow.z(key);
                find(pageKey(x, z)).sheet[index(x, z)] = count;
            }
        }
    }

    /**
     * Existing water and missing ground are separate from historical membership. A registered neck supplies
     * the physical level of a candidate. Only admitted wetland columns may be newly wetted.
     */
    record Ground(BlockWindow window, int[] solidTop, byte[] independentWet, boolean[] permitted, long[] source, int[] level) {
        Ground {
            int n = window.size();
            if (solidTop.length != n || independentWet.length != n || permitted.length != n
                    || source.length != n || level.length != n) {
                throw new IllegalArgumentException("Wetland window shape");
            }
        }

        private boolean dry(int q) {
            return independentWet[q] == WetKind.DRY.code;
        }

        private boolean candidate(int q, boolean[] matchingLake) {
            return permitted[q] && source[q] != NO_KEY && level[q] != NO_Y
                && (dry(q) || matchingLake != null && matchingLake[q])
                && solidTop[q] != NO_Y && solidTop[q] < level[q];
        }
    }

    static final class Sheets {
        private final BlockWindow window;
        private final int[] water, sheet;
        private final int count, wetColumns, dryMembers;

        private Sheets(BlockWindow window, int[] water, int[] sheet, int count, int wetColumns, int dryMembers) {
            this.window = window;
            this.water = water;
            this.sheet = sheet;
            this.count = count;
            this.wetColumns = wetColumns;
            this.dryMembers = dryMembers;
        }

        int waterAt(int x, int z) {
            int q = window.at(x, z);
            return q < 0 ? NO_Y : water[q];
        }

        int sheetAt(int x, int z) {
            int q = window.at(x, z);
            return q < 0 ? -1 : sheet[q];
        }

        int count() { return count; }
        int wetColumns() { return wetColumns; }
        int dryMembers() { return dryMembers; }
    }

    static Sheets certify(Ground ground, SolveControl control) {
        return certify(ground, WetKind.WETLAND, null, null, control);
    }

    /** A standing oxbow may already carry the same lake plane. A branch needs an admitted river mouth. */
    static Sheets certify(Ground ground, WetKind kind, boolean[] matchingLake, boolean[] riverMouth, SolveControl control) {
        int n = ground.window.size();
        if (kind != WetKind.WETLAND && kind != WetKind.OXBOW && kind != WetKind.OPEN_BRANCH
            || matchingLake != null && (kind != WetKind.OXBOW || matchingLake.length != n)
            || riverMouth != null && (kind != WetKind.OPEN_BRANCH || riverMouth.length != n)) {
            throw new IllegalArgumentException("Relict water window shape");
        }
        int[] water = new int[n], sheet = new int[n], queue = new int[n];
        boolean[] seen = new boolean[n];
        Arrays.fill(water, NO_Y);
        Arrays.fill(sheet, -1);
        int count = 0, wetColumns = 0, members = 0;
        for (int seed = 0; seed < n; seed++) {
            if ((seed & 8191) == 0) control.check();
            if (ground.source[seed] != NO_KEY) members++;
            if (seen[seed] || !ground.candidate(seed, matchingLake)) continue;
            long source = ground.source[seed];
            int level = ground.level[seed];
            seen[seed] = true;
            queue[0] = seed;
            int size = 1;
            boolean sealed = true, joinsRiver = false;
            for (int head = 0; head < size; head++) {
                if ((head & 8191) == 0) control.check();
                int q = queue[head];
                if (kind == WetKind.WETLAND && (long) ground.solidTop[q] + 1 != level) sealed = false;
                for (int side = 0; side < 4; side++) {
                    int neighbor = ground.window.neighbor(q, side);
                    if (neighbor < 0 || ground.solidTop[neighbor] == NO_Y) {
                        sealed = false;
                    } else if (riverMouth != null && riverMouth[neighbor]) {
                        joinsRiver = true;
                    } else if (!ground.dry(neighbor) && (matchingLake == null || !matchingLake[neighbor])) {
                        sealed = false;
                    } else if (ground.solidTop[neighbor] < level) {
                        if (ground.source[neighbor] != source || ground.level[neighbor] != level
                                || !ground.candidate(neighbor, matchingLake)) {
                            sealed = false;
                        } else if (!seen[neighbor]) {
                            seen[neighbor] = true;
                            queue[size++] = neighbor;
                        }
                    }
                }
            }
            if (!sealed || kind == WetKind.OPEN_BRANCH && !joinsRiver) continue;
            for (int i = 0; i < size; i++) {
                int q = queue[i];
                water[q] = level;
                sheet[q] = count;
            }
            wetColumns += size;
            count++;
        }
        return new Sheets(ground.window, water, sheet, count, wetColumns, members - wetColumns);
    }
}

