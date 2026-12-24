package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/**
 * Natural course of one river, drawn over the lattice line that the network stage finished. Every stored vertex keeps its water,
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
    record Drawn(double[][] rows, int[] index, Census census) {}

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
    private static final int WORK_COLUMNS = 48;

    /** A refused station gives up a quarter of its share in each of the first rounds, then all of it. */
    private static final double SHARE_STEP = 0.25;
    private static final int GENTLE_ROUNDS = 4, ROUNDS = 24;

    private final CourseRules rules;
    private final Ground ground;
    private final CourseNeighbours neighbours;
    private final int river, seed;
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
                       CourseNeighbours neighbours) {
        this.river = river;
        this.seed = seed;
        this.rules = rules;
        this.ground = ground;
        this.neighbours = neighbours;
        index = new int[rows[0].length];
        int stations = layOut(rows, mouth, fixed, index);
        count = index[mouth] + 1;
        held = new BitSet(count);
        for (int i = 0; i <= mouth; i++) if (keepsPlace(fixed, mouth, i)) held.set(index[i]);
        stored = new double[rows.length][stations];
        for (int r = 0; r < rows.length; r++) {
            for (int i = 0; i < index.length; i++) {
                int from = index[i], to = i + 1 < index.length ? index[i + 1] : stations;
                stored[r][from] = rows[r][i];
                for (int q = from + 1; q < to; q++) {
                    stored[r][q] = EpochPlanformCorridor.lerp(rows[r][i], rows[r][i + 1], (double) (q - from) / (to - from));
                }
            }
        }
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
     * @param rows   its stored profile, rows as in {@link ChannelNetwork#profile}, not changed
     * @param mouth  the last vertex that belongs to the river; vertices after it stay
     * @param fixed  vertices that keep their place; the source and the mouth always do
     * @param seed   makes the variation of this river its own
     */
    static Drawn draw(int river, double[][] rows, int mouth, BitSet fixed, int seed, CourseRules rules, Ground ground,
                      CourseNeighbours neighbours) {
        if (fixed.nextClearBit(1) >= mouth) return null;
        return new CourseLine(river, rows, mouth, fixed, seed, rules, ground, neighbours).draw();
    }

    /** Upper bound for what one instance holds while it draws a river of this many stations, in bytes. */
    static long workspaceBytes(int stations) {
        return WORK_COLUMNS * AdaptiveLeaves.arrayBytes(8L * stations);
    }

    /** Stations the course of this river will have. */
    static int stations(double[][] rows, int mouth, BitSet fixed) {
        return layOut(rows, mouth, fixed, new int[rows[0].length]);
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

    private Drawn draw() {
        surveyStoredLine();
        double[] smoothing = settle(new Smoothing(), census.smoothingRefused);
        if (smoothing == null) census.smoothingWithdrawn++;
        double[] swing = settle(new Swing(), census.swingRefused);
        if (swing == null) census.swingWithdrawn++;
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
        double[][] rows = stored.clone();
        rows[X] = x;
        rows[Z] = z;
        return new Drawn(rows, index, census);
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
        for (int i = 0; i < count; i++) {
            Across across = new Across(i, i - 1, i + 1);
            storedForeign[i] = across.foreign();
            double left = across.height(-1), right = across.height(1);
            cut[i] = Math.max(left, right) - bankTop(i);
            fill[i] = bankTop(i) - Math.min(left, right);
            freeGap[i] = neighbours.free(station(i), 2 * surveyedShift(i) + halfWidth(i)) - halfWidth(i);
        }
        for (int i = 0; i < count; i++) {
            double reach = CourseRules.BANK_REACH_WIDTHS * stored[WIDTH][i], deepest = cut[i], lowest = fill[i];
            for (int q = i - 1; q >= 0 && arc[i] - arc[q] <= reach; q--) {
                deepest = Math.max(deepest, cut[q]);
                lowest = Math.max(lowest, fill[q]);
            }
            for (int q = i + 1; q < count && arc[q] - arc[i] <= reach; q++) {
                deepest = Math.max(deepest, cut[q]);
                lowest = Math.max(lowest, fill[q]);
            }
            highestCut[i] = Math.max(CourseRules.freeCut(stored[WIDTH][i]), deepest + CourseRules.BANK_SLACK_BLOCKS);
            highestFill[i] = Math.max(CourseRules.FREE_BANK_BLOCKS, lowest + CourseRules.BANK_SLACK_BLOCKS);
        }
    }

    private CourseNeighbours.Station station(int i) {
        return new CourseNeighbours.Station(river, arc[i], rules.farArm(size[i]), stored[X][i], stored[Z][i], stored[WATER][i]);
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
        final double nx, nz;
        Refusal end;

        /** The direction of the river comes from two stations around this one. */
        Across(int i, int before, int after) {
            this.i = i;
            int a = Math.max(0, before), b = Math.min(count - 1, after);
            double dx = x[b] - x[a], dz = z[b] - z[a], length = distance(dx, dz);
            nx = length > 0 ? -dz / length : 0;
            nz = length > 0 ? dx / length : 0;
            // A lake or a terrace as wide as one node may not slip through between two samples.
            samples = (int) Math.ceil(bank(i) / rules.node);
        }

        /** Samples of the water and its banks in foreign ground, counted by reason. The water at an end of the river is its own. */
        long foreign() {
            long counts = 0;
            Refusal above = arc[i] - leaves <= rules.end(size[i]) ? sourceGround : null;
            Refusal below = enters - arc[i] <= rules.end(size[i]) ? mouthGround : null;
            for (int k = -samples; k <= samples; k++) {
                double t = bank(i) * k / samples;
                Refusal refusal = ground.refusal(x[i] + nx * t, z[i] + nz * t);
                if (refusal != null && refusal != above && refusal != below) counts += 1L << COUNT_BITS * refusal.ordinal();
            }
            return counts;
        }

        double height(int side) {
            double t = bank(i) * side;
            return ground.height(x[i] + nx * t, z[i] + nz * t);
        }

        /** The first rule that this place breaks more than the stored line does, or null. */
        Refusal verdict() {
            long foreign = foreign();
            if (foreign != 0) {
                for (Refusal reason : Refusal.values()) if (count(foreign, reason) > count(storedForeign[i], reason)) return reason;
            }
            double left = height(-1), right = height(1);
            if (Math.max(left, right) - bankTop(i) > highestCut[i]) return Refusal.HIGH_BANK;
            if (bankTop(i) - Math.min(left, right) > highestFill[i]) return Refusal.LOW_BANK;
            double shift = distance(x[i] - stored[X][i], z[i] - stored[Z][i]);
            if (2 * shift <= freeGap[i]) return null;
            double half = halfWidth(i);
            return nearerToOther(i, x[i] + nx * half, z[i] + nz * half, shift + half)
                || nearerToOther(i, x[i] - nx * half, z[i] - nz * half, shift + half) ? Refusal.OTHER_RIVER : null;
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
                double away = bank(i) + t;
                end = obstacle(x[i] + side * nx * away, z[i] + side * nz * away, shift + away, cut);
                if (end != null) break;
                last = t;
            }
            return Math.min(to, last);
        }

        private Refusal obstacle(double px, double pz, double away, double cut) {
            double above = ground.height(px, pz) - bankTop(i);
            if (above > cut) return Refusal.HIGH_BANK;
            if (-above > highestFill[i]) return Refusal.LOW_BANK;
            if (ground.terrace(px, pz, bankTop(i))) return Refusal.TERRACE;
            Refusal refusal = ground.refusal(px, pz);
            // Foreign ground is free only where the stored river lies in it with its whole width.
            if (refusal != null && count(storedForeign[i], refusal) <= 2 * samples) return refusal;
            return 2 * (away - halfWidth(i)) > freeGap[i] && nearerToOther(i, px, pz, away) ? Refusal.OTHER_RIVER : null;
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
    private boolean nearerToOther(int i, double px, double pz, double away) {
        double own = Double.POSITIVE_INFINITY;
        // The nearest part of the own band is at most this far away. Missing a nearer one would only make the rule stricter.
        for (int q = i; q > 0 && arc[i] - arc[q] <= 2 * away; q--) own = Math.min(own, toStoredBand(q - 1, px, pz));
        for (int q = i; q + 1 < count && arc[q] - arc[i] <= 2 * away; q++) own = Math.min(own, toStoredBand(q, px, pz));
        return own > 0 && neighbours.taken(station(i), px, pz, Math.max(0, -freeGap[i]), own);
    }

    private double toStoredBand(int q, double px, double pz) {
        double dx = stored[X][q + 1] - stored[X][q], dz = stored[Z][q + 1] - stored[Z][q], squared = dx * dx + dz * dz;
        double t = squared == 0 ? 0 : ChannelNetwork.clamp01(((px - stored[X][q]) * dx + (pz - stored[Z][q]) * dz) / squared);
        return distance(stored[X][q] + t * dx - px, stored[Z][q] + t * dz - pz)
            - (halfWidth(q) + t * (halfWidth(q + 1) - halfWidth(q)));
    }

    // ---- two levels of change, each taken back where it is refused

    private abstract class Level {
        /** Puts the station where this share of the change leaves it. */
        abstract void place(int i, double share);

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
        double[] keep = new double[count], share = new double[count], fade = new double[count];
        Arrays.fill(keep, 1);
        for (int i = 0; i < count; i++) fade[i] = level.fade(i);
        BitSet moved = new BitSet(count), counted = new BitSet(count);
        for (int round = 0; round < ROUNDS; round++) {
            double[] next = round == 0 ? keep.clone() : faded(keep, fade);
            moved.clear();
            for (int i = 0; i < count; i++) {
                if (next[i] == share[i] || !level.moves(i)) continue;
                level.place(i, next[i]);
                moved.set(i);
            }
            share = next;
            boolean refused = false;
            for (int i = 0; i < count; i++) {
                if (share[i] == 0 || !level.moves(i)) continue;
                int touched = moved.nextSetBit(level.from(i));
                if (touched < 0 || touched > level.to(i)) continue;
                Refusal verdict = level.verdict(i);
                if (verdict == null) continue;
                refused = true;
                keep[i] = round < GENTLE_ROUNDS ? Math.max(0, keep[i] - SHARE_STEP) : 0;
                if (!counted.get(i)) refusedBlocks[verdict.ordinal()] += blocksAt(i);
                counted.set(i);
            }
            if (!refused) return share;
        }
        for (int i = 0; i < count; i++) if (level.moves(i)) level.place(i, 0);
        return null;
    }

    /** A smooth line never above {@code most}. */
    private double[] faded(double[] most, double[] reach) {
        double[] smooth = averaged(lowest(most, reach), reach);
        for (int i = 0; i < count; i++) smooth[i] = Math.min(smooth[i], most[i]);
        return smooth;
    }

    private double[] lowest(double[] values, double[] reach) {
        double[] result = new double[count];
        for (int i = 0; i < count; i++) {
            double low = values[i];
            for (int q = i - 1; q >= 0 && arc[i] - arc[q] <= reach[i]; q--) low = Math.min(low, values[q]);
            for (int q = i + 1; q < count && arc[q] - arc[i] <= reach[i]; q++) low = Math.min(low, values[q]);
            result[i] = low;
        }
        return result;
    }

    /** Average over the reach to both sides. Two passes over half of it leave no corner where the values begin to fall or rise. */
    private double[] averaged(double[] values, double[] reach) {
        double[] half = new double[count];
        for (int i = 0; i < count; i++) half[i] = 0.5 * reach[i];
        return ChannelNetwork.movingAverage(ChannelNetwork.movingAverage(values, arc, half), arc, half);
    }

    /**
     * Averages the stored line. The width of the average grows from zero at a held stretch, so the course leaves it in the stored
     * direction and without a corner. To a single held station the averaged line bends over from both sides. A share takes width
     * from the average instead of mixing the staircase back in.
     */
    private final class Smoothing extends Level {
        final double[] width = new double[count];
        private double meanX, meanZ;

        Smoothing() {
            BitSet stretches = new BitSet(count);
            for (int i = 0; i < count; i++) if (held.get(i) && !single(i)) stretches.set(i);
            double[] away = apart(stretches);
            for (int i = 0; i < count; i++) {
                double full = rules.smoothing(size[i]);
                double t = Math.min(1, away[i] / (CourseRules.SMOOTHING_ONSET * full));
                width[i] = full * t * (2 - t);
            }
        }

        @Override boolean moves(int i) { return !held.get(i); }
        @Override int from(int i) { return Math.max(0, i - 1); }
        @Override int to(int i) { return Math.min(count - 1, i + 1); }
        @Override double fade(int i) { return rules.smoothing(size[i]); }
        @Override Refusal verdict(int i) { return new Across(i, i - 1, i + 1).verdict(); }

        @Override void place(int i, double share) {
            average(i, share);
            x[i] = meanX;
            z[i] = meanZ;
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
            average(pin, share);
            x[i] += pull * (stored[X][pin] - meanX);
            z[i] += pull * (stored[Z][pin] - meanZ);
        }

        private void average(int i, double share) {
            // (1 - t^2)^3 over three standard deviations: a bell curve in plain arithmetic that ends.
            double reach = 3 * width[i] * share, sumX = 0, sumZ = 0, sum = 0;
            for (int q = i; q >= 0 && arc[i] - arc[q] < reach; q--) {
                double weight = weight((arc[i] - arc[q]) / reach, q);
                sumX += weight * stored[X][q];
                sumZ += weight * stored[Z][q];
                sum += weight;
            }
            for (int q = i + 1; q < count && arc[q] - arc[i] < reach; q++) {
                double weight = weight((arc[q] - arc[i]) / reach, q);
                sumX += weight * stored[X][q];
                sumZ += weight * stored[Z][q];
                sum += weight;
            }
            // Beyond an end the line goes on as its point reflection, so a straight river stays straight up to its end.
            for (int q = 1; q < count && arc[i] + arc[q] < reach; q++) {
                double weight = weight((arc[i] + arc[q]) / reach, q);
                sumX += weight * (2 * stored[X][0] - stored[X][q]);
                sumZ += weight * (2 * stored[Z][0] - stored[Z][q]);
                sum += weight;
            }
            int end = count - 1;
            for (int q = end - 1; q >= 0 && 2 * arc[end] - arc[i] - arc[q] < reach; q--) {
                double weight = weight((2 * arc[end] - arc[i] - arc[q]) / reach, q);
                sumX += weight * (2 * stored[X][end] - stored[X][q]);
                sumZ += weight * (2 * stored[Z][end] - stored[Z][q]);
                sum += weight;
            }
            meanX = sum > 0 ? sumX / sum : stored[X][i];
            meanZ = sum > 0 ? sumZ / sum : stored[Z][i];
        }

        private double weight(double t, int q) {
            double bell = 1 - t * t;
            return bell * bell * bell * blocksAt(q);
        }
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
            for (int i = 0; i < count; i++) {
                double reach = Math.max(1.5, 0.5 * size[i]);
                before[i] = Math.min(Math.max(0, i - 1), ChannelNetwork.atOrBefore(along, along[i] - reach));
                after[i] = Math.max(Math.min(count - 1, i + 1), ChannelNetwork.atOrAfter(along, along[i] + reach));
            }
            offset = new SwingPlan(this).offsets();
        }

        @Override boolean moves(int i) { return offset[i] != 0 && !held.get(i); }
        @Override int from(int i) { return before[i]; }
        @Override int to(int i) { return after[i]; }
        @Override double fade(int i) { return CourseRules.SWING_FADE_WAVES * rules.network.meanderWavelengthWidths * size[i]; }

        @Override void place(int i, double share) {
            x[i] = baseX[i] + nx[i] * offset[i] * share;
            z[i] = baseZ[i] + nz[i] * offset[i] * share;
        }

        @Override Refusal verdict(int i) {
            double radius = CourseRules.MIN_RADIUS_WIDTHS * size[i];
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

        private final Swing line;
        private final double[] along;
        private final double[] wave = new double[count], strength = new double[count];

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
            double[] meander = new double[count], wander = new double[count], wiggle = new double[count];
            double[] fade = new double[count], brief = new double[count], centring = new double[count], wanted = new double[count];
            Refusal[] confined = new Refusal[count];
            double wanderMost = CourseRules.WANDER_NODES * rules.node, wiggleMost = rules.network.wiggle * rules.node;
            Room low = new Room(), cut = new Room();
            for (int i = 0; i < count; i++) {
                fade[i] = line.fade(i);
                brief[i] = rules.smoothing(size[i]);
                centring[i] = CourseRules.SWING_CENTRE_WAVES * rules.network.meanderWavelengthWidths * size[i];
                double onset = Planform.smooth(apart[i]
                    / Math.max(CourseRules.SWING_ONSET_WIDTHS * size[i], CourseRules.SWING_ONSET_NODES * rules.node));
                if (onset == 0) continue;
                meander[i] = Math.min(meanders(i) * onset, CourseRules.SWING_PER_BLOCK * apart[i]);
                wiggle[i] = wiggleMost * onset;
                wander[i] = wiggle[i] + Math.min(wanderMost, turnable(i)) * onset;
                wanted[i] = meander[i] + wander[i];
                Across across = new Across(i, i - 1, i + 1);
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
            // Meanders need low ground. What the bank rule leaves beyond them is for wiggle and wander, also in steep valleys.
            double[] middle = low.centre(meander, centring);
            low.take(middle, meander);
            cut.take(middle, null);
            for (int i = 0; i < count; i++) {
                cut.left[i] = Math.max(0, cut.left[i] - meander[i]);
                cut.right[i] = Math.max(0, cut.right[i] - meander[i]);
            }
            double[] shift = cut.centre(wander, centring);
            cut.take(shift, wander);
            for (int i = 0; i < count; i++) {
                wiggle[i] = Math.min(wiggle[i], wander[i]);
                wander[i] -= wiggle[i];
            }
            meander = faded(meander, fade);
            wander = faded(wander, fade);
            wiggle = faded(wiggle, brief);
            double[] offset = new double[count];
            double phase = FlowRouting.ditherHash(seed, 0), turn = CourseRules.WANDER_TURN_NODES * rules.node;
            double turns = 0;
            for (int i = 0; i < count; i++) {
                if (confined[i] != null && meander[i] + wander[i] + wiggle[i] < 0.5 * wanted[i]) {
                    census.swingConfined[confined[i].ordinal()] += blocksAt(i);
                }
                if (i > 0) {
                    double step = along[i] - along[i - 1];
                    phase += step / wave[i];
                    turns += step / (CourseRules.WIGGLE_TURN_WIDTHS * size[i]);
                }
                offset[i] = middle[i] + shift[i] + wander[i] * noise(WANDER, along[i] / turn)
                    + wiggle[i] * ((1 - CourseRules.WIGGLE_DETAIL_SHARE) * noise(WIGGLE, turns)
                        + CourseRules.WIGGLE_DETAIL_SHARE * noise(WIGGLE_DETAIL, turns / CourseRules.WIGGLE_DETAIL));
                if (!(meander[i] > 0)) continue;
                double omega = ChannelNetwork.sgInvert(ChannelNetwork.SG_AMP,
                    Math.min(meander[i] / wave[i], ChannelNetwork.SG_AMP[ChannelNetwork.SG_OMEGAS - 1]), true);
                offset[i] += meander[i] * ChannelNetwork.sgShape(omega, phase);
            }
            return offset;
        }

        /** Blocks to both sides of a line over which the river may move. */
        private final class Room {
            final double[] left = new double[count], right = new double[count];

            /**
             * A slowly changing line inside this room that has as much of the wanted blocks as possible on both sides, and stays
             * at 0 where 0 has enough. The average of places that are all inside the room of a station is inside it too.
             */
            double[] centre(double[] wanted, double[] reach) {
                double[] a = lowest(left, reach), b = lowest(right, reach), half = lowest(wanted, reach), middle = new double[count];
                for (int i = 0; i < count; i++) {
                    double most = Math.min(half[i], 0.5 * (a[i] + b[i]));
                    middle[i] = a[i] < most ? a[i] - most : b[i] < most ? most - b[i] : 0;
                }
                return averaged(middle, reach);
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
        private double meanders(int i) {
            var network = rules.network;
            double slope = ChannelNetwork.slopeOver(stored[WATER], arc, i, wave[i]);
            double gentle = Math.max(ChannelNetwork.clamp01((network.meanderMaxSlope - slope) / (0.25 * network.meanderMaxSlope)),
                CourseRules.STEEP_SHARE * ChannelNetwork.clamp01((CourseRules.STEEP_END_SLOPE - slope)
                    / (CourseRules.STEEP_END_SLOPE - network.meanderMaxSlope)));
            double wide = ChannelNetwork.clamp01((size[i] - 0.75 * network.meanderMinWidth) / (0.5 * network.meanderMinWidth));
            // What the line itself bends is no longer there for the meander.
            double budget = 1 / (ChannelNetwork.LINE_MIN_RADIUS_WIDTHS * size[i]) - Math.abs(line.bend(i));
            if (!(gentle * wide > 0 && budget > 0)) return 0;
            double radius = Math.max(ChannelNetwork.MEANDER_MIN_RADIUS_WIDTHS * size[i], 1 / budget) / wave[i];
            double turnable = ChannelNetwork.sgAt(ChannelNetwork.SG_AMP, ChannelNetwork.sgInvert(ChannelNetwork.SG_RADIUS, radius, false));
            if (radius > ChannelNetwork.SG_RADIUS[0]) turnable *= ChannelNetwork.SG_RADIUS[0] / radius;
            double share = Math.min(Math.min(strength[i], network.meanderAmplitudeWavelengths), turnable);
            return gentle * wide * Math.min(Math.min(share * wave[i], (network.floodplainWidthFactor - 1) * size[i]), turnable(i));
        }

        /** Largest offset that cannot fold the line on the inside of its own bend. */
        private double turnable(int i) {
            double bend = Math.abs(line.bend(i));
            return bend > 0 ? ChannelNetwork.MEANDER_FOLD_SHARE / bend : Double.POSITIVE_INFINITY;
        }
    }
}
