package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.function.IntConsumer;

/** Exact ownership, surveyed ground, and current active-line gates for one parent Flow edge. */
final class EpochPlanformCorridor implements Planform.EpochCorridor {
    private final AdaptiveEpochInput.Candidate candidate;
    private final Index active;
    private final SolveControl control;

    EpochPlanformCorridor(AdaptiveEpochInput.Candidate candidate, Index active, SolveControl control) {
        this.candidate = candidate;
        this.active = active;
        this.control = control;
    }

    @Override
    public double permittedMove(long reach, int station, double x, double z, double dx, double dz) {
        var field = candidate.support();
        double previous = field.ground(x, z);
        for (double part = 1; part >= 0.125; part *= 0.5) {
            double next = field.ground(x + part * dx, z + part * dz);
            if (noHigher(next, previous)) return part;
        }
        return 0;
    }

    @Override
    public boolean permitsSegment(Planform.EpochReach reach, int first, int last,
                                  double ax, double az, double bx, double bz) {
        double aw = reach.fullWidth(first), bw = reach.fullWidth(last);
        var field = candidate.support();
        var segment = new Segment(ax, az, bx, bz, reach.anchor(first), reach.anchor(last));
        if (active.intersects(candidate.reach().from(), segment)) return false;
        if (last != first + 1) return permitsCutoff(reach.basin, reach.water(last), aw, bw, segment);
        if (!field.legal(reach.basin, ax, az, aw, bx, bz, bw)) return false;
        if (ax == reach.x(first) && az == reach.z(first) && bx == reach.x(last) && bz == reach.z(last)) {
            return true;
        }
        double length = Math.hypot(bx - ax, bz - az);
        double oldDx = reach.x(last) - reach.x(first), oldDz = reach.z(last) - reach.z(first);
        double oldLength = Math.hypot(oldDx, oldDz);
        int steps = (int) Math.ceil(length);
        for (int i = 0; i <= steps; i++) {
            if ((i & 63) == 0) control.check();
            double at = (double) i / steps;
            double width = lerp(aw, bw, at);
            double x = lerp(ax, bx, at), z = lerp(az, bz, at);
            for (int bank = -1; bank <= 1; bank++) {
                double offset = bank * width * 0.5;
                double ground = field.ground(x - offset * (bz - az) / length, z + offset * (bx - ax) / length);
                double oldX = lerp(reach.x(first), reach.x(last), at) - offset * oldDz / oldLength;
                double oldZ = lerp(reach.z(first), reach.z(last), at) + offset * oldDx / oldLength;
                if (!noHigher(ground, field.ground(oldX, oldZ))) return false;
            }
        }
        return true;
    }

    private boolean permitsCutoff(long basin, double water, double aw, double bw, Segment segment) {
        // A proposed bypass must already have clearance for the configured bed over its whole wetted footprint.
        if (!Double.isFinite(candidate.cutoffDepth())) return false;
        double awWide = aw * candidate.cutoffWidthScale(), bwWide = bw * candidate.cutoffWidthScale();
        var field = candidate.support();
        if (!field.legal(basin, segment.ax, segment.az, awWide, segment.bx, segment.bz, bwWide)) return false;
        double dx = segment.bx - segment.ax, dz = segment.bz - segment.az, length2 = dx * dx + dz * dz;
        double radius = 0.5 * Math.max(awWide, bwWide) + Math.sqrt(0.5), radius2 = radius * radius;
        double bed = water - candidate.cutoffDepth();
        int fromZ = (int) Math.ceil(Math.min(segment.az, segment.bz) - radius);
        int toZ = (int) Math.floor(Math.max(segment.az, segment.bz) + radius);
        int fromX = (int) Math.ceil(Math.min(segment.ax, segment.bx) - radius);
        int toX = (int) Math.floor(Math.max(segment.ax, segment.bx) + radius);
        for (int z = fromZ; z <= toZ; z++) {
            control.check();
            for (int x = fromX; x <= toX; x++) {
                double at = Math.clamp(((x - segment.ax) * dx + (z - segment.az) * dz) / length2, 0, 1);
                double sx = x - lerp(segment.ax, segment.bx, at), sz = z - lerp(segment.az, segment.bz, at);
                if (sx * sx + sz * sz <= radius2 && !noHigher(field.ground(x, z), bed)) return false;
            }
        }
        return true;
    }

