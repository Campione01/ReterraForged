package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/** A bank is measured normal to the bend, not to a single link of the routing grid. */
final class LeveeBank {
    static final double FLAT = 64;
    private static final double MAX_PLAIN_ABOVE_WATER = 5, MIN_TREAD_ABOVE_WATER = 2;
    private final RiverLevees run;
    private final Stream s;
    private final int river;
    private final int seed;
    private final double[] arc;
    private final double[] left, right, tread;
    private final double[] head, tail, turn;
    private final double step;
    final Strip[] strips;
    int count;

    record Strip(LeveeBank bank, int i, int side, boolean plain, boolean outlet, double head, double tail,
                 int x0, int x1, int z0, int z1) {}

    LeveeBank(RiverLevees run, int river) {
        this.run = run;
        this.river = river;
        seed = run.in.network.seed;
        step = run.in.spacing;
        s = run.net.streams.get(river);
        arc = ChannelNetwork.arc(new double[][]{s.x, s.z});
        left = new double[arc.length];
        right = new double[arc.length];
        tread = new double[arc.length];
        head = new double[arc.length];
        tail = new double[arc.length];
        turn = new double[arc.length];
        strips = new Strip[2 * s.mouthVertex];
    }

    void draw(java.util.BitSet dry) {
        for (int i = 0; i <= s.mouthVertex; i++) {
            if (dry == null || !dry.get(Math.min(i, s.mouthVertex - 1))) survey(i);
        }
        bank(left, -1);
        bank(right, 1);
    }

    private void survey(int i) {
        double width = s.width[i];
        if (width < 8 || s.kinds.gorgeAt(s.param[i])) return;
        int type = s.kinds.typeAt(s.param[i]);
        if (type == RiverTypes.WADI || type == RiverTypes.MOUTH) return;
        double grade = ChannelNetwork.slopeOver(s.water, arc, i, 512);
        if (grade > 0.025) return;
        double reach = Math.max(3 * step, 2 * width);
        int a = ChannelNetwork.atOrBefore(arc, arc[i] - reach);
        int b = Math.min(s.mouthVertex, ChannelNetwork.atOrAfter(arc, arc[i] + reach));
        double dx = s.x[b] - s.x[a], dz = s.z[b] - s.z[a], length = Math.hypot(dx, dz);
        if (length == 0) return;
        double nx = -dz / length, nz = dx / length;
        if (grade <= 0.008 && (type == RiverTypes.MEANDERING || type == RiverTypes.ANASTOMOSING)) {
            turn[i] = ChannelNetwork.menger(s.x, s.z, a, i, b) * width;
            left[i] = flat(i, -nx, -nz);
            right[i] = flat(i, nx, nz);
        }
        if (!run.quick || grade >= 0.025) return;
        int station = Math.clamp(Math.round(s.param[i]), 0, s.nodes.length - 1);
        if (run.state.z0[s.nodes[station]] - s.water[i] < 6) return;
        // Prefer the higher remnants. A slow variation breaks the tread where the two sides meet.
        double near = 0.5 * width + Math.max(72, 3 * width);
        double l = rise(i, -nx, -nz, near), r = rise(i, nx, nz, near);
        double side = r - l + 8 * (noise(i, 37, 500) - 0.5);
        double open = Planform.smooth((noise(i, 19, 260) - (width < 24 ? 0.39 : 0.26)) / 0.18);
        tread[i] = Math.copySign(open * Planform.smooth(Math.abs(side) / 2), side);
    }

    private double noise(int i, int salt, double scale) {
        return ValueNoise.at(seed + salt, s.x[i] / scale, s.z[i] / scale);
    }

    private double rise(int i, double nx, double nz, double at) {
        int key = run.node(s.x[i] + nx * at, s.z[i] + nz * at);
        return run.land(key) ? Math.clamp(run.state.z0[key] - s.water[i], 0, 20) : 0;
    }

    private double flat(int i, double nx, double nz) {
        int samples = (int) Math.ceil(FLAT / step);
        for (int q = 1; q <= samples; q++) {
            double at = s.width[i] * 0.5 + FLAT * q / samples;
            int key = run.node(s.x[i] + nx * at, s.z[i] + nz * at);
            if (!run.land(key)) return 0;
            double above = run.patch.ground(key) - s.water[i];
            if (above < -0.5 || above > 4) return 0;
        }
        return 1;
    }

