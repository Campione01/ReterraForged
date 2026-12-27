package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/** Small still waters on the finished courses. No change to the routing, lake mask or floor. */
public final class RiverPools {
    private static final double MAX_WIDTH_BLOCKS = 14, FLAT_BLOCKS = 64, MAX_REACH_BLOCKS = 26;
    private static final int MAX_GROUP_GAP_BLOCKS = 640;
    private static final double WATER_GAP = 2 + ChannelVectors.THIN_MARGIN;
    private static final long WORK_BYTES = 96 << 10, SITE_BYTES = 1024, RETAINED_BYTES = 448;

    private final HydrologyInput in;
    private final ErosionState state;
    private final ChannelNetwork network;
    private final RiverPoolsGround ground;
    private final ChannelStarts sources;
    private final List<Site> sites = new ArrayList<>();
    private final List<Swamp> swamps = new ArrayList<>();
    private final PlanformGeometry.Grid grid = new PlanformGeometry.Grid(64, 64);
    private final PlanformGeometry.Grid groups = new PlanformGeometry.Grid(MAX_GROUP_GAP_BLOCKS, 64);
    private long reserved = WORK_BYTES;
    private int pondSites, springSites, ponds, unmarked, springs, karst, low, outside, occupied;
    private int pairs, triples, fours, rimChecks;
    private double leastGap = Double.POSITIVE_INFINITY;
    private Site firstPond, firstSpring;

    private record Swamp(int first, int limit, double score, double spacing) {}

    private static final class Site {
        final Planform.Relict pool;
        final double x, z, reach;
        final boolean spring, karst;
        double gap;
        boolean blocked, kept;

        Site(Planform.Relict pool, boolean spring, boolean karst) {
            this.pool = pool;
            this.spring = spring;
            this.karst = karst;
            int mid = pool.x.length / 2;
            x = pool.x[mid];
            z = pool.z[mid];
            double radius = 0;
            for (int i = 0; i < pool.x.length; i++) {
                radius = Math.max(radius, Math.hypot(x - pool.x[i], z - pool.z[i]) + 0.5 * pool.width[i]);
            }
            reach = radius;
        }

        String location() { return Math.round(x) + "," + Math.round(z); }
    }

    private RiverPools(HydrologyInput in, ErosionState state, ChannelNetwork network) {
        this.in = in;
        this.state = state;
        this.network = network;
        ground = new RiverPoolsGround(in, state);
        sources = ChannelStarts.forCreeks(in, state);
    }

    /** On the solve coordinator, after the courses and before packing either mode. */
    public static void apply(HydrologyInput in, ErosionState state, ChannelNetwork network) {
        apply(in, state, network, true);
    }

    /** A separate join reference needs the same water, but only the published network reports counts. */
    static void apply(HydrologyInput in, ErosionState state, ChannelNetwork network, boolean report) {
        apply(in, state, network, report, null);
    }

    static void apply(HydrologyInput in, ErosionState state, ChannelNetwork network, boolean report, Runnable grade) {
        if (!RiverPieces.LAKES.on()) {
            if (grade != null) grade.run();
            return;
        }
        var lease = in.control.riverLease();
        lease.reserveRequired(RiverTable.PART, WORK_BYTES);
        RiverPools run = null;
        try {
            run = new RiverPools(in, state, network);
            if (grade != null) {
                run.find(true, false, RiverPieces.TYPES.on());
                run.excludeWater();
                run.place(0);
                grade.run();
            }
            int first = run.sites.size();
            run.find(grade == null, true, true);
            run.excludeWater();
            run.place(first);
            long retained = RETAINED_BYTES * (run.springs + run.ponds);
            if (retained != 0) {
                lease.allocated(RiverTable.PART, retained);
                run.reserved -= retained;
            }
            if (report && Boolean.getBoolean("rtf.fluvial.memoryMetrics")) run.report(retained);
        } finally {
            lease.releaseReserved(RiverTable.PART, run == null ? WORK_BYTES : run.reserved);
        }
    }

