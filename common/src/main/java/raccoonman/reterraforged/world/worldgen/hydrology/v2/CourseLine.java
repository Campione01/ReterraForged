package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/**
 * Natural course of one river. Motion starts on the ordinary course fitted to the same ground. Every stored vertex keeps its water,
 * bed, width and position along the node chain. Only x and z move, and held vertices not at all. First the staircase of the
 * lattice is smoothed. Then the river swings along that line: a slight wander everywhere, and meanders where the slope is gentle
 * and the ground low, about the middle of that ground if the line lies at its edge. Where the course would cut a bank too deep,
 * leave its land or come too near to another river, it gives up swing first and smoothing last. The stored line is always allowed.
 *
 * <p>One instance draws one river on one worker. It reads stored lines and finished ground only. Neither the order of the rivers
 * nor the number of workers can change a course.
 */
final class CourseLine {
    /** What the land says about a place in blocks of the world. Pure reads: every worker may ask at any time. */
    interface Ground {
        /** Height in blocks of the finished surface, without native detail. */
        double height(double x, double z);

        /** What keeps the water of a river out of the column, or null. */
        Refusal refusal(double x, double z);

        /** Whether the column lies on a terrace over a river with banks of this height. Swing spares it. */
        boolean terrace(double x, double z, double bankTop);

        /** Level of the sea in blocks. Still water on land never stands below it. */
        default double seaLevel() { return Double.NEGATIVE_INFINITY; }

        /** Level in blocks of the lake whose water covers the column, NaN without one. */
        default double lake(double x, double z) { return Double.NaN; }

        /** Top block of the water as placed, including the world's sea tolerance. */
        default int waterTopY(double water) { return (int) Math.floor(water); }
    }

    /** Why a station may not lie where the course wants it. The {@link Ground} answers with the first three. */
    enum Refusal { OUTSIDE_LAND, LAKE, UNOWNED, TERRACE, HIGH_BANK, LOW_BANK, OTHER_RIVER, TIGHT_BEND }

    /**
     * A finished course.
     *
     * @param rows   the new profile, rows as in {@link ChannelNetwork#profile}
     * @param index  new vertex of every stored vertex, for join stations and the mouth
     * @param census what became of the river's length
     */
    record Drawn(double[][] rows, int[] index, Census census, CourseMotion.Trace trace) {}

    /** Blocks along the stored line, up to the mouth. Rivers are added up in network order. */
    static final class Census {
        private static final int REASONS = Refusal.values().length;
        double length, held;
        /** Where more than half of the smoothing, or of the swing, had to be taken back. */
        double stayedAngular, stayedStraight;
        /** Where a level was refused, by the first reason. A station can count in both levels. */
        final double[] smoothingRefused = new double[REASONS], swingRefused = new double[REASONS];
        /** Where the plan already had to do with less than half of the swing the river would like, by what stands in its way. */
        final double[] swingConfined = new double[REASONS];
        /** Rivers for which a level was still refused after the last round and therefore taken back as a whole. */
        int smoothingWithdrawn, swingWithdrawn;
        byte[] firstRefusal;
        double farthestShift;

        /** A river without a free vertex, as long as it is. */
        void addHeld(double blocks) {
            length += blocks;
            held += blocks;
        }

        void add(Census other) {
            length += other.length;
            held += other.held;
            stayedAngular += other.stayedAngular;
            stayedStraight += other.stayedStraight;
            smoothingWithdrawn += other.smoothingWithdrawn;
            swingWithdrawn += other.swingWithdrawn;
            farthestShift = Math.max(farthestShift, other.farthestShift);
            for (int r = 0; r < REASONS; r++) {
                smoothingRefused[r] += other.smoothingRefused[r];
                swingRefused[r] += other.swingRefused[r];
                swingConfined[r] += other.swingConfined[r];
            }
        }
    }

    /** Rows of a profile, in the order of {@link ChannelNetwork#profile}. */
    static final int X = 0, Z = 1, WATER = 2, BED = 3, WIDTH = 4, BASE_WIDTH = 5, PARAM = 6;
    /** A count of samples for each reason in one long: eight reasons with room for 255 samples, many more than a river has. */
    private static final int COUNT_BITS = 8, COUNT_MASK = (1 << COUNT_BITS) - 1;
    /** Columns of {@link #workspaceBytes}: what one instance keeps per station, rounded up. */
    private static final int WORK_COLUMNS = 50;

    /** A refused station gives up a quarter of its share in each of the first rounds, then all of it. */
    private static final double SHARE_STEP = 0.25;
    private static final int GENTLE_ROUNDS = 4, ROUNDS = 24;

    private final CourseRules rules;
    private final Ground ground;
    private final CourseNeighbours neighbours;
    private final CourseNeighbours.Nearby nearby;
    private RowParallel bands;
    private final int river, seed;
    private final int[] nodes;
    private final CourseApproach approach;
    private CourseLand land;
    /** Stations of the stored line. The first {@code count} lead to the mouth, the rest is the mouth's way into sea or lake. */
    private final double[][] stored;
    private final int[] index;
    private final int count;
    private final BitSet held;
    /** Blocks along the stored line from its source, and to the nearest held station. */
    private final double[] arc, apart;
    /** Width from the drainage area alone: the measure of smoothing and swing. The band itself is as wide as {@code stored} says. */
    private final double[] size;
    private final double[] x, z;
    private final Census census = new Census();

    // What the stored line does at each station, so that the new one is never asked for more.
    private final long[] storedForeign;
    private final double[] highestCut, highestFill, freeGap;
    /** The ground in which the river begins and ends, null for land, and how far along the stored line its axis leaves and enters it. */
    private final Refusal sourceGround, mouthGround;
    private final double leaves, enters;

