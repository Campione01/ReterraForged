package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseBranches.Plain;

/** An arm advances along its own chord. Only its two contacts and the room across the island depend on the parent. */
final class BranchCourse {
    static final double MIN_WOOD = 60, MAX_WOOD = 250;
    private static final double CUT = 3;
    private final Stream parent;
    private final int first, mid, last, seed, end;
    private final double[] arc, gap;
    private double left, top, right, bottom, widest;
    enum Refusal { SHORT, MAIN_WIDTH, DEPTH, LAND, CUT, CONTACT, LENGTH, PINCH, AREA, WIDTH, RIVER, POOL,
        FORK_ANGLE, JOIN_ANGLE, TIGHT_BEND, STRAIGHT }
    Refusal refusal;
    final Stream arm = new Stream();

    BranchCourse(Stream parent, int first, int mid, int last, int steps, int seed) {
        this.parent = parent;
        this.first = first;
        this.mid = mid;
        this.last = last;
        this.seed = seed;
        end = arm.mouthVertex = steps;
        ChannelNetwork.setProfile(arm, new double[7][steps + 1]);
        arc = new double[steps + 1];
        gap = new double[steps + 1];
    }

    boolean draw(int side, Plain plain) {
        return draw(side, plain, false);
    }

    boolean draw(int side, Plain plain, boolean compact) {
        double x = parent.x[first], z = parent.z[first];
        double dx = parent.x[last] - x, dz = parent.z[last] - z;
        double chord = Math.hypot(dx, dz);
        refusal = null;
        if (chord < MIN_WOOD) return refuse(Refusal.SHORT);
        double nx = -dz / chord, nz = dx / chord;
        double across = nx * (parent.x[mid] - x) + nz * (parent.z[mid] - z);
        double w = parent.width[mid], low = w < 24 ? 0.45 : 0.20;
        double spread = (w < 24 ? 0.6 : 1.0 / 3) - low;
        double shape = ValueNoise.at(seed + 53, x / 96, z / 96);
        double share = low + spread * (compact ? 0.1 + 0.2 * shape : 0.2 + 0.6 * shape);
        double width = Math.max(6, share * w);
        double island = Math.max(w < 24 ? 16 : 24, 3 * width);
        double room = island + 0.5 * (w + width) + (compact ? 0.25 * w : 0.8 * w * ValueNoise.at(seed + 69, x / 72, z / 72));
        double swing = across + side * room;
        double skew = ShoreCurve.noise(seed + 83, x, z, 100);
        // End derivatives follow the local flow. The fourth-degree correction opens the island
        // without rotating either tangent, even on a short chord across a bend.
        boolean lobed = !compact && chord >= 215;
        double take = lobed ? Math.toRadians(Math.clamp(38 + 62 * Math.abs(swing) / chord, 46, 51))
            : Math.clamp(StrictMath.atan2(Math.PI * Math.abs(swing), chord), Math.toRadians(35), Math.toRadians(48));
        double w0 = width(first, x, z, low, share, spread, compact);
        double w1 = width(last, parent.x[last], parent.z[last], low, share, spread, compact);
        double start = BranchShape.heading(parent, first, 1, 2 * w0) + side * (take + 0.06 * skew);
        double join = BranchShape.heading(parent, last, -1, 2 * w1) - side * (take - 0.06 * skew);
        if (!Double.isFinite(start)) return refuse(Refusal.FORK_ANGLE);
        if (!Double.isFinite(join)) return refuse(Refusal.JOIN_ANGLE);
        double speed = Math.hypot(chord, 3 * swing);
        double ax = speed * (1 + 0.1 * skew) * StrictMath.cos(start) - dx;
        double az = speed * (1 + 0.1 * skew) * StrictMath.sin(start) - dz;
        double bx = speed * (1 - 0.1 * skew) * StrictMath.cos(join) - dx;
        double bz = speed * (1 - 0.1 * skew) * StrictMath.sin(join) - dz;
        double crown = swing - 0.125 * ((ax - bx) * nx + (az - bz) * nz);
        if (lobed) BranchShape.lobes(arm, x, z, dx, dz, start, join, side, skew, shape, swing);
        widest = 0;
        left = top = Double.POSITIVE_INFINITY;
        right = bottom = Double.NEGATIVE_INFINITY;
        for (int i = 0; i <= end; i++) {
            double t = (double) i / end;
            double u = 1 - t, arch = t * u;
            double offset = 16 * arch * arch * crown;
            double px = arm.x[i] = i == end ? parent.x[last] : lobed ? arm.x[i]
                : x + dx * t + arch * (u * ax - t * bx) + nx * offset;
            double pz = arm.z[i] = i == end ? parent.z[last] : lobed ? arm.z[i]
                : z + dz * t + arch * (u * az - t * bz) + nz * offset;
            if (i > 0) arc[i] = arc[i - 1] + Math.hypot(px - arm.x[i - 1], pz - arm.z[i - 1]);
            left = Math.min(left, px);
            right = Math.max(right, px);
            top = Math.min(top, pz);
            bottom = Math.max(bottom, pz);
            double station = first + t * (last - first);
            double main = Planform.lerp(parent.width, station);
            arm.baseWidth[i] = main * Math.min(share, mostShare(main));
            arm.width[i] = width(station, px, pz, low, share, spread, compact);
            if (arm.width[i] >= main) return refuse(Refusal.MAIN_WIDTH);
            widest = Math.max(widest, arm.width[i]);
        }
        return grade(side, plain);
    }