    private void bank(double[] open, int side) {
        // Measure to the unsupported station on this side. A change of curvature is not an outlet.
        head[0] = 0;
        for (int i = 1; i <= s.mouthVertex; i++) {
            head[i] = open[i] > 0 ? head[i - 1] + (arc[i] - arc[i - 1]) : 0;
        }
        boolean outlet = true;
        tail[s.mouthVertex] = 0;
        for (int i = s.mouthVertex - 1; i >= 0; i--) {
            int j = i + 1;
            if (open[j] == 0) outlet = false;
            tail[i] = open[i] > 0 ? tail[j] + (arc[j] - arc[i]) : 0;
            boolean flat = open[i] > 0 && open[j] > 0;
            boolean outer = flat && side * (turn[i] + turn[j]) <= 0.10;
            if (flat) {
                int lo = run.interval(river, arc[i]), hi = run.interval(river, Math.nextDown(arc[j]));
                for (int q = lo; q <= hi; q++) run.lengths.reach(2 * q + (side > 0 ? 1 : 0),
                    outer ? LeveeLength.OUTER : LeveeLength.FLAT);
            }
            if (!outer && Math.max(side * tread[i], side * tread[j]) <= 0) continue;
            segment(i, side, outer, outlet);
        }
    }

    private void segment(int i, int side, boolean plain, boolean outlet) {
        int j = i + 1;
        double ox = s.x[i] - run.in.originX, oz = s.z[i] - run.in.originZ;
        double dx = s.x[j] - s.x[i], dz = s.z[j] - s.z[i], length2 = dx * dx + dz * dz;
        if (length2 == 0) return;
        boolean terrace = side * tread[i] > 0 || side * tread[j] > 0;
        double reach = Math.max(s.width[i], s.width[j]) * 0.5 + (terrace ? 320 : 170) + 4 * step;
        int x0 = Math.max(1, (int) Math.ceil((ox + Math.min(0, dx) - reach) / step));
        int x1 = Math.min(run.in.width - 2, (int) Math.floor((ox + Math.max(0, dx) + reach) / step));
        int z0 = Math.max(1, (int) Math.ceil((oz + Math.min(0, dz) - reach) / step));
        int z1 = Math.min(run.in.height - 2, (int) Math.floor((oz + Math.max(0, dz) + reach) / step));
        if (x0 <= x1 && z0 <= z1) strips[count++] = new Strip(this, i, side, plain, outlet, head[i], tail[j], x0, x1, z0, z1);
    }

    void project(Strip strip, LeveeTiles.Tile tile, LeveeLength lengths) {
        int i = strip.i, j = i + 1, side = strip.side;
        double ox = s.x[i] - run.in.originX, oz = s.z[i] - run.in.originZ;
        double dx = s.x[j] - s.x[i], dz = s.z[j] - s.z[i], length2 = dx * dx + dz * dz;
        int x0 = Math.max(strip.x0, tile.x), x1 = Math.min(strip.x1, tile.x + LeveeTiles.SIDE - 1);
        int z0 = Math.max(strip.z0, tile.z), z1 = Math.min(strip.z1, tile.z + LeveeTiles.SIDE - 1);
        double prevX = i == 0 ? 0 : s.x[i] - s.x[i - 1], prevZ = i == 0 ? 0 : s.z[i] - s.z[i - 1];
        double lo = x0 * step - ox, hi = x1 * step - ox;
        double edge = (side * dz < 0 ? hi : lo) * dz;
        double first = (dx < 0 ? hi : lo) * dx, last = (dx < 0 ? lo : hi) * dx;
        double previous = (prevX < 0 ? lo : hi) * prevX;
        for (int z = z0; z <= z1; z++) {
            double v = z * step - oz;
            // Each test is monotone across a row. Use the same rounded expressions at the favourable ends.
            if ((v * dx - edge) * side <= 0 || (first + v * dz) / length2 > 1) continue;
            if ((last + v * dz) / length2 < 0 && previous + v * prevZ <= 0) continue;
            for (int x = x0; x <= x1; x++) {
                double u = x * step - ox;
                if ((v * dx - u * dz) * side <= 0) continue;
                double t = (u * dx + v * dz) / length2;
                if (t < 0) {
                    if (i == 0 || u * prevX + v * prevZ <= 0) continue;
                    t = 0;
                }
                if (t > 1) continue;
                int key = z * run.in.width + x;
                double w = s.width[i] + t * (s.width[j] - s.width[i]);
                if (w < 8 || !run.land(key)) continue;
                double level = s.water[i] + t * (s.water[j] - s.water[i]);
                double prior = run.patch.ground(key), above = prior - level;
                double bench = side * (tread[i] + t * (tread[j] - tread[i]));
                boolean floodplain = strip.plain && above <= MAX_PLAIN_ABOVE_WATER;
                boolean terrace = bench > 0 && above >= MIN_TREAD_ABOVE_WATER;
                if (above < -0.5 || !(floodplain || terrace) || !run.room(key)) continue;
                double d = Math.hypot(u - t * dx, v - t * dz);
                if (d <= 0.5 * w) continue;
                double at = arc[i] + t * (arc[j] - arc[i]);
                double from = strip.head + (at - arc[i]), to = strip.tail + (arc[j] - at);
                int interval = 2 * run.interval(river, at) + (side > 0 ? 1 : 0);
                profile(key, interval, d - w * 0.5, level, w, strip.plain, from, to, strip.outlet, bench, prior, tile, lengths);
            }
        }
    }