    private CourseLine(int river, double[][] rows, int mouth, BitSet fixed, int seed, CourseRules rules, Ground ground,
                       CourseNeighbours neighbours, int[] nodes, CourseApproach approach) {
        this.nodes = nodes;
        this.approach = approach;
        this.river = river;
        this.seed = seed;
        this.rules = rules;
        this.ground = ground;
        this.neighbours = neighbours;
        nearby = neighbours.new Nearby();
        index = new int[rows[0].length];
        if (rules.valley == null) stored = stations(rows, mouth, fixed, index);
        else {
            // These are the stations of the accepted ordinary course, including its receiving pins.
            Arrays.setAll(index, i -> i);
            stored = rows;
        }
        count = index[mouth] + 1;
        held = new BitSet(count);
        for (int i = 0; i <= mouth; i++) if (keepsPlace(fixed, mouth, i)) held.set(index[i]);
        size = stored[BASE_WIDTH];
        x = stored[X].clone();
        z = stored[Z].clone();
        arc = Arrays.copyOf(ChannelNetwork.arc(stored), count);
        apart = apart(held);
        storedForeign = new long[count];
        highestCut = new double[count];
        highestFill = new double[count];
        freeGap = new double[count];
        sourceGround = ground.refusal(x[0], z[0]);
        mouthGround = ground.refusal(x[count - 1], z[count - 1]);
        int first = 0, last = count - 1;
        while (first < last && sourceGround != null && ground.refusal(x[first], z[first]) == sourceGround) first++;
        while (last > 0 && mouthGround != null && ground.refusal(x[last], z[last]) == mouthGround) last--;
        leaves = arc[first];
        enters = arc[last];
    }

    /**
     * Draws the course of one river, or returns null when every vertex is held.
     *
     * @param river  number of the river in {@code neighbours}
     * @param input its stored profile, fixed vertices and confluence
     * @param buffer scratch of this drawing lane, null without motion
     */
    static Drawn draw(int river, RiverCourses.River input, CourseRules rules, Ground ground,
                      CourseNeighbours neighbours, CourseApproach approach, PlanformGeometry.MeshBuffer buffer, RowParallel bands) {
        if (input.held().nextClearBit(1) >= input.mouth()) return null;
        var line = new CourseLine(river, input.rows(), input.mouth(), input.held(), input.seed(), rules, ground, neighbours,
            input.nodes(), approach);
        line.bands = bands;
        return line.draw(buffer, input);
    }

    /** Upper bound for what one instance holds while it draws a river of this many stations, in bytes. */
    static long workspaceBytes(int stations) {
        return WORK_COLUMNS * AdaptiveLeaves.arrayBytes(8L * stations) + CourseNeighbours.NEARBY_BYTES;
    }

    /** Stations the course of this river will have. */
    static int stations(double[][] rows, int mouth, BitSet fixed) {
        return layOut(rows, mouth, fixed, new int[rows[0].length]);
    }

    private static double[][] stations(double[][] rows, int mouth, BitSet fixed, int[] index) {
        int stations = layOut(rows, mouth, fixed, index);
        double[][] result = new double[rows.length][stations];
        for (int r = 0; r < rows.length; r++) {
            for (int i = 0; i < index.length; i++) {
                int from = index[i], to = i + 1 < index.length ? index[i + 1] : stations;
                result[r][from] = rows[r][i];
                for (int q = from + 1; q < to; q++) {
                    result[r][q] = EpochPlanformCorridor.lerp(rows[r][i], rows[r][i + 1], (double) (q - from) / (to - from));
                }
            }
        }
        return result;
    }

    private static boolean keepsPlace(BitSet fixed, int mouth, int vertex) {
        return vertex == 0 || vertex == mouth || fixed.get(vertex);
    }

    /** Every vertex stays. A link that can move gets further stations, close enough for the bends of a river this wide. */
    private static int layOut(double[][] rows, int mouth, BitSet fixed, int[] index) {
        int at = 0;
        for (int i = 0; i < index.length; i++) {
            index[i] = at++;
            if (i >= mouth || keepsPlace(fixed, mouth, i) && keepsPlace(fixed, mouth, i + 1)) continue;
            double length = distance(rows[X][i + 1] - rows[X][i], rows[Z][i + 1] - rows[Z][i]);
            double step = CourseRules.stationStep(Math.min(rows[BASE_WIDTH][i], rows[BASE_WIDTH][i + 1]));
            at += Math.max(1, (int) Math.ceil(length / step)) - 1;
        }
        return at;
    }

    /** Blocks along the stored line to the nearest of these stations, infinite without any. */
    private double[] apart(BitSet stations) {
        double[] apart = new double[count];
        for (int i = 0; i < count; i++) {
            int above = stations.previousSetBit(i), below = stations.nextSetBit(i);
            apart[i] = Math.min(above < 0 ? Double.POSITIVE_INFINITY : arc[i] - arc[above],
                below < 0 ? Double.POSITIVE_INFINITY : arc[below] - arc[i]);
        }
        return apart;
    }

    /** A held station without a held one beside it, such as the end of a tributary, a source or a mouth. It keeps its place, but the
     * course passes here in a direction of its own. */
    private boolean single(int i) {
        return held.get(i) && (i == 0 || !held.get(i - 1)) && (i == count - 1 || !held.get(i + 1));
    }

    private static double distance(double dx, double dz) {
        return Math.sqrt(dx * dx + dz * dz);
    }

    private Drawn draw(PlanformGeometry.MeshBuffer buffer, RiverCourses.River input) {
        surveyStoredLine();
        if (rules.valley != null && RiverCourses.METRICS) census.firstRefusal = new byte[count];
        double[] smoothing = settle(new Smoothing(), census.smoothingRefused);
        if (smoothing == null) census.smoothingWithdrawn++;
        double[] swing = settle(new Swing(), census.swingRefused);
        if (swing == null) census.swingWithdrawn++;
        measure(smoothing, swing);
        double[][] rows = stored.clone();
        rows[X] = x;
        rows[Z] = z;
        return land == null ? new Drawn(rows, index, census, null) : migrate(buffer, input, rows);
    }

    private void measure(double[] smoothing, double[] swing) {
        census.length = arc[count - 1];
        for (int i = 0; i < count; i++) {
            double blocks = blocksAt(i);
            if (held.get(i)) {
                census.held += blocks;
                continue;
            }
            if (smoothing == null || smoothing[i] < 0.5) census.stayedAngular += blocks;
            if (swing == null || swing[i] < 0.5) census.stayedStraight += blocks;
            census.farthestShift = Math.max(census.farthestShift, distance(x[i] - stored[X][i], z[i] - stored[Z][i]));
        }
    }