    private static boolean noHigher(double ground, double previous) {
        return Double.isFinite(ground) && Double.isFinite(previous) &&
            ground <= previous + Math.max(1e-6, 8 * Math.ulp(previous));
    }

    static double lerp(double a, double b, double t) { return t == 1 ? b : a + t * (b - a); }

    record Material(double cover, double resistance, double incised) {}

    static Material material(ErosionState state, double x, double z) {
        var lattice = state.lattice;
        double u = (x - state.epochOriginX) / lattice.spacing;
        double v = (z - state.epochOriginZ) / lattice.spacing;
        int left = (int) Math.floor(u), right = (int) Math.ceil(u);
        int top = (int) Math.floor(v), bottom = (int) Math.ceil(v);
        if (left < 0 || right >= lattice.width || top < 0 || bottom >= lattice.height) return null;
        double cover = Double.POSITIVE_INFINITY, resistance = 0, incised = 0;
        for (int row = top; row <= bottom; row++) {
            for (int column = left; column <= right; column++) {
                int node = row * lattice.width + column;
                if (!state.active(node) || (state.flags[node] & (NodeFlags.LAKE | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED)) != 0 ||
                    state.floorRecord != null && state.floorRecord.step(node) != 0) return null;
                cover = Math.min(cover, state.alluvium == null ? 0 : state.alluvium[node]);
                resistance = Math.max(resistance, state.epochDrivers == null ? Math.clamp(state.kRock[node], 0, 1)
                    : state.epochDrivers.bankResistance(node));
                double weight = (1 - Math.abs(u - column)) * (1 - Math.abs(v - row));
                if ((state.flags[node] & NodeFlags.FIXED) == 0) incised += weight * Math.max(0, state.lastDrop.get(node));
            }
        }
        return new Material(cover, resistance, incised);
    }

    static double raw(AdaptiveDrainage.Source source, double x, double z) {
        int left = (int) Math.floor(x), right = (int) Math.ceil(x);
        int top = (int) Math.floor(z), bottom = (int) Math.ceil(z);
        double height = 0;
        for (int row = top; row <= bottom; row++) {
            for (int column = left; column <= right; column++) {
                var site = source.exactSample(column, row);
                if (site == null || site.kind() != AdaptiveDrainage.Kind.OWNED) return Double.NaN;
                height += (1 - Math.abs(x - column)) * (1 - Math.abs(z - row)) * site.base().elevation();
            }
        }
        return height;
    }

    record Segment(double ax, double az, double bx, double bz, long from, long to) {
        boolean conflicts(Segment other) {
            return conflicts(other.ax, other.az, other.bx, other.bz, other.from, other.to);
        }

        boolean conflicts(double cx, double cz, double dx, double dz, long start, long end) {
            if (same(from, ax, az, start, cx, cz)) {
                return overlaps(ax, az, bx, bz, dx, dz);
            }
            if (same(from, ax, az, end, dx, dz)) {
                return overlaps(ax, az, bx, bz, cx, cz);
            }
            if (same(to, bx, bz, start, cx, cz)) {
                return overlaps(bx, bz, ax, az, dx, dz);
            }
            if (same(to, bx, bz, end, dx, dz)) {
                return overlaps(bx, bz, ax, az, cx, cz);
            }
            return EpochPlanformMotion.epochIntersects(ax, az, bx, bz, cx, cz, dx, dz);
        }