    void profile(int key, int interval, double d, double water, double width, boolean plain,
                 double from, double to, boolean outlet, double bench, double prior, LeveeTiles.Tile tile, LeveeLength lengths) {
        double above = prior - water;
        double x = run.in.originX + key % run.in.width * step;
        double z = run.in.originZ + key / run.in.width * step;
        double large = Planform.smooth((width - 20) / 4);
        double crest = 24 + 4 * large + 8 * ValueNoise.at(seed + 5, x / 149, z / 149);
        double fade = step * LeveeEdge.nodes(seed, x, z, step);
        double slope = Math.max(3 * step, 24 + 21 * ValueNoise.at(seed + 9, x / 162, z / 162));
        double wet = crest + slope;
        double end = wet + 2 * step + 40 * ValueNoise.at(seed + 3, x / 94, z / 94);
        if (plain && d <= end + fade && above <= MAX_PLAIN_ABOVE_WATER) {
            if (d <= crest) lengths.reach(interval, LeveeLength.SUPPORT);
            double height = 2 + large * ValueNoise.at(seed + 7, x / 182, z / 182);
            double ground = 0.19 + 0.26 * ValueNoise.at(seed + 13, x / 78, z / 78);
            double back = Planform.smooth((d - crest) / slope);
            double ridge = height + back * (ground - height);
            // The last two cells connect the low strip to the water across the falling crest.
            double taper = outlet ? LeveeEdge.weight(to - 2 * step, fade) : 1;
            double drain = 0.06 + 0.06 * Math.min(1, d / wet);
            double rise = drain + taper * (ridge - drain);
            double opening = LeveeEdge.weight(outlet ? from : Math.min(from, to), fade);
            // The crest reaches full height before its gently sloping foot fills out.
            double share = opening + (1 - back) * (LeveeEdge.crest(opening) - opening);
            share *= LeveeEdge.weight(end + fade - d, fade);
            if (d > crest) share *= Planform.smooth(MAX_PLAIN_ABOVE_WATER - above);
            if (share == 0) return;
            byte mark = d >= wet ? LeveePatch.SWAMP : d <= crest && taper * share >= 0.5 ? LeveePatch.CREST : LeveePatch.EDGE;
            if (mark == LeveePatch.CREST && above + share * (rise - above) >= 1.95) lengths.reach(interval, LeveeLength.ENDS);
            tile.offer(key, river, interval, d, water, prior + share * (water + rise - prior), mark, prior);
        } else if (bench > 0 && above >= MIN_TREAD_ABOVE_WATER) {
            double inset = (plain ? end + fade : Math.max(32, 2 * width)) + 8 + 20 * ValueNoise.at(seed + 23, x / 88, z / 88);
            double span = 24 + 8 * large + (24 + 54 * large) * ValueNoise.at(seed + 27, x / 155, z / 155);
            double offset = d - inset;
            if (offset <= -0.5 * fade || offset >= span + 0.5 * fade) return;
            boolean two = width >= 24 && span >= 64 && run.state.z0[key] >= water + 10;
            double half = span * 0.5;
            double first = 3 + 3 * ValueNoise.at(seed + 31, x / 192, z / 192);
            double second = 8 + 6 * ValueNoise.at(seed + 33, x / 240, z / 240);
            double stepUp = two ? Planform.smooth(0.5 + (offset - half) / fade) : 0;
            double level = first + stepUp * (second - first);
            double share = bench * LeveeEdge.weight(0.5 * fade + Math.min(offset, span - offset), fade);
            if (above > level + 6 || above < level - 3) return;
            byte mark = share < 0.5 ? LeveePatch.RISER : stepUp >= 0.5 ? LeveePatch.HIGH : LeveePatch.LOW;
            tile.offer(key, river, interval, d, water, prior + share * (water + level - prior), mark, prior);
        }
    }
}