    private Drawn migrate(PlanformGeometry.MeshBuffer buffer, RiverCourses.River input, double[][] rows) {
        CourseCleft.anchor(stored, count, held, rules, ground);
        double[][] course = rows;
        if (x.length != count) {
            course = new double[rows.length][];
            for (int r = 0; r < rows.length; r++) course[r] = Arrays.copyOf(rows[r], count);
        }
        var stage = new CourseMotion(river, seed, land, course, buffer, (v, line, i) -> new Across(v, line, i).verdict());
        var motion = stage.move();
        stage.finish(seed, ground, input.receiver() < 0, () -> stored);
        if (motion.evolved) {
            int tail = x.length - count, end = motion.line[X].length;
            for (int r = 0; r < rows.length; r++) {
                double[] next = tail == 0 ? motion.line[r] : Arrays.copyOf(motion.line[r], end + tail);
                if (tail > 0) System.arraycopy(rows[r], count, next, end, tail);
                rows[r] = next;
            }
        }
        return new Drawn(rows, motion.evolved ? CourseMotion.remap(stored[PARAM], index, rows[PARAM]) : index,
            census, stage.trace());
    }

    /** Half of the two links at a station. */
    private double blocksAt(int i) {
        return 0.5 * (arc[Math.min(count - 1, i + 1)] - arc[Math.max(0, i - 1)]);
    }

    private double halfWidth(int i) {
        return rules.halfWidth(stored[WIDTH][i]);
    }

    /** From the axis to where the banks are judged. */
    private double bank(int i) {
        return halfWidth(i) + CourseRules.BANK_BLOCKS;
    }

    private double bankTop(int i) {
        return stored[WATER][i] + rules.network.freeboard;
    }

    // ---- what the stored line does

    private void surveyStoredLine() {
        double[] cut = new double[count], fill = new double[count];
        RiverWork.stations(bands, count, (from, to) -> survey(from, to, cut, fill));
        RiverWork.stations(bands, count, (from, to) -> bankLimits(from, to, cut, fill));
    }

    private void survey(int from, int to, double[] cut, double[] fill) {
        for (int i = from; i < to; i++) {
            Across across = new Across(i, i - 1, i + 1);
            storedForeign[i] = across.foreign();
            double left = across.height(-1), right = across.height(1);
            cut[i] = Math.max(left, right) - bankTop(i);
            fill[i] = bankTop(i) - Math.min(left, right);
            freeGap[i] = neighbours.free(station(i), 2 * surveyedShift(i) + halfWidth(i)) - halfWidth(i);
        }
    }

    private void bankLimits(int from, int to, double[] cut, double[] fill) {
        for (int i = from; i < to; i++) {
            double reach = CourseRules.BANK_REACH_WIDTHS * stored[WIDTH][i], deepest = cut[i], lowest = fill[i];
            for (int q = i - 1; q >= 0 && arc[i] - arc[q] <= reach; q--) {
                deepest = Math.max(deepest, cut[q]);
                lowest = Math.max(lowest, fill[q]);
            }
            for (int q = i + 1; q < count && arc[q] - arc[i] <= reach; q++) {
                deepest = Math.max(deepest, cut[q]);
                lowest = Math.max(lowest, fill[q]);
            }
            highestCut[i] = Math.max(rules.cut(stored[WIDTH][i]), deepest + CourseRules.BANK_SLACK_BLOCKS);
            highestFill[i] = Math.max(CourseRules.FREE_BANK_BLOCKS, lowest + CourseRules.BANK_SLACK_BLOCKS);
        }
    }

    private CourseNeighbours.Station station(int i) {
        double far = rules.valley == null || nodes == null || nodes.length == 0 ? rules.farArm(size[i]) : Double.POSITIVE_INFINITY;
        return new CourseNeighbours.Station(river, arc[i], far, stored[X][i], stored[Z][i], stored[WATER][i]);
    }

    /** How far the way to other rivers is measured in advance, in blocks. The few stations that move farther are compared in full. */
    private double surveyedShift(int i) {
        return 2 * rules.smoothing(size[i]) + mostSwing(i);
    }

    private double mostSwing(int i) {
        return (rules.network.floodplainWidthFactor - 1) * size[i] + (CourseRules.WANDER_NODES + rules.network.wiggle) * rules.node;
    }

    /** The line across the river at a station, on the course as it lies now. */
    private final class Across {
        final int i, samples;
        final double nx, nz, cx, cz, half, top, width;
        Refusal end;
        CourseNeighbours.Nearby local = nearby;
        CourseNeighbours.Station compared;

        /** The direction of the river comes from two stations around this one. */
        Across(int i, int before, int after) {
            this.i = i;
            cx = x[i];
            cz = z[i];
            half = halfWidth(i);
            top = bankTop(i);
            width = stored[WIDTH][i];
            int a = Math.max(0, before), b = Math.min(count - 1, after);
            double dx = x[b] - x[a], dz = z[b] - z[a], length = distance(dx, dz);
            nx = length > 0 ? -dz / length : 0;
            nz = length > 0 ? dx / length : 0;
            // A lake or a terrace as wide as one node may not slip through between two samples.
            samples = (int) Math.ceil(bank(i) / rules.node);
        }

        Across(int i, double[][] rows, int at) {
            this.i = i;
            cx = rows[X][at];
            cz = rows[Z][at];
            width = rows[WIDTH][at];
            half = rules.halfWidth(width);
            top = rows[WATER][at] + rules.network.freeboard;
            double dx = rows[X][at + 1] - rows[X][at - 1], dz = rows[Z][at + 1] - rows[Z][at - 1];
            double length = distance(dx, dz);
            nx = length > 0 ? -dz / length : 0;
            nz = length > 0 ? dx / length : 0;
            samples = (int) Math.ceil((half + CourseRules.BANK_BLOCKS) / rules.node);
        }