        private static boolean same(long a, double ax, double az, long b, double bx, double bz) {
            return a >= 0 && a == b && ax == bx && az == bz;
        }

        private static boolean overlaps(double x, double z, double ax, double az, double bx, double bz) {
            return EpochPlanformMotion.onLine(x, z, ax, az, bx, bz) || EpochPlanformMotion.onLine(x, z, bx, bz, ax, az);
        }
    }

    /** One current route per source. Both representations, including their overlap
     * on promotion, fit the same upfront grant. */
    static final class Workspace {
        private static final int MAX_BUCKETS = 1 << 20;
        private final int[] prefix;
        private final HeapRegions regions;

        Workspace(int[] prefix) { this(prefix, HeapRegions.NONE); }

        Workspace(int[] prefix, HeapRegions regions) {
            this.prefix = prefix;
            this.regions = regions;
        }

        static int buckets(int active) {
            return Integer.highestOneBit(Math.clamp(active, 16, MAX_BUCKETS));
        }

        static long bytes(int active, int borrowed) { return bytes(active, borrowed, HeapRegions.NONE); }

        static long bytes(int active, int borrowed, HeapRegions regions) {
            // Eight bytes per reference also covers a JVM without compressed references.
            int extra = Math.max(0, active - borrowed);
            return 2048L + regions.array(4L * buckets(active)) + regions.array(8L * active) + (extra == 0 ? 0 : regions.array(4L * extra));
        }

        static long maximumBytes(AdaptiveDrainage.GraphSize graph, int borrowed) {
            return bytes(graph.active(), borrowed);
        }

        void start(int active, java.util.function.Consumer<AdaptiveDrainage.IndexCost> reserve) {
            reserve.accept(new AdaptiveDrainage.IndexCost(bytes(active, prefix == null ? 0 : prefix.length, regions), 0));
        }
    }

    static final class Index {
        private enum Source { ORIGINAL }
        private final AdaptiveDrainage.Snapshot flow;
        private final SolveControl control;
        private final int[] prefix;
        private int[] head, next;
        private Object[] which;
        private Sparse sparse;
        private final int[] east = {-1, -1, -1}, north = {-1, -1, -1};

        Index(AdaptiveDrainage.Snapshot flow, double activeArea, SolveControl control, Workspace workspace) {
            this.flow = flow;
            this.control = control;
            int active = flow.orderedCount();
            prefix = workspace == null || workspace.prefix == null ? new int[0] : workspace.prefix;
            int buckets = Workspace.buckets(active);
            // The larger of the borrowed prefix and its unborrowed tail fits 16K ints.
            // The sparse heads, owners and (up to eight-byte) references use 4K ints
            // out of B. Even while promoting, 4K + B/2 <= B. No second tail is needed.
            int capacity = Math.min(buckets >>> 3, Integer.highestOneBit(active >>> 5));
            if (capacity < 8) {
                promote();
            } else if (flow instanceof RegularFlow regular && regular.channels(activeArea) > capacity) {
                // The pool would overflow and be replayed into the columns that it promotes to.
                columns(active, buckets >>> 1);
                control.liveIndex(head, next, which);
            } else {
                boolean borrowed = prefix.length >= 16 * capacity;
                next = borrowed ? new int[0] : new int[active - prefix.length];
                sparse = new Sparse(capacity, borrowed ? prefix : next);
                control.liveIndex(sparse.head, sparse.owners, sparse.routes, next);
            }
            flow.corridorSources(activeArea, control, this::add);
        }

        private void add(int from, int to) {
            if (sparse != null) {
                if (sparse.add(flow, from, to)) return;
                promote();
            }
            original(from, to);
        }

        private void original(int from, int to) {
            int slot = flow.activeSlot(from);
            double ax = flow.x(from), az = flow.z(from), bx = flow.x(to), bz = flow.z(to);
            int tier = tier(ax, az, bx, bz);
            link(slot, from, tier, cell(ax), cell(az));
            which[slot] = Source.ORIGINAL;
            include(tier, cell(ax), cell(az), bx, bz);
        }

