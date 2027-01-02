package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Grows the arms of a delta from the end of its river. An arm keeps its direction, bends away from coasts and other arms and towards
 * the open sea. At the end of its length it divides: the arm with more water turns less. An arm that comes to land or to another
 * arm takes back the division that it comes from, and its water stays in the river.
 */
final class DeltaArms {
    /** Blocks between two points of an arm. */
    static final double STEP = 4.0;
    /** Angle between two arms where a river divides, degrees (Coffey and Shaw 2017). */
    private static final double FORK_DEGREES = 72.0;
    /** The least width of our rivers, blocks. */
    static final double THINNEST = 3.0;
    /** Beyond this angle from the axis of the fan an arm is drawn back, degrees. */
    private static final double FAN_HALF_DEGREES = 55.0;
    /** Each division is this much shorter than the one before. */
    private static final double SHORTER = 0.78;
    /** The river divides near the old coast: after this many widths and this share of the reach. */
    private static final double TRUNK_WIDTHS = 1.2, TRUNK_REACH = 0.16;
    /** Share of the water that goes into the greater arm of a division. */
    private static final double LEAST_SHARE = 0.52, MOST_SHARE = 0.68;
    /** Width and depth follow the water as in our rivers, see {@link ChannelNetwork.Parameters}. */
    private static final double DEPTH_EXPONENT = 0.32;
    /** Land that stays between two arms and between an arm and the shore, blocks. */
    static final double LEAST_BETWEEN = 9, LEAST_SHORE = 5;
    /** The two arms of a fork still lie beside each other over so many widths. */
    static final double FORK_WIDTHS = 5;

    /** One arm between two divisions, or from the last one to the sea. */
    static final class Arm {
        final Arm parent;
        /** Share of the river's water, and what follows from it in blocks. */
        final double share, width, depth;
        final int generation;
        /** The way through the divisions, "0" for the river itself. */
        final String key;
        /** Blocks from the start of the river's first arm to the start of this one. */
        final double before;
        /** Where it points at its last point, and where its course without the wave does, radians. */
        private double heading, quiet;
        final List<Arm> children = new ArrayList<>();
        double[] x = new double[32], z = new double[32];
        /** The same points on the course that it would have taken without its own wave, until its bends are laid. */
        double[] quietX = x.clone(), quietZ = z.clone();
        int points;
        /** The point from which on it has grown by itself. Before that it is the river's line, or the end of the arm before. */
        int own;
        /** Blocks along the points, and along those up to {@link #own}. */
        double length, given;
        /** Whether it divides no more. */
        boolean last;

        private Arm(Arm parent, double share, double width, double depth, double heading, String key) {
            this.parent = parent;
            this.share = share;
            this.width = width;
            this.depth = depth;
            this.heading = heading;
            this.generation = parent == null ? 0 : parent.generation + 1;
            this.key = key;
            // An arm divides at its end, so the length of the parent stands.
            this.before = parent == null ? 0.0 : parent.before + parent.length;
        }

        /** Whether it still lies between the banks of the river so many blocks from its start, as the first arm does. No shore counts there. */
        boolean between(double along) { return generation == 0 && along < 2 * width + 24; }

        /** A point that the arm has been given. */
        private void begin(double px, double pz) {
            if (points > 0) length += Math.sqrt((px - x[own]) * (px - x[own]) + (pz - z[own]) * (pz - z[own]));
            add(px, pz, px, pz);
            own = points - 1;
            given = length;
        }

        private void add(double px, double pz, double qx, double qz) {
            if (points == x.length) {
                x = Arrays.copyOf(x, 2 * points);
                z = Arrays.copyOf(z, 2 * points);
                quietX = Arrays.copyOf(quietX, 2 * points);
                quietZ = Arrays.copyOf(quietZ, 2 * points);
            }
            x[points] = px;
            z[points] = pz;
            quietX[points] = qx;
            quietZ[points++] = qz;
        }

        /** Sets its quiet course from {@link #own} on, as many points as it has. */
        void course(double[] px, double[] pz) {
            System.arraycopy(px, 0, quietX, own, points - own);
            System.arraycopy(pz, 0, quietZ, own, points - own);
        }

        /** Takes over new points from {@link #own} on, as many as it has. The quiet course is no longer needed. */
        void follow(double[] px, double[] pz) {
            System.arraycopy(px, 0, x, own, points - own);
            System.arraycopy(pz, 0, z, own, points - own);
            quietX = quietZ = null;
            length = 0;
            for (int q = 1; q < points; q++) length += Math.sqrt((x[q] - x[q - 1]) * (x[q] - x[q - 1]) + (z[q] - z[q - 1]) * (z[q] - z[q - 1]));
        }
    }

    /**
     * Arms as they have grown.
     *
     * @param arms    the river's own end first, every arm after the one it comes from
     * @param mouths  number of arms that end in the sea
     * @param planned the same if no division had been taken back
     * @param seed    of their draws
     */
    record Grown(List<Arm> arms, int mouths, int planned, long seed) {}