        /** Samples of the water and its banks in foreign ground, counted by reason. The water at an end of the river is its own. */
        long foreign() {
            long counts = 0;
            Refusal above = arc[i] - leaves <= rules.end(size[i]) ? sourceGround : null;
            Refusal below = enters - arc[i] <= rules.end(size[i]) ? mouthGround : null;
            for (int k = -samples; k <= samples; k++) {
                double t = (half + CourseRules.BANK_BLOCKS) * k / samples;
                Refusal refusal = ground.refusal(cx + nx * t, cz + nz * t);
                if (refusal != null && refusal != above && refusal != below) counts += 1L << COUNT_BITS * refusal.ordinal();
            }
            return counts;
        }

        double height(int side) {
            double t = (half + CourseRules.BANK_BLOCKS) * side;
            return ground.height(cx + nx * t, cz + nz * t);
        }

        /** The first rule that this place breaks more than the stored line does, or null. */
        Refusal verdict() {
            long foreign = foreign();
            if (foreign != 0) {
                for (Refusal reason : Refusal.values()) if (count(foreign, reason) > count(storedForeign[i], reason)) return reason;
            }
            double left = height(-1), right = height(1);
            double shift = distance(cx - stored[X][i], cz - stored[Z][i]);
            boolean plain = rules.valley != null && outsideBed(cx, cz);
            if (Math.max(left, right) - top > (plain ? rules.cut(width) : highestCut[i])) return Refusal.HIGH_BANK;
            if (top - Math.min(left, right) > (plain ? CourseRules.FREE_BANK_BLOCKS : highestFill[i])) return Refusal.LOW_BANK;
            if (rules.valley != null) {
                double bank = half + CourseRules.BANK_BLOCKS;
                if (ground.terrace(cx + nx * bank, cz + nz * bank, top)
                    || ground.terrace(cx - nx * bank, cz - nz * bank, top)) return Refusal.TERRACE;
            }
            if (2 * (shift + Math.max(0, half - halfWidth(i))) <= freeGap[i] && top == bankTop(i)) return null;
            return nearerToOther(this, cx + nx * half, cz + nz * half, shift + half, top)
                || nearerToOther(this, cx - nx * half, cz - nz * half, shift + half, top) ? Refusal.OTHER_RIVER : null;
        }

        // Measure to the stored line. Rounding a corner also moves a station along the neighbouring links.
        private boolean outsideBed(double px, double pz) {
            double r = 0.5 * size[i];
            double dx = px - stored[X][i], dz = pz - stored[Z][i];
            if (dx * dx + dz * dz <= r * r) return false;
            if (dx * dx + dz * dz > 9 * r * r) return true;
            for (int q = i; q > 0 && arc[i] - arc[q] <= 3 * r; q--) {
                if (onBed(q - 1, px, pz, r)) return false;
            }
            for (int q = i; q + 1 < count && arc[q] - arc[i] <= 3 * r; q++) {
                if (onBed(q, px, pz, r)) return false;
            }
            return true;
        }

        private boolean onBed(int q, double px, double pz, double r) {
            double dx = stored[X][q + 1] - stored[X][q], dz = stored[Z][q + 1] - stored[Z][q];
            double x = px - stored[X][q], z = pz - stored[Z][q], squared = dx * dx + dz * dz;
            double u = squared > 0 ? ChannelNetwork.clamp01((x * dx + z * dz) / squared) : 0;
            x -= u * dx;
            z -= u * dz;
            return x * x + z * z <= r * r;
        }

        /**
         * How far the river could move to this side, in blocks and at most {@code to}, when {@code from} is known to be free: the
         * ground stays free, nearer to this river than to another, no more than {@code cut} above the top of the bank, and not
         * lower than the stored line has it. What ends the room is left in {@code end}, or null.
         */
        double room(int side, double from, double to, double cut) {
            double last = from, step = Math.max(1, 0.25 * rules.node);
            double shift = distance(x[i] - stored[X][i], z[i] - stored[Z][i]);
            end = null;
            for (double t = from; t < to + step; t += step) {
                if (rules.valley != null) t = Math.min(t, to);
                double away = bank(i) + t;
                double px = cx + side * nx * away, pz = cz + side * nz * away;
                boolean plain = rules.valley != null && outsideBed(cx + side * nx * t, cz + side * nz * t);
                end = obstacle(px, pz, shift + away, plain ? rules.cut(width) : cut, plain);
                if (end != null) break;
                last = t;
                if (rules.valley != null && t >= to) break;
            }
            return Math.min(to, last);
        }

        private Refusal obstacle(double px, double pz, double away, double cut, boolean plain) {
            double above = ground.height(px, pz) - bankTop(i);
            if (above > cut) return Refusal.HIGH_BANK;
            if (-above > (plain ? CourseRules.FREE_BANK_BLOCKS : highestFill[i])) return Refusal.LOW_BANK;
            if (ground.terrace(px, pz, bankTop(i))) return Refusal.TERRACE;
            Refusal refusal = ground.refusal(px, pz);
            // Foreign ground is free only where the stored river lies in it with its whole width.
            if (refusal != null && count(storedForeign[i], refusal) <= 2 * samples) return refusal;
            return 2 * (away - halfWidth(i)) > freeGap[i] && nearerToOther(this, px, pz, away, top) ? Refusal.OTHER_RIVER : null;
        }

        private static int count(long counts, Refusal reason) {
            return (int) (counts >>> COUNT_BITS * reason.ordinal()) & COUNT_MASK;
        }
    }

    /**
     * Half-gap rule: the point must be nearer to the stored band of this river than to any other band that can move, and outside
     * the margins of all. Where the stored line itself is short of a margin, it need not be better than that line.
     *
     * @param away blocks from the point to the stored station, at most
     */
    private boolean nearerToOther(Across across, double px, double pz, double away, double top) {
        int i = across.i;
        if (across.compared == null) across.compared = station(i);
        var at = across.compared;
        if (top != bankTop(i)) at = new CourseNeighbours.Station(river, arc[i], at.far(), at.x(), at.z(), top - rules.network.freeboard);
        if (across.local.empty(at, px, pz, away)) return false;
        double own = Double.POSITIVE_INFINITY;
        // The nearest part of the own band is at most this far away. Missing a nearer one would only make the rule stricter.
        for (int q = i; q > 0 && arc[i] - arc[q] <= 2 * away; q--) {
            own = Math.min(own, toStoredBand(q - 1, px, pz));
            if (!(own > 0)) return false;
        }
        for (int q = i; q + 1 < count && arc[q] - arc[i] <= 2 * away; q++) {
            own = Math.min(own, toStoredBand(q, px, pz));
            if (!(own > 0)) return false;
        }
        return across.local.taken(at, px, pz, Math.max(0, -freeGap[i]), own);
    }