    private void find(boolean springsHere, boolean pondsHere, boolean typedHeads) {
        for (int k = 0; k < network.streams.size(); k++) {
            in.control.check();
            Stream s = network.streams.get(k);
            if (s.nodes.length == 0 || s.forkStation >= 0 || s.mouthVertex < 2) continue;
            if (springsHere && network.reaches.get(s.reaches[0]).fromLake < 0) {
                spring(k, s, typedHeads ? kind(s, 0) : RiverTypes.NONE);
            }
            if (pondsHere) swamps(k, s);
        }
    }

    private static int kind(Stream s, int q) {
        return s.kinds == null ? RiverTypes.NONE : s.kinds.typeAt(s.param[q]);
    }

    private void spring(int river, Stream s, int type) {
        if (!Double.isFinite(s.headTaperEnd) || s.headTaperEnd >= s.terminalRepairStart) return;
        int end = ChannelNetwork.atOrAfter(s.param, s.headTaperEnd);
        if (end < 2 || end > s.mouthVertex || s.width[end] <= 1.5) return;
        if (type == RiverTypes.WADI || type == RiverTypes.MOUTH || type == RiverTypes.DESERT_GUEST) return;
        boolean pale = type == RiverTypes.KARST;
        double x = (float) s.x[0], z = (float) s.z[0];
        int node = ground.node(x, z);
        if (!ground.land(node) || state.lattice.onBorder(node)) return;
        int seed = in.network.seed;
        if (!pale && (ValueNoise.at(seed + 59, x, z) >= 0.125 || !foot(node))) return;
        double dx = s.x[1] - x, dz = s.z[1] - z, d = Math.hypot(dx, dz);
        if (!(d > 0)) return;
        double span = ValueNoise.at(seed + 61, x, z);
        double width = pale ? 6 + 2.6 * span : 3 + 0.5 * span;
        if (distance(s, end) <= width * 0.5 + 1) return;
        dx /= d;
        dz /= d;
        double axis = pale ? 4.2 : 2;
        double mx = x - dx * axis * 0.5, mz = z - dz * axis * 0.5;
        double tilt = ground.tilt(mx, mz, dx, dz, width * 0.5);
        double side = Math.copySign(1, tilt + 0.2 * ShoreCurve.noise(seed + 63, x, z, 6));
        double bow = axis * (0.21 * side + 0.12 * tilt);
        double toe = axis * 0.35 * tilt;
        var pool = line(river, Planform.OXBOW, s.water[0], 3);
        vertex(pool, 0, x - dx * axis - dz * toe, z - dz * axis + dx * toe, pale ? 6 + 1.4 * span : 3);
        vertex(pool, 1, mx - dz * bow, mz + dx * bow, width + (pale ? 0.55 : 0.2));
        vertex(pool, 2, x, z, width);
        add(pool, true, pale);
    }

    private boolean foot(int node) {
        boolean leaking = sources.leaking(state, node);
        double rise = 0, fall = 0;
        for (int k = 0; k < 8; k++) {
            int other = node + state.lattice.offset[k];
            if (!ground.land(other)) continue;
            if (sources.leaking(state, other) != leaking) return true;
            double slope = (state.z[other] - state.z[node]) * state.lattice.inverseDistance[k];
            rise = Math.max(rise, slope);
            fall = Math.max(fall, -slope);
        }
        return rise >= 0.14 && fall <= 0.08 && rise >= 2 * fall;
    }

    private void swamps(int river, Stream s) {
        double next = FLAT_BLOCKS, along = 0;
        for (int q = 1; q < s.mouthVertex; q++) {
            if ((q & 4095) == 0) in.control.check();
            along += step(s, q);
            if (along < next || s.width[q] < RiverKinds.SIDE_CHANNEL_LEAST_WIDTH_BLOCKS) continue;
            next = along + 24 + 16 * ValueNoise.at(in.network.seed + 67, s.x[q], s.z[q]);
            int type = kind(s, q);
            if (type != RiverTypes.ANASTOMOSING && type != RiverTypes.MEANDERING && type != RiverTypes.NONE) continue;
            if (s.kinds != null && s.kinds.gorgeAt(s.param[q])) continue;
            double dx = s.x[q + 1] - s.x[q - 1], dz = s.z[q + 1] - s.z[q - 1], run = Math.hypot(dx, dz);
            if (!(run > 0) || s.water[q - 1] - s.water[q + 1] > 0.0035 * run) continue;
            side(river, s, q, dx / run, dz / run);
            side(river, s, q, -dx / run, -dz / run);
        }
    }