    boolean reshape(Stream original, Plain plain, int side) {
        left = top = Double.POSITIVE_INFINITY;
        right = bottom = Double.NEGATIVE_INFINITY;
        widest = 0;
        for (int i = 0; i <= end; i++) {
            left = Math.min(left, arm.x[i]);
            right = Math.max(right, arm.x[i]);
            top = Math.min(top, arm.z[i]);
            bottom = Math.max(bottom, arm.z[i]);
            arm.width[i] = original.width[i];
            arm.baseWidth[i] = original.baseWidth[i];
            widest = Math.max(widest, arm.width[i]);
            if (i > 0) arc[i] = arc[i - 1] + Math.hypot(arm.x[i] - arm.x[i - 1], arm.z[i] - arm.z[i - 1]);
        }
        return grade(side, plain);
    }

    private boolean grade(int side, Plain plain) {
        double w = parent.width[mid];
        arm.length = arc[end];
        if (!BranchShape.contact(parent, first, arm, 0, 1, side)) return refuse(Refusal.FORK_ANGLE);
        if (!BranchShape.contact(parent, last, arm, end, -1, side)) return refuse(Refusal.JOIN_ANGLE);
        if (!BranchShape.bends(arm)) return refuse(Refusal.TIGHT_BEND);
        if (BranchShape.straight(arm)) return refuse(Refusal.STRAIGHT);
        double drop = parent.water[first] - parent.water[last];
        arm.slope = drop / arm.length;
        for (int i = 0; i <= end; i++) {
            double t = arm.param[i] = arc[i] / arm.length;
            double y = arm.water[i] = i == end ? parent.water[last] : parent.water[first] - drop * t;
            double pool = ValueNoise.at(seed + 109, arm.x[i] / 48, arm.z[i] / 48);
            double station = first + t * (last - first);
            double mainDepth = Planform.lerp(parent.water, station) - Planform.lerp(parent.bed, station);
            double depth = Math.min((w < 24 ? 3 : 4) + 3 * pool, mainDepth);
            if (depth < 1.5) return refuse(Refusal.DEPTH);
            arm.bed[i] = y - depth;
            if (i > 0 && !fits(plain, i)) return false;
        }
        return true;
    }

    /** Share of a main river that its arm takes at most: more than half of one under 24 blocks, a third of a large one, no fewer blocks between. */
    private static double mostShare(double main) { return Math.clamp(0.6 * 24 / main, 1.0 / 3, 0.6); }

    private double width(double station, double x, double z, double low, double share, double spread, boolean compact) {
        double main = Planform.lerp(parent.width, station), limit = mostShare(main);
        double local = share + spread * (compact ? 0.1 : 0.2) * ShoreCurve.noise(seed + 97, x, z, 44);
        return Math.max(6, main * Math.clamp(local, Math.min(low, limit), limit));
    }

    /** Visit each piece of the finished floodplain under a chord, including its outer banks. */
    private boolean fits(Plain plain, int i) {
        double a = arm.x[i - 1], b = arm.z[i - 1], x = arm.x[i], z = arm.z[i];
        double r = 0.5 * Math.max(arm.width[i - 1], arm.width[i]) + ChannelVectors.THIN_MARGIN + 1;
        double step = plain.step(), half = 0.5 * step;
        int fromX = (int) Math.ceil((Math.min(a, x) - r - half - plain.x()) / step);
        int fromZ = (int) Math.ceil((Math.min(b, z) - r - half - plain.z()) / step);
        int toX = (int) Math.floor((Math.max(a, x) + r + half - plain.x()) / step);
        int toZ = (int) Math.floor((Math.max(b, z) + r + half - plain.z()) / step);
        for (int row = fromZ; row <= toZ; row++) {
            for (int col = fromX; col <= toX; col++) {
                double u = plain.x() + col * step, v = plain.z() + row * step;
                if (FluvialReader.segmentToBox(a, b, x, z, u - half, v - half, u + half, v + half) > r) continue;
                double ground = plain.height(col, row);
                if (!Double.isFinite(ground)) return refuse(Refusal.LAND);
                if (ground > arm.water[i] + CUT) return refuse(Refusal.CUT);
            }
        }
        return true;
    }