    private double toStoredBand(int q, double px, double pz) {
        double dx = stored[X][q + 1] - stored[X][q], dz = stored[Z][q + 1] - stored[Z][q], squared = dx * dx + dz * dz;
        double t = squared == 0 ? 0 : ChannelNetwork.clamp01(((px - stored[X][q]) * dx + (pz - stored[Z][q]) * dz) / squared);
        return distance(stored[X][q] + t * dx - px, stored[Z][q] + t * dz - pz)
            - (halfWidth(q) + t * (halfWidth(q + 1) - halfWidth(q)));
    }

    // ---- two levels of change, each taken back where it is refused

    private abstract class Level {
        /** Places all moving stations on the first and last passes, otherwise only those whose shares changed. */
        abstract void place(double[] share, double[] previous, BitSet moved);

        /** Whether the level moves this station at all. */
        abstract boolean moves(int i);

        abstract Refusal verdict(int i);

        /** First and last station that a verdict looks at. */
        abstract int from(int i);
        abstract int to(int i);

        /** Blocks over which the level fades out beside a station that gave it up. */
        abstract double fade(int i);
    }

    /**
     * Carries out a level and takes it back where it is refused. A station without a share is not judged: there lies what was
     * allowed before. Returns the shares, or null when some station is still refused after the last round. Then the level is taken
     * back everywhere.
     */
    private double[] settle(Level level, double[] refusedBlocks) {
        double[] share = new double[count];
        Arrays.fill(share, 1);
        level.place(share, null, null);
        BitSet counted = new BitSet(count);
        // Every moving station is touched in the first round. A clean fit needs no fade or second column.
        double[] keep = refused(level, share, null, null, counted, refusedBlocks, 0);
        if (keep == null) return share;
        var filters = fadePlan(level);
        BitSet moved = new BitSet(count);
        for (int round = 1; round < ROUNDS; round++) {
            double[] next = filters.faded(keep);
            moved.clear();
            level.place(next, share, moved);
            share = next;
            if (moved.isEmpty() || refused(level, share, keep, moved, counted, refusedBlocks, round) == null) return share;
        }
        Arrays.fill(share, 0);
        level.place(share, null, null);
        return null;
    }

    private CourseFilters fadePlan(Level level) {
        double[] fade = new double[count];
        for (int i = 0; i < count; i++) fade[i] = level.fade(i);
        var filters = new CourseFilters(arc);
        filters.plan(fade);
        return filters;
    }

    /** Returns the reduced shares, or null if no station refused this round. */
    private double[] refused(Level level, double[] share, double[] keep, BitSet moved, BitSet counted,
                             double[] refusedBlocks, int round) {
        boolean refused = false;
        for (int i = 0; i < count; i++) {
            if (share[i] == 0 || !level.moves(i)) continue;
            if (moved != null) {
                int touched = moved.nextSetBit(level.from(i));
                if (touched < 0 || touched > level.to(i)) continue;
            }
            Refusal reason = verdict(level, i);
            if (reason == null) continue;
            refused = true;
            if (keep == null) keep = share.clone();
            keep[i] = round < GENTLE_ROUNDS ? Math.max(0, keep[i] - SHARE_STEP) : 0;
            if (!counted.get(i)) countRefusal(level, refusedBlocks, counted, i, reason);
        }
        return refused ? keep : null;
    }

    private Refusal verdict(Level level, int i) {
        return rules.valley != null && CourseCleft.outside(stored, i, x[i], z[i], rules, ground)
            ? Refusal.HIGH_BANK : level.verdict(i);
    }

    private void countRefusal(Level level, double[] refusedBlocks, BitSet counted, int i, Refusal verdict) {
        if (census.firstRefusal != null && level instanceof Smoothing) census.firstRefusal[i] = (byte) (1 + verdict.ordinal());
        refusedBlocks[verdict.ordinal()] += blocksAt(i);
        counted.set(i);
    }

    /**
     * Averages the stored line. The width of the average grows from zero at a held stretch, so the course leaves it in the stored
     * direction and without a corner. To a single held station the averaged line bends over from both sides. An incised bend
     * is moved back into the channel before the banks are checked.
     */
    private final class Smoothing extends Level {
        final double[] width = new double[count];
        private final CourseFilters.Bell bell = new CourseFilters.Bell(stored, arc);
        private final CourseFairing bend;

        Smoothing() {
            BitSet stretches = new BitSet(count);
            for (int i = 0; i < count; i++) if (held.get(i) && !single(i)) stretches.set(i);
            double[] away = apart(stretches);
            for (int i = 0; i < count; i++) {
                double full = rules.smoothing(size[i]);
                if (rules.valley != null) {
                    double broad = Planform.smooth((size[i] - 16) / 8);
                    full = Math.max(full, (1.8 - 0.25 * broad) * size[i]);
                }
                double t = Math.min(1, away[i] / (CourseRules.SMOOTHING_ONSET * full));
                width[i] = full * t * (2 - t);
            }
            bend = rules.valley == null ? null : new CourseFairing(stored, arc, held);
            if (bend != null) {
                for (int i = 0; i < count; i++) {
                    if (!held.get(i)) average(i, 1);
                    boolean high = highestCut[i] > rules.cut(stored[WIDTH][i]) + CourseRules.BANK_SLACK_BLOCKS;
                    bend.start(i, x[i], z[i], high);
                }
                bend.fit();
            }
        }

        @Override boolean moves(int i) { return !held.get(i); }
        @Override int from(int i) { return Math.max(0, i - 1); }
        @Override int to(int i) { return Math.min(count - 1, i + 1); }
        @Override double fade(int i) { return rules.smoothing(size[i]); }
        @Override Refusal verdict(int i) { return new Across(i, i - 1, i + 1).verdict(); }