    private void side(int river, Stream s, int q, double dx, double dz) {
        double half = s.width[q] * 0.5, water = s.water[q];
        double x = s.x[q] - dz * half, z = s.z[q] + dx * half;
        int first = sites.size();
        double hollow = pond(river, x, z, dx, dz, water);
        if (sites.size() == first) return;
        int seed = in.network.seed;
        double gap = 40 + 5 * ShoreCurve.noise(seed + 69, x, z, 30);
        double other = 42 + 5 * ShoreCurve.noise(seed + 70, x, z, 30);
        pond(river, x - gap * dx, z - gap * dz, dx, dz, water);
        pond(river, x + other * dx, z + other * dz, dx, dz, water);
        double far = gap < other ? -gap - 42 : other + 42;
        pond(river, x + far * dx, z + far * dz, dx, dz, water);
        if (sites.size() > first + 1) {
            double score = hollow + 0.025 * half + 0.2 * ShoreCurve.noise(seed + 72, x, z, 96);
            double spacing = Math.clamp(2 * in.network.meanderWavelengthWidths * s.width[q], 300, MAX_GROUP_GAP_BLOCKS);
            swamps.add(new Swamp(first, sites.size(), score, spacing));
        }
    }

    /** Without a levee mask, look for a filled depression or a wet floor below the river-side crest. */
    private double pond(int river, double x, double z, double dx, double dz, double water) {
        double crest = water, best = Double.NEGATIVE_INFINITY, across = 0;
        for (double d = 8; d <= 80; d += 8) {
            double px = x - dz * d, pz = z + dx * d;
            int i = ground.node(px, pz);
            if (!ground.land(i) || state.z[i] > water + 3 || state.z[i] < water - 1) {
                if (d <= FLAT_BLOCKS) return 0;
                break;
            }
            if (d < 48) {
                crest = Math.max(crest, state.z[i]);
                continue;
            }
            double rise = crest - state.z[i];
            boolean filled = (state.flags[i] & NodeFlags.FILLED) != 0;
            if (state.z[i] < water || !filled && rise < StoredForm.Z_QUANTUM || !ground.wet(px, pz, water)) continue;
            double score = rise + (filled ? 0.5 : 0) - 0.5 * (state.z[i] - water);
            if (score > best) {
                best = score;
                across = d;
            }
        }
        if (across == 0) return 0;
        x -= dz * across;
        z += dx * across;
        int seed = in.network.seed;
        double width = 4 + 5 * ValueNoise.at(seed + 71, x, z);
        double axis = 11 + 7 * ValueNoise.at(seed + 73, x, z);
        double bend = 4.5 + 2.5 * ShoreCurve.noise(seed + 75, x, z, 48);
        double skew = 3.5 * ShoreCurve.noise(seed + 77, x, z, 32);
        double level = Math.min(water + 0.5, state.z[ground.node(x, z)] - 0.25);
        var pool = line(river, Planform.WETLAND, level, 5);
        for (int k = 0; k < 5; k++) {
            double t = 0.5 * k - 1;
            double along = t * axis, cross = t * (skew + t * bend);
            double px = x + dx * along - dz * cross, pz = z + dz * along + dx * cross;
            if (!ground.wet(px, pz, water)) return 0;
            double taper = 1 - 0.5 * t * t + 0.1 * ShoreCurve.noise(seed + 79, px, pz, 9);
            vertex(pool, k, px, pz, width * taper);
        }
        add(pool, false, false);
        return best;
    }

    private static Planform.Relict line(int river, byte kind, double level, int count) {
        var pool = new Planform.Relict();
        pool.stream = river;
        pool.kind = kind;
        pool.cutoff = -1;
        pool.x = new double[count];
        pool.z = new double[count];
        pool.width = new double[count];
        pool.depth = new double[count];
        pool.level = (float) level;
        return pool;
    }

    private void vertex(Planform.Relict pool, int k, double x, double z, double width) {
        pool.x[k] = (float) x;
        pool.z[k] = (float) z;
        pool.width[k] = (float) (2 * RiverSection.halfWidth(width, in.read.minHalfWidth));
        pool.depth[k] = 1;
        if (k > 0) pool.length += Math.hypot(pool.x[k] - pool.x[k - 1], pool.z[k] - pool.z[k - 1]);
    }