        private void columns(int active, int buckets) {
            head = new int[buckets];
            if (next == null || next.length == 0) next = new int[Math.max(0, active - prefix.length)];
            which = new Object[active];
        }

        private void promote() {
            Sparse previous = sparse;
            sparse = null;
            int active = flow.orderedCount();
            int buckets = Workspace.buckets(active);
            columns(active, previous == null ? buckets : buckets >>> 1);
            if (previous == null) {
                control.liveIndex(head, next, which);
                return;
            }
            // Keep the old dedicated columns in the owner's IDLE credit until their last
            // read. previous.data is either the already charged prefix or this same next.
            control.liveIndex(head, next, which, previous.head, previous.owners, previous.routes);
            try {
                // An internal layout change is not a logical source checkpoint. Replay
                // is bounded by the sparse capacity (at most MAX_BUCKETS / 8 owners).
                for (int i = 0; i < previous.size; i++) {
                    int from = previous.owners[i];
                    if (previous.routes[i] == null) original(from, flow.receiver(from));
                    else put(from, previous.routes[i]);
                }
            } finally {
                control.liveIndex(head, next, which);
            }
        }

        private static int cell(double coordinate) { return (int) Math.floor(coordinate / 64.0); }

        private static int tier(double ax, double az, double bx, double bz) {
            double span = Math.max(Math.abs(ax - bx), Math.abs(az - bz));
            return span <= 64 ? 0 : span <= 256 ? 1 : 2;
        }

        private int bucket(int tier, int x, int z) {
            int length = head.length >> (tier == 0 ? 1 : 2);
            int offset = tier == 0 ? 0 : head.length - (3 - tier) * length;
            return offset + (PlanformGeometry.Grid.hash(x, z) & (length - 1));
        }

        private void link(int slot, int from, int tier, int x, int z) {
            int shift = 2 * tier;
            int key = bucket(tier, x >> shift, z >> shift);
            if (slot < prefix.length) prefix[slot] = head[key];
            else next[slot - prefix.length] = head[key];
            head[key] = from + 1;
        }

        private void include(int tier, int x, int z, double ax, double az) {
            east[tier] = Math.max(east[tier], Math.abs(cell(ax) - x));
            north[tier] = Math.max(north[tier], Math.abs(cell(az) - z));
        }

        void put(int from, Planform.EpochReach reach) {
            if (sparse != null) {
                if (sparse.replace(from, reach)) return;
                promote();
            }
            int slot = flow.activeSlot(from);
            int to = flow.receiver(from), x = cell(flow.x(from)), z = cell(flow.z(from));
            int tier = to < 0 ? 0 : tier(flow.x(from), flow.z(from), flow.x(to), flow.z(to));
            if (which[slot] == null) link(slot, from, tier, x, z);
            for (int i = 0; i < reach.size(); i++) include(tier, x, z, reach.x(i), reach.z(i));
            which[slot] = reach;
        }

        boolean intersects(int owner, Segment segment) {
            return intersects(owner, segment, null);
        }