        @Override void place(double[] share, double[] previous, BitSet moved) {
            for (int i = 0; i < count; i++) {
                if (previous != null && share[i] == previous[i] || !moves(i)) continue;
                if (moved != null) moved.set(i);
                if (bend == null) average(i, share[i]);
                else {
                    x[i] = stored[X][i] + share[i] * (bend.x[i] - stored[X][i]);
                    z[i] = stored[Z][i] + share[i] * (bend.z[i] - stored[Z][i]);
                }
            }
        }

        private void average(int i, double share) {
            bell.average(i, width[i], share);
            x[i] = bell.meanX;
            z[i] = bell.meanZ;
            int above = held.previousSetBit(i), below = held.nextSetBit(i);
            bendTo(above, i, share, arc[below] - arc[above]);
            bendTo(below, i, share, arc[below] - arc[above]);
        }

        /** Carries a station along with a single held one that the average misses, and less so with the distance from it. */
        private void bendTo(int pin, int i, double share, double farthest) {
            if (!single(pin)) return;
            double reach = Math.min(CourseRules.SMOOTHING_ONSET * rules.smoothing(size[pin]), farthest);
            double pull = reach > 0 ? 1 - Planform.smooth(Math.abs(arc[i] - arc[pin]) / reach) : 1;
            if (pull == 0) return;
            bell.average(pin, width[pin], share);
            x[i] += pull * (stored[X][pin] - bell.meanX);
            z[i] += pull * (stored[Z][pin] - bell.meanZ);
        }
    }

    static double[][] smoothAxis(double[][] nodes, double[] width, CourseRules rules) {
        return CourseSwing.smoothAxis(nodes, width, rules);
    }

    /** Moves the smoothed line sideways: meanders and wander, as far as ground, neighbours and bends leave room for them. */
    private final class Swing extends Level {
        final double[] baseX = Arrays.copyOf(x, count), baseZ = Arrays.copyOf(z, count);
        final double[] along = ChannelNetwork.arc(new double[][] {baseX, baseZ});
        final double[] nx, nz, offset;
        /** Stations half a width before and after, for the curvature that the river itself feels. */
        final int[] before = new int[count], after = new int[count];

        Swing() {
            double[][] normals = ChannelNetwork.normals(new double[][] {baseX, baseZ});
            nx = normals[0];
            nz = normals[1];
            if (rules.valley != null && nodes != null && nodes.length > 0) {
                var terrain = rules.valley;
                land = new CourseLand(rules, new double[][] {baseX, baseZ}, normals, size, held,
                    terrain.lattice(), terrain.originX(), terrain.originZ());
                land.survey(terrain.floor(), nodes, terrain.rock(), stored[PARAM]);
                approach.limit(land, index, along, stored[WIDTH]);
            }
            CourseSwing.curvatureStations(along, size, before, after);
            offset = new SwingPlan(this).offsets();
        }

        @Override boolean moves(int i) { return offset[i] != 0 && !held.get(i); }
        @Override int from(int i) { return before[i]; }
        @Override int to(int i) { return after[i]; }
        @Override double fade(int i) { return CourseRules.SWING_FADE_WAVES * rules.network.meanderWavelengthWidths * size[i]; }

        @Override void place(double[] share, double[] previous, BitSet moved) {
            for (int i = 0; i < count; i++) {
                if (previous != null && share[i] == previous[i] || !moves(i)) continue;
                if (moved != null) moved.set(i);
                x[i] = baseX[i] + nx[i] * offset[i] * share[i];
                z[i] = baseZ[i] + nz[i] * offset[i] * share[i];
            }
        }

        @Override Refusal verdict(int i) {
            double radius = (land == null ? CourseRules.MIN_RADIUS_WIDTHS : 2.25) * size[i];
            if (Math.abs(ChannelNetwork.menger(x, z, before[i], i, after[i])) * radius > 1
                    && Math.abs(bend(i)) * radius <= 1) return Refusal.TIGHT_BEND;
            return new Across(i, i - 1, i + 1).verdict();
        }

        /** Curvature of the line without swing. */
        double bend(int i) {
            return ChannelNetwork.menger(baseX, baseZ, before[i], i, after[i]);
        }
    }

    /** Sideways offsets of a river in blocks along the left normal of its smoothed line. */
    private final class SwingPlan {
        /** Rows of the noise field, one for each thing that varies. */
        private static final int WAVE = 0, WAVE_DETAIL = 1, REACH = 2, BEND = 3, WANDER = 4, WIGGLE = 5, WIGGLE_DETAIL = 6;
        private static final int PERTURBATION = 7, DRIFT = 8;

        private final Swing line;
        private final double[] along;
        private final double[] wave = new double[count], strength = new double[count], grade = new double[count];
        private final double[] fade = new double[count], brief = new double[count], centring = new double[count], wanted = new double[count];
        private final Refusal[] confined = new Refusal[count];
        private final byte[] ends = land == null ? null : new byte[2 * count];
        private final Room low = new Room(), cut = new Room();
        private double[] meander = new double[count], wander = new double[count], wiggle = new double[count];

        SwingPlan(Swing line) {
            this.line = line;
            along = line.along;
        }

        /** Smooth noise from -1 to 1 that takes a new value about once per unit. */
        private double noise(int row, double at) {
            return 2 * ValueNoise.at(seed, at, row) - 1;
        }

        double[] offsets() {
            layOutWaves();
            RiverWork.stations(bands, count, this::survey);
            if (land != null) for (int i = 0; i < count; i++) {
                if (grade[i] > CourseSteering.STEEP) land.steep.set(i);
                if ((ends[2 * i] & 8) != 0) land.rightWall.set(i);
                if ((ends[2 * i + 1] & 8) != 0) land.leftWall.set(i);
                land.log.room(size[i], blocksAt(i), (byte) (ends[2 * i] & 7));
                land.log.room(size[i], blocksAt(i), (byte) (ends[2 * i + 1] & 7));
            }
            var filters = new CourseFilters(arc);
            filters.plan(centring);
            double[] middle = low.centre(meander, filters);
            low.take(middle, meander);
            cut.take(middle, null);
            double[] shift = fitWander(filters);
            filters.plan(fade);
            meander = filters.faded(meander);
            wander = filters.faded(wander);
            filters.plan(brief);
            wiggle = filters.faded(wiggle);
            double[] offset = combine(middle, shift);
            if (land != null) steer(offset, filters);
            return offset;
        }