    private void add(Planform.Relict pool, boolean spring, boolean pale) {
        if (spring) springSites++;
        else pondSites++;
        double width = 0;
        for (double w : pool.width) width = Math.max(width, w);
        var site = new Site(pool, spring, pale);
        if (!(pool.length > 0 && pool.level > in.seaLevel && site.reach <= MAX_REACH_BLOCKS
                && width + (spring ? pool.length : 0) <= MAX_WIDTH_BLOCKS)) {
            outside++;
            return;
        }
        if ((sites.size() & 63) == 0) {
            in.control.riverLease().reserveRequired(RiverTable.PART, 64 * SITE_BYTES);
            reserved += 64 * SITE_BYTES;
        }
        grid.add(site.x, site.z, sites.size(), 0);
        sites.add(site);
    }

    /** Index only prospective pools. Each existing channel then visits nearby sites once per segment. */
    private void excludeWater() {
        if (sites.isEmpty()) return;
        for (int k = 0; k < network.streams.size(); k++) {
            Stream s = network.streams.get(k);
            exclude(k, s.x, s.z, s.width);
        }
        for (var pool : network.relicts) exclude(-1, pool.x, pool.z, pool.width);
    }

    private void exclude(int river, double[] x, double[] z, double[] width) {
        for (int q = 0; q + 1 < x.length; q++) {
            if ((q & 4095) == 0) in.control.check();
            double ax = (float) x[q], az = (float) z[q], bx = (float) x[q + 1], bz = (float) z[q + 1];
            double r = RiverSection.halfWidth(Math.max(width[q], width[q + 1]), in.read.minHalfWidth) + WATER_GAP;
            double span = r + MAX_REACH_BLOCKS;
            int left = grid.cellOf(Math.min(ax, bx) - span), right = grid.cellOf(Math.max(ax, bx) + span);
            int top = grid.cellOf(Math.min(az, bz) - span), bottom = grid.cellOf(Math.max(az, bz) + span);
            for (int j = top; j <= bottom; j++) for (int i = left; i <= right; i++) {
                for (int e = grid.first(i, j); e >= 0; e = grid.next[e]) {
                    if (grid.cx[e] != i || grid.cz[e] != j) continue;
                    Site site = sites.get(grid.line[e]);
                    if (site.blocked) continue;
                    if (site.spring && site.pool.stream == river) {
                        Stream parent = network.streams.get(river);
                        if (parent.param[q] < parent.headTaperEnd) continue;
                    }
                    if (ShoreCurve.distance(site.x, site.z, ax, az, bx, bz) < r + site.reach) site.blocked = true;
                }
            }
        }
    }

    private boolean taken(Site site) {
        int x = grid.cellOf(site.x), z = grid.cellOf(site.z);
        for (int j = z - 1; j <= z + 1; j++) for (int i = x - 1; i <= x + 1; i++) {
            for (int e = grid.first(i, j); e >= 0; e = grid.next[e]) {
                if (grid.cx[e] != i || grid.cz[e] != j) continue;
                Site other = sites.get(grid.line[e]);
                if (!other.kept) continue;
                double gap = site.reach + other.reach + WATER_GAP;
                if (Math.hypot(other.x - site.x, other.z - site.z) < gap) return true;
            }
        }
        return false;
    }

    private boolean closed(Site site) {
        if (site.blocked || taken(site)) {
            occupied++;
            return false;
        }
        rimChecks++;
        double rim = ground.lowest(site.pool, site.spring ? network.streams.get(site.pool.stream) : null);
        if (!Double.isFinite(rim)) {
            outside++;
            return false;
        }
        if (rim < site.pool.level) {
            low++;
            return false;
        }
        site.gap = rim - site.pool.level;
        return true;
    }