    private final DeltaSea sea;
    private final double[] riverX, riverZ;
    private final double heading, width, depth, reach;
    private final int divisions;
    private final long seed;
    private double axis;

    /**
     * @param riverX  points of the river's own line from where the first arm begins to the old coast, one at least. The arm keeps to them
     * @param heading direction of the river there, radians
     * @param width   of the river, blocks
     * @param reach   blocks from the first arm's start to the ends of the arms
     */
    DeltaArms(DeltaSea sea, double[] riverX, double[] riverZ, double heading, double width, double depth, double reach, int divisions, long seed) {
        this.sea = sea;
        this.riverX = riverX;
        this.riverZ = riverZ;
        this.heading = heading;
        this.width = width;
        this.depth = depth;
        this.reach = reach;
        this.divisions = divisions;
        this.seed = seed;
    }

    Grown grow() {
        double ax = riverX[0] + 3 * width * StrictMath.cos(heading), az = riverZ[0] + 3 * width * StrictMath.sin(heading);
        boolean inside = sea.contains(ax, az);
        axis = StrictMath.atan2(StrictMath.sin(heading) + (inside ? 0.6 * sea.outZ(ax, az) : 0),
            StrictMath.cos(heading) + (inside ? 0.6 * sea.outX(ax, az) : 0));
        var undone = new HashSet<String>();
        while (true) {
            var arms = new ArrayList<Arm>();
            String failed = grow(undone, arms);
            if (failed == null) {
                int mouths = 0;
                for (var arm : arms) if (arm.children.isEmpty()) mouths++;
                return new Grown(arms, mouths, planned(1.0, 0), seed);
            }
            undone.add(failed);
        }
    }

    /** Mouths of a river that divides wherever its water allows it, at an even division. */
    private int planned(double share, int generation) {
        return divides(share, generation) ? 2 * planned(share / 2, generation + 1) : 1;
    }

    private boolean divides(double share, int generation) {
        return generation < divisions && width * Math.sqrt(share) * Math.sqrt(0.36) >= THINNEST;
    }

    private Arm arm(Arm parent, double part, double direction, String name) {
        double share = parent == null ? 1.0 : parent.share * part;
        return new Arm(parent, share, width * Math.sqrt(share), depth * StrictMath.pow(share, DEPTH_EXPONENT), direction,
            parent == null ? name : parent.key + name);
    }

    /** Null when every arm has come through, else the division to take back. */
    private String grow(Set<String> undone, List<Arm> arms) {
        double trunk = TRUNK_WIDTHS * width + TRUNK_REACH * reach;
        double first = (reach - TRUNK_REACH * reach) * (1 - SHORTER) / (1 - StrictMath.pow(SHORTER, divisions));
        var root = arm(null, 1.0, heading, "0");
        root.begin(riverX[0], riverZ[0]);
        for (int q = 1; q < riverX.length; q++) {
            double dx = riverX[q] - riverX[q - 1], dz = riverZ[q] - riverZ[q - 1], length = Math.sqrt(dx * dx + dz * dz);
            if (length == 0) continue;
            root.begin(riverX[q], riverZ[q]);
            root.heading = StrictMath.atan2(dz, dx);
        }
        root.quiet = root.heading;
        arms.add(root);
        var queue = new ArrayDeque<Arm>(List.of(root));
        while (!queue.isEmpty()) {
            var arm = queue.remove();
            // The draws of an arm do not depend on what became of the others.
            var draw = new Draws(seed(seed, arm.key));
            double longer = draw.between(0.82, 1.2), farther = draw.between(0.8, 1.1), wave = draw.between(9, 14) * arm.width + 40;
            double phase = draw.between(0, 2 * Math.PI), greater = draw.between(LEAST_SHARE, MOST_SHARE);
            int hand = draw.bits(1) != 0 ? 1 : -1;
            arm.last = !divides(arm.share, arm.generation) || undone.contains(arm.key);
            double planned = arm.generation == 0 ? trunk : first * StrictMath.pow(SHORTER, arm.generation - 1) * longer;
            if (arm.last) {
                // An arm that divides no more goes on as far as its water carries it.
                double way = 0.0;
                for (int g = Math.max(1, arm.generation); g <= divisions; g++) way += first * StrictMath.pow(SHORTER, g - 1);
                planned = Math.min(way * farther * (0.72 + 0.5 * Math.sqrt(arm.share)),
                    TRUNK_WIDTHS * width + reach * 1.08 - arm.before);
                planned = Math.max(3 * arm.width, planned);
            }
            if (!extend(arm, planned, wave, phase, arms)) return arm.parent == null ? arm.key : arm.parent.key;
            if (arm.last || arm.length < planned - STEP) {
                arm.last = true;
                continue;
            }
            double fork = StrictMath.toRadians(FORK_DEGREES);
            divide(arm, greater, hand * fork * (1 - greater), "1", arms, queue);
            divide(arm, 1 - greater, -hand * fork * greater, "2", arms, queue);
        }
        return null;
    }