        boolean intersects(int owner, Segment segment, IntConsumer visitedRoute) {
            int x0 = cell(Math.min(segment.ax, segment.bx)), x1 = cell(Math.max(segment.ax, segment.bx));
            int z0 = cell(Math.min(segment.az, segment.bz)), z1 = cell(Math.max(segment.az, segment.bz));
            if (sparse != null) return sparse.intersects(flow, owner, segment, x0, x1, z0, z1, visitedRoute);
            for (int tier = 0; tier < east.length; tier++) {
                if (east[tier] < 0) continue;
                // A segment overlapping the old inclusive cell envelope can only have
                // its source inside this dilation. Arithmetic shifts floor negative cells.
                int shift = 2 * tier;
                int left = (x0 - east[tier]) >> shift, right = (x1 + east[tier]) >> shift;
                int top = (z0 - north[tier]) >> shift, bottom = (z1 + north[tier]) >> shift;
                for (int z = top; z <= bottom; z++) {
                    for (int x = left; x <= right; x++) {
                        int entry = head[bucket(tier, x, z)];
                        while (entry != 0) {
                            int from = entry - 1, slot = flow.activeSlot(from);
                            entry = slot < prefix.length ? prefix[slot] : next[slot - prefix.length];
                            if (from == owner || (cell(flow.x(from)) >> shift) != x || (cell(flow.z(from)) >> shift) != z) continue;
                            Object current = which[slot];
                            if (current == Source.ORIGINAL) {
                                int to = flow.receiver(from);
                                if (conflicts(segment, x0, x1, z0, z1, flow.x(from), flow.z(from), flow.x(to), flow.z(to),
                                        flow.nodeKey(from), flow.nodeKey(to))) return true;
                            } else {
                                var route = (Planform.EpochReach) current;
                                if (visitedRoute != null) visitedRoute.accept(from);
                                for (int i = 1; i < route.size(); i++) {
                                    if (conflicts(segment, x0, x1, z0, z1, route.x(i - 1), route.z(i - 1), route.x(i), route.z(i),
                                            route.anchor(i - 1), route.anchor(i))) return true;
                                }
                            }
                        }
                    }
                }
            }
            return false;
        }

        private static boolean conflicts(Segment test, int x0, int x1, int z0, int z1, double ax, double az,
                                         double bx, double bz, long from, long to) {
            if (cell(Math.min(ax, bx)) > x1 || cell(Math.max(ax, bx)) < x0
                || cell(Math.min(az, bz)) > z1 || cell(Math.max(az, bz)) < z0) return false;
            return test.conflicts(ax, az, bx, bz, from, to);
        }

        /** Direct 64-block bins for sparse river networks. A source occupies its current
         * inclusive cell rectangle. The same fixed pool recycles links after a move. */
        private static final class Sparse {
            private final int[] head, owners, data;
            private final Planform.EpochReach[] routes;
            private int size, end, free, remaining;

            Sparse(int capacity, int[] data) {
                this.data = data;
                head = new int[capacity];
                owners = new int[capacity];
                routes = new Planform.EpochReach[capacity];
                // Five original fields per row, then four ints per cell link. A dirty
                // borrowed array is safe: only initialized links are reachable from head.
                end = 5 * capacity;
                remaining = (16 * capacity - end) / 4;
            }

            boolean add(AdaptiveDrainage.Snapshot flow, int from, int to) {
                if (size == owners.length) return false;
                // Snapshot sites are exact integer block coordinates, including negatives.
                int ax = (int) flow.x(from), az = (int) flow.z(from);
                int bx = (int) flow.x(to), bz = (int) flow.z(to);
                int left = Math.min(ax, bx) >> 6, right = Math.max(ax, bx) >> 6;
                int top = Math.min(az, bz) >> 6, bottom = Math.max(az, bz) >> 6;
                if (!fits(left, right, top, bottom, remaining)) return false;
                int id = size++, at = 5 * id;
                owners[id] = from;
                data[at] = ax;
                data[at + 1] = az;
                data[at + 2] = bx;
                data[at + 3] = bz;
                data[at + 4] = to;
                insert(id, left, right, top, bottom);
                return true;
            }

            private static boolean fits(int left, int right, int top, int bottom, int available) {
                return 1L + right - left <= available / (1L + bottom - top);
            }