    private void place(int first) {
        for (int i = first; i < sites.size(); i++) {
            Site site = sites.get(i);
            if (!site.spring) continue;
            in.control.check();
            site.kept = closed(site);
            if (!site.kept) continue;
            if (springs++ == 0) firstSpring = site;
            if (site.karst) karst++;
        }
        // Let the deepest hollow occupy its own pair of meanders before considering shallower sites nearby.
        swamps.sort(Comparator.comparingDouble(Swamp::score).reversed().thenComparingInt(Swamp::first));
        for (int i = 0; i < swamps.size(); i++) {
            in.control.check();
            placeGroup(i);
        }
        for (int i = first; i < sites.size(); i++) {
            Site site = sites.get(i);
            if (!site.kept) continue;
            leastGap = Math.min(leastGap, site.gap);
            if (site.spring) taper(network.streams.get(site.pool.stream), site.pool.width[site.pool.width.length - 1] * 0.5);
            network.relicts.add(site.pool);
        }
    }

    private void placeGroup(int index) {
        Swamp swamp = swamps.get(index);
        Site center = sites.get(swamp.first);
        int x = groups.cellOf(center.x), z = groups.cellOf(center.z);
        for (int j = z - 1; j <= z + 1; j++) for (int i = x - 1; i <= x + 1; i++) {
            for (int e = groups.first(i, j); e >= 0; e = groups.next[e]) {
                if (groups.cx[e] != i || groups.cz[e] != j) continue;
                Swamp other = swamps.get(groups.line[e]);
                Site there = sites.get(other.first);
                if (Math.hypot(there.x - center.x, there.z - center.z) < Math.max(other.spacing, swamp.spacing)) return;
            }
        }
        if (!closed(center)) return;
        center.kept = true;
        int count = 1;
        for (int i = swamp.first + 1; i < swamp.limit; i++) {
            Site site = sites.get(i);
            boolean near = false;
            for (int k = swamp.first; k < i; k++) {
                Site other = sites.get(k);
                if (other.kept && Math.hypot(site.x - other.x, site.z - other.z) <= FLAT_BLOCKS) near = true;
            }
            if (near && closed(site)) {
                site.kept = true;
                count++;
            }
        }
        if (count < 2) {
            center.kept = false;
            return;
        }
        groups.add(center.x, center.z, index, 0);
        if (count == 2) pairs++;
        else if (count == 3) triples++;
        else fours++;
        if (ponds == 0) firstPond = center;
        ponds += count;
        for (int i = swamp.first; i < swamp.limit; i++) {
            Site site = sites.get(i);
            if (site.kept && (state.flags[ground.node(site.x, site.z)] & NodeFlags.FLOODPLAIN) == 0) unmarked++;
        }
    }

    private static double step(Stream s, int q) {
        return Math.hypot(s.x[q] - s.x[q - 1], s.z[q] - s.z[q - 1]);
    }

    private static double distance(Stream s, int end) {
        double arc = 0;
        for (int q = 1; q <= end; q++) arc += step(s, q);
        return arc;
    }

    /** Shift the start of widening to the water's edge. Keep the old end and never widen a certified bank. */
    private static void taper(Stream s, double exit) {
        int end = ChannelNetwork.atOrAfter(s.param, s.headTaperEnd);
        double length = distance(s, end), arc = length;
        for (int q = end - 1; q >= 0; q--) {
            arc -= step(s, q + 1);
            double t = Math.clamp((arc - exit) / (length - exit), 0, 1);
            double width = 1.5 + (s.width[end] - 1.5) * Planform.smooth(t);
            s.width[q] = Math.min(Math.min(s.width[q], s.width[q + 1]), width);
        }
    }

    private void report(long retained) {
        System.err.println("RTF_POOLS ponds=" + ponds + " inferred=" + (state.levees == null ? ponds : 0) + " withoutFloorMark=" + unmarked
            + " groups=" + (pairs + triples + fours) + " pairs=" + pairs + " triples=" + triples + " fours=" + fours
            + " springs=" + springs + " karst=" + karst
            + " pondRefused=" + (pondSites - ponds) + " springRefused=" + (springSites - springs)
            + " blocked=" + occupied + " outside=" + outside + " lowRim=" + low
            + " rimChecks=" + rimChecks + " leastRimAboveWater=" + (firstPond == null && firstSpring == null ? "none" : leastGap)
            + " pond=" + (firstPond == null ? "none" : firstPond.location())
            + " spring=" + (firstSpring == null ? "none" : firstSpring.location())
            + " exactBase=" + (in.blockBase != null) + " temporary=" + reserved + " retained=" + retained);
    }
}