    /** The draws of one arm. They follow from its seed alone, in every JVM: a linear congruential generator with 48 bits. */
    static final class Draws {
        private static final long FACTOR = 0x5deece66dL, MASK = (1L << 48) - 1;
        private long state;

        Draws(long seed) { state = (seed ^ FACTOR) & MASK; }

        int bits(int count) {
            state = state * FACTOR + 0xb & MASK;
            return (int) (state >>> 48 - count);
        }

        double between(double from, double to) {
            double part = (((long) bits(26) << 27) + bits(27)) * 0x1.0p-53;
            return from + (to - from) * part;
        }
    }

    /** The seed of one arm of a delta. */
    static long seed(long delta, String key) { return delta * 31 + key.hashCode() * 0x9e3779b97f4a7c15L; }

    private void divide(Arm from, double part, double turn, String name, List<Arm> arms, ArrayDeque<Arm> queue) {
        var child = arm(from, part, from.heading + turn, name);
        child.quiet = from.quiet + turn;
        child.begin(from.x[from.points - 1], from.z[from.points - 1]);
        from.children.add(child);
        arms.add(child);
        queue.add(child);
    }

    /** Leads an arm on. False when it has come to land or to another arm. */
    private boolean extend(Arm arm, double planned, double wave, double phase, List<Arm> arms) {
        double w = arm.width, a = arm.heading;
        double x = arm.x[arm.points - 1], z = arm.z[arm.points - 1];
        // What turns the arm turns its quiet course too, but for the wave.
        double quiet = arm.quiet, qx = x, qz = z;
        while (arm.length < planned && sea.contains(x, z)) {
            double swing = 0.34 * StrictMath.sin(arm.length / wave * 2 * Math.PI + phase);
            double own = a + swing * 0.5, vx = StrictMath.cos(own), vz = StrictMath.sin(own);
            boolean between = arm.between(arm.length);
            if (!between) {
                double near = 1.6 * StrictMath.exp(-sea.off(x, z) / (2.0 * w + 14));
                vx += near * sea.shoreX(x, z);
                vz += near * sea.shoreZ(x, z);
            }
            vx += 0.13 * sea.outX(x, z);
            vz += 0.13 * sea.outZ(x, z);
            // The river pushes outwards: no arm turns back to the coast that it came from.
            double pull = 1.4 * Math.max(0.0, Math.abs(turn(a - axis)) - StrictMath.toRadians(FAN_HALF_DEGREES));
            vx += pull * StrictMath.cos(axis);
            vz += pull * StrictMath.sin(axis);
            for (var other : arms) {
                if (other == arm || other == arm.parent) continue;
                boolean joint = other.parent == arm.parent && arm.length < FORK_WIDTHS * w;
                int k = 0;
                double best = Double.POSITIVE_INFINITY;
                for (int q = 0; q < other.points; q++) {
                    double dx = other.x[q] - x, dz = other.z[q] - z, d = dx * dx + dz * dz;
                    if (d < best) {
                        best = d;
                        k = q;
                    }
                }
                double d = Math.sqrt(best), gap = d - (w + other.width) / 2;
                if (!joint && gap < LEAST_BETWEEN && arm.length > FORK_WIDTHS * w) return false;
                double push = 1.1 * StrictMath.exp(-Math.max(gap, 0) / (1.2 * w + 16)) * (joint ? 0.35 : 1) / Math.max(d, 1);
                vx += push * (x - other.x[k]);
                vz += push * (z - other.z[k]);
            }
            double most = STEP / (3.2 * w + 6);
            double pulledX = vx - StrictMath.cos(own) + StrictMath.cos(quiet), pulledZ = vz - StrictMath.sin(own) + StrictMath.sin(quiet);
            quiet += Math.clamp(turn(StrictMath.atan2(pulledZ, pulledX) - quiet), -most, most);
            a += Math.clamp(turn(StrictMath.atan2(vz, vx) - a), -most, most);
            x += STEP * StrictMath.cos(a);
            z += STEP * StrictMath.sin(a);
            qx += STEP * StrictMath.cos(quiet);
            qz += STEP * StrictMath.sin(quiet);
            arm.length += STEP;
            arm.add(x, z, qx, qz);
            if (!sea.contains(x, z)) break;
            if (!between && sea.off(x, z) < w / 2 + LEAST_SHORE && arm.length > 3 * w) {
                if (arm.parent == null) break;
                return false;
            }
        }
        arm.heading = a;
        arm.quiet = quiet;
        return true;
    }

    /** An angle between -pi and pi. */
    static double turn(double angle) { return StrictMath.IEEEremainder(angle, 2 * Math.PI); }
}