        private void survey(int from, int to) {
            var local = bands == null ? nearby : neighbours.new Nearby();
            double wanderMost = CourseRules.WANDER_NODES * rules.node, wiggleMost = rules.network.wiggle * rules.node;
            for (int i = from; i < to; i++) {
                fade[i] = line.fade(i);
                brief[i] = rules.smoothing(size[i]);
                centring[i] = CourseRules.SWING_CENTRE_WAVES * rules.network.meanderWavelengthWidths * size[i];
                double onset = Planform.smooth(apart[i]
                    / Math.max(CourseRules.SWING_ONSET_WIDTHS * size[i], CourseRules.SWING_ONSET_NODES * rules.node));
                if (onset == 0 && land == null) continue;
                double bend = line.bend(i);
                meander[i] = Math.min(meanders(i, bend) * onset, CourseRules.SWING_PER_BLOCK * apart[i]);
                wiggle[i] = wiggleMost * onset;
                wander[i] = wiggle[i] + Math.min(wanderMost, turnable(bend)) * onset;
                wanted[i] = meander[i] + wander[i];
                Across across = new Across(i, i - 1, i + 1);
                across.local = local;
                if (land == null) ordinaryRoom(i, across);
                else valleyRoom(i, across, bend);
            }
        }

        private void valleyRoom(int i, Across across, double bend) {
            low.left[i] = freedom(across, 1, bend);
            Refusal plus = across.end;
            low.right[i] = freedom(across, -1, bend);
            confined[i] = across.end == null || plus != null && low.left[i] <= low.right[i] ? plus : across.end;
            land.freeRight[i] = low.left[i];
            land.freeLeft[i] = low.right[i];
            cut.left[i] = wanderRoom(across, 1, low.left[i], wander[i]);
            cut.right[i] = wanderRoom(across, -1, low.right[i], wander[i]);
        }

        private void ordinaryRoom(int i, Across across) {
            double freeCut = CourseRules.freeCut(stored[WIDTH][i]);
            low.left[i] = across.room(1, 0, 2 * meander[i], freeCut);
            Refusal left = across.end;
            low.right[i] = across.room(-1, 0, 2 * meander[i], freeCut);
            Refusal right = across.end;
            cut.left[i] = across.room(1, low.left[i], low.left[i] + 2 * wander[i], highestCut[i]);
            if (left == null) left = across.end;
            cut.right[i] = across.room(-1, low.right[i], low.right[i] + 2 * wander[i], highestCut[i]);
            if (right == null) right = across.end;
            confined[i] = right == null || left != null && cut.left[i] <= cut.right[i] ? left : right;
        }

        private double[] fitWander(CourseFilters filters) {
            for (int i = 0; i < count; i++) {
                cut.left[i] = Math.max(0, cut.left[i] - meander[i]);
                cut.right[i] = Math.max(0, cut.right[i] - meander[i]);
            }
            double[] shift = cut.centre(wander, filters);
            cut.take(shift, wander);
            for (int i = 0; i < count; i++) {
                wiggle[i] = Math.min(wiggle[i], wander[i]);
                wander[i] -= wiggle[i];
            }
            return shift;
        }

        private double[] combine(double[] middle, double[] shift) {
            double[] offset = new double[count];
            double phase = FlowRouting.ditherHash(seed, 0), turn = CourseRules.WANDER_TURN_NODES * rules.node;
            double turns = 0;
            for (int i = 0; i < count; i++) {
                if (confined[i] != null && meander[i] + wander[i] + wiggle[i] < 0.5 * wanted[i]) {
                    census.swingConfined[confined[i].ordinal()] += blocksAt(i);
                    if (land != null && confined[i] == Refusal.HIGH_BANK) land.log.confined(size[i], blocksAt(i));
                }
                if (i > 0) {
                    double step = along[i] - along[i - 1];
                    phase += step / wave[i];
                    turns += step / (CourseRules.WIGGLE_TURN_WIDTHS * size[i]);
                }
                offset[i] = middle[i] + shift[i] + wander[i] * noise(WANDER, along[i] / turn)
                    + wiggle[i] * ((1 - CourseRules.WIGGLE_DETAIL_SHARE) * noise(WIGGLE, turns)
                        + CourseRules.WIGGLE_DETAIL_SHARE * noise(WIGGLE_DETAIL, turns / CourseRules.WIGGLE_DETAIL));
                if (land != null && !land.steep.get(i)) {
                    double w = size[i];
                    double open = Planform.smooth(((land.freeLeft[i] + land.freeRight[i]) / w - 1) / 3);
                    double mix = open * Planform.smooth((0.018 - grade[i]) / 0.006);
                    double kick = 2.6 * w * noise(PERTURBATION, phase * 1.65) * Planform.smooth(apart[i] / (4 * w));
                    offset[i] += mix * (land.fit(i, kick) - offset[i]);
                    if (mix > 0) meander[i] *= 1 - mix;
                }
                if (!(meander[i] > 0)) continue;
                double ratio = Math.min(meander[i] / wave[i], ChannelNetwork.SG_AMP[ChannelNetwork.SG_OMEGAS - 1]);
                double omega = land == null ? ChannelNetwork.sgInvert(ChannelNetwork.SG_AMP, ratio, true)
                    : CourseSwing.inverse(ChannelNetwork.SG_AMP, ratio, true);
                offset[i] += meander[i] * ChannelNetwork.sgShape(omega, phase);
            }
            return offset;
        }