    boolean clear(ChannelNetwork net) {
        return clear(net, null, null);
    }

    boolean clear(ChannelNetwork net, Stream original, BranchIndex index) {
        Arrays.fill(gap, Double.POSITIVE_INFINITY);
        if (!clear(parent.x, parent.z, parent.width, true)) return refuse(Refusal.CONTACT);
        if (!island()) return false;
        for (int k = 0; k < net.streams.size(); k++) {
            if (index != null) k = index.nearby(this, k);
            if (k == net.streams.size()) break;
            var s = net.streams.get(k);
            if (s != parent && s != original && !clear(s.x, s.z, s.width, false)) return refuse(Refusal.RIVER);
        }
        for (var pool : net.relicts) {
            if (!clear(pool.x, pool.z, pool.width, false)) return refuse(Refusal.POOL);
        }
        return true;
    }

    /** The two ends share water with the trunk. Between them there must be just one dry strip. */
    private boolean island() {
        int from = 0, to = end;
        while (from < end && gap[from] <= 0) from++;
        while (to > from && gap[to] <= 0) to--;
        if (arc[to] - arc[from] < MIN_WOOD || arc[to] - arc[from] > MAX_WOOD) return refuse(Refusal.LENGTH);
        double area = 0, width = 0;
        for (int i = from; i <= to; i++) {
            if (gap[i] <= 0) return refuse(Refusal.PINCH);
            width = Math.max(width, gap[i]);
            if (i > from) area += (gap[i] + gap[i - 1]) * 0.5 * (arc[i] - arc[i - 1]);
        }
        if (area < 250) return refuse(Refusal.AREA);
        return width >= Math.max(parent.width[mid] < 24 ? 16 : 24, 3 * widest) || refuse(Refusal.WIDTH);
    }

    private boolean refuse(Refusal reason) {
        refusal = reason;
        return false;
    }

    boolean outside(double west, double east, double north, double south, double radius) {
        double reach = radius + 0.5 * widest + 2 * ChannelVectors.THIN_MARGIN + 2;
        return west > right + reach || east < left - reach || north > bottom + reach || south < top - reach;
    }

    private boolean clear(double[] x, double[] z, double[] w, boolean trunk) {
        for (int j = 1; j < x.length; j++) {
            double a = x[j - 1], b = z[j - 1], c = x[j], d = z[j];
            double radius = 0.5 * Math.max(w[j - 1], w[j]);
            // All of the enclosing parent arc contributes to the distance across the wood.
            if ((!trunk || j <= first || j > last)
                    && outside(Math.min(a, c), Math.max(a, c), Math.min(b, d), Math.max(b, d), radius)) continue;
            double previous = ShoreCurve.distance(arm.x[0], arm.z[0], a, b, c, d);
            if (trunk) gap[0] = Math.min(gap[0], previous - radius - 0.5 * arm.width[0]);
            for (int i = 1; i <= end; i++) {
                double u = arm.x[i - 1], v = arm.z[i - 1], px = arm.x[i], pz = arm.z[i];
                boolean fork = trunk && i == 1 && (j == first || j == first + 1);
                boolean join = trunk && i == end && (j == last || j == last + 1);
                if (!fork && !join && PlanformGeometry.segmentsMeet(a, b, c, d, u, v, px, pz)) return false;
                double next = ShoreCurve.distance(px, pz, a, b, c, d);
                if (trunk) gap[i] = Math.min(gap[i], next - radius - 0.5 * arm.width[i]);
                else {
                    double need = radius + 0.5 * Math.max(arm.width[i], arm.width[i - 1]) + 2 * ChannelVectors.THIN_MARGIN + 2;
                    if (previous < need || next < need || ShoreCurve.distance(a, b, u, v, px, pz) < need
                            || ShoreCurve.distance(c, d, u, v, px, pz) < need) return false;
                }
                previous = next;
            }
        }
        return true;
    }
}