            boolean replace(int from, Planform.EpochReach reach) {
                int id = Arrays.binarySearch(owners, 0, size, from);
                if (id < 0) return false; // first acceptance below the original area threshold
                int at = 5 * id;
                int left = cell(reach.x(0)), right = left, top = cell(reach.z(0)), bottom = top;
                for (int i = 1; i < reach.size(); i++) {
                    int x = cell(reach.x(i)), z = cell(reach.z(i));
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = Math.min(top, z);
                    bottom = Math.max(bottom, z);
                }
                int l = data[at], t = data[at + 1], r = data[at + 2], b = data[at + 3];
                if (routes[id] == null) {
                    // After first acceptance these four columns hold the cell rectangle.
                    int ax = l, az = t;
                    l = Math.min(ax, r) >> 6;
                    r = Math.max(ax, r) >> 6;
                    t = Math.min(az, b) >> 6;
                    b = Math.max(az, b) >> 6;
                }
                if (left != l || right != r || top != t || bottom != b) {
                    if (!fits(left, right, top, bottom, remaining + (r - l + 1) * (b - t + 1))) return false;
                    for (int z = t; z <= b; z++) {
                        for (int x = l; x <= r; x++) remove(id, x, z);
                    }
                    insert(id, left, right, top, bottom);
                }
                data[at] = left;
                data[at + 1] = top;
                data[at + 2] = right;
                data[at + 3] = bottom;
                routes[id] = reach;
                return true;
            }

            private int bucket(int x, int z) {
                return PlanformGeometry.Grid.hash(x, z) & (head.length - 1);
            }

            private void insert(int id, int left, int right, int top, int bottom) {
                for (int z = top; z <= bottom; z++) {
                    for (int x = left; x <= right; x++) {
                        int slot = free;
                        if (slot == 0) {
                            slot = end;
                            end += 4;
                        } else free = data[slot];
                        remaining--;
                        int key = bucket(x, z);
                        data[slot] = head[key];
                        data[slot + 1] = id;
                        data[slot + 2] = x;
                        data[slot + 3] = z;
                        head[key] = slot;
                    }
                }
            }

            private void remove(int id, int x, int z) {
                int key = bucket(x, z), previous = 0;
                for (int slot = head[key]; slot != 0; slot = data[slot]) {
                    if (data[slot + 1] == id && data[slot + 2] == x && data[slot + 3] == z) {
                        if (previous == 0) head[key] = data[slot];
                        else data[previous] = data[slot];
                        data[slot] = free;
                        free = slot;
                        remaining++;
                        return;
                    }
                    previous = slot;
                }
                throw new IllegalStateException("missing corridor link");
            }

            boolean intersects(AdaptiveDrainage.Snapshot flow, int owner, Segment test,
                               int x0, int x1, int z0, int z1, IntConsumer visitedRoute) {
                for (int z = z0; z <= z1; z++) {
                    for (int x = x0; x <= x1; x++) {
                        for (int slot = head[bucket(x, z)]; slot != 0; slot = data[slot]) {
                            if (data[slot + 2] != x || data[slot + 3] != z) continue;
                            int id = data[slot + 1], from = owners[id];
                            if (from == owner) continue;
                            var route = routes[id];
                            if (route == null) {
                                int at = 5 * id;
                                if (test.conflicts(data[at], data[at + 1], data[at + 2], data[at + 3],
                                        flow.nodeKey(from), flow.nodeKey(data[at + 4]))) return true;
                            } else {
                                // Both rectangles are inclusive. Their first common cell
                                // owns the full route test, even if a later cell holds the hit.
                                int at = 5 * id;
                                if (x != Math.max(x0, data[at]) || z != Math.max(z0, data[at + 1])) continue;
                                if (visitedRoute != null) visitedRoute.accept(from);
                                // A bent route's envelope is only a superset. Retain the old
                                // inclusive 64-cell filter for each individual segment.
                                for (int i = 1; i < route.size(); i++) {
                                    if (conflicts(test, x0, x1, z0, z1, route.x(i - 1), route.z(i - 1),
                                            route.x(i), route.z(i), route.anchor(i - 1), route.anchor(i))) return true;
                                }
                            }
                        }
                    }
                }
                return false;
            }
        }
    }
}