        private void steer(double[] offset, CourseFilters filters) {
            new CourseSteering(land, along, seed).shape(offset);
            double drift = 0;
            for (int i = 1; i + 1 < count; i++) {
                drift += (along[i] - along[i - 1]) / (3.5 * size[i]);
                double confinedShare = 1 - Planform.smooth((land.freeLeft[i] + land.freeRight[i]) / size[i]);
                offset[i] += 0.22 * size[i] * noise(DRIFT, drift) * confinedShare * Planform.smooth(apart[i] / (2 * size[i]));
            }
            approach.deflect(land, index, along, offset);
            for (int i = 0; i < count; i++) brief[i] = 1.25 * size[i];
            filters.halfReach(brief);
            filters.smooth(offset);
        }

        private double wanderRoom(Across across, int side, double free, double wanted) {
            int q = across.i;
            double limit = Math.min(land.join[q], Math.min(wanted, size[q]));
            return free >= limit ? free : across.room(side, free, limit, highestCut[q]);
        }

        private double freedom(Across across, int side, double bend) {
            int q = across.i;
            double curvature = side * bend;
            double floor = (grade[q] > CourseSteering.STEEP ? 2 : 8) * size[q] + bank(q);
            double edge = Math.max(0, Math.min(floor, curvature > 0 ? 1 / curvature : Double.POSITIVE_INFINITY) - bank(q));
            double to = Math.min(edge, land.join[q]);
            double free = across.room(side, 0, to, rules.cut(stored[WIDTH][q]));
            if (free >= to) across.end = null;
            // Replay walls and floating point counts in station order once both banks have been surveyed.
            byte reason = CourseLog.end(across.end, land.join[q] < edge);
            ends[2 * q + (side > 0 ? 0 : 1)] = (byte) (reason | (across.end == Refusal.HIGH_BANK ? 8 : 0));
            return free;
        }

        /** Blocks to both sides of a line over which the river may move. */
        private final class Room {
            final double[] left = new double[count], right = new double[count];

            /**
             * A slowly changing line inside this room that has as much of the wanted blocks as possible on both sides, and stays
             * at 0 where 0 has enough. The average of places that are all inside the room of a station is inside it too.
             */
            double[] centre(double[] wanted, CourseFilters filters) {
                double[] a = filters.lowest(left), b = filters.lowest(right), middle = filters.lowest(wanted);
                for (int i = 0; i < count; i++) {
                    double most = Math.min(middle[i], 0.5 * (a[i] + b[i]));
                    middle[i] = a[i] < most ? a[i] - most : b[i] < most ? most - b[i] : 0;
                }
                filters.smooth(middle);
                return middle;
            }

            /** Measures the room from another line on, and cuts the wanted blocks down to what it has on both sides. */
            void take(double[] middle, double[] wanted) {
                for (int i = 0; i < count; i++) {
                    left[i] = Math.max(0, left[i] - middle[i]);
                    right[i] = Math.max(0, right[i] + middle[i]);
                    if (wanted != null) wanted[i] = Math.min(wanted[i], Math.min(left[i], right[i]));
                }
            }
        }

        /** Wavelength in blocks and strength as half amplitude per wavelength, both varying along the river. */
        private void layOutWaves() {
            double waves = 0;
            for (int i = 0; i < count; i++) {
                double mean = rules.network.meanderWavelengthWidths * size[i];
                if (i > 0) waves += (along[i] - along[i - 1]) / mean;
                double length = 0.7 * noise(WAVE, waves / CourseRules.WAVE_VARIATION_WAVES)
                    + 0.3 * noise(WAVE_DETAIL, waves / CourseRules.WAVE_DETAIL_WAVES);
                wave[i] = mean * (1 + CourseRules.WAVE_VARIATION * length);
                strength[i] = ChannelNetwork.SG_AMP_MEAN
                    * (1 + CourseRules.REACH_VARIATION * noise(REACH, waves / CourseRules.REACH_VARIATION_WAVES))
                    * (1 + CourseRules.BEND_VARIATION * noise(BEND, waves / CourseRules.BEND_VARIATION_WAVES));
            }
        }

        /** Half amplitude the river would like here, before ground and neighbours have a say. */
        private double meanders(int i, double bend) {
            var network = rules.network;
            double slope = ChannelNetwork.slopeOver(stored[WATER], arc, i, wave[i]);
            grade[i] = slope;
            double gentle = Math.max(ChannelNetwork.clamp01((network.meanderMaxSlope - slope) / (0.25 * network.meanderMaxSlope)),
                CourseRules.STEEP_SHARE * ChannelNetwork.clamp01((CourseRules.STEEP_END_SLOPE - slope)
                    / (CourseRules.STEEP_END_SLOPE - network.meanderMaxSlope)));
            double wide = ChannelNetwork.clamp01((size[i] - 0.75 * network.meanderMinWidth) / (0.5 * network.meanderMinWidth));
            // The width stands for strength against the bank. In soft ground a brook has enough of it too.
            if (land != null) wide = Math.max(wide, land.softness(i));
            // What the line itself bends is no longer there for the meander.
            double budget = 1 / (ChannelNetwork.LINE_MIN_RADIUS_WIDTHS * size[i]) - Math.abs(bend);
            if (!(gentle * wide > 0 && budget > 0)) return 0;
            double radius = Math.max(ChannelNetwork.MEANDER_MIN_RADIUS_WIDTHS * size[i], 1 / budget) / wave[i];
            double omega = land == null ? ChannelNetwork.sgInvert(ChannelNetwork.SG_RADIUS, radius, false)
                : CourseSwing.inverse(ChannelNetwork.SG_RADIUS, radius, false);
            double turnable = ChannelNetwork.sgAt(ChannelNetwork.SG_AMP, omega);
            if (radius > ChannelNetwork.SG_RADIUS[0]) turnable *= ChannelNetwork.SG_RADIUS[0] / radius;
            double share = Math.min(Math.min(strength[i], network.meanderAmplitudeWavelengths), turnable);
            double room = land == null ? (network.floodplainWidthFactor - 1) * size[i] : Math.max(land.left[i], land.right[i]);
            return gentle * wide * Math.min(Math.min(share * wave[i], room), turnable(bend));
        }

        /** Largest offset that cannot fold the line on the inside of its own bend. */
        private double turnable(double curvature) {
            double bend = Math.abs(curvature);
            return bend > 0 ? ChannelNetwork.MEANDER_FOLD_SHARE / bend : Double.POSITIVE_INFINITY;
        }
    }
}
