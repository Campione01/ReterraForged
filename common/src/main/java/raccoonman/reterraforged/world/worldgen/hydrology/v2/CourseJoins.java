package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CancellationException;

/**
 * Leads the tributaries of a network into the finished courses of their receivers. The network stage ends a tributary on a station
 * of the receiver. That station may move with the course, and the last part of the tributary becomes one bend that meets the
 * receiver a little downstream, at an acute angle. Bends are tried from the most natural one to the plainest. Each is judged on
 * the drawn lines: ground, banks, other rivers, one single contact with the receiver, levels, and the certificate of the network
 * stage. Where none passes, the join is refused, and the caller draws both rivers again with the join as it was.
 *
 * <p>Receivers come first. Moving courses settle competing mouths in geographic order. A worker can survey one
 * approach up to the point where its bend must see every earlier decision.
 */
final class CourseJoins extends CourseJoinState {
    /** What a bend breaks, in the order of the checks. {@code FALL} counts the stations of a receiver above a waterfall, to which one
     * is drawn only if no other passes. A bend that only leaves a thin strip of land beside the receiver is taken when no other one is
     * left. */
    enum Refusal { FALL, SECOND_CONTACT, WATER_LEVEL, FOREIGN_GROUND, HIGH_BANK, LOW_BANK, OTHER_RIVER, CERTIFICATE, THIN_STRIP }

    /** What the network stage guarantees for the approach of a tributary to its receiver. */
    interface Certificate {
        /**
         * Whether the river may run along these rows from vertex {@code from} to the end, with one layer of water shared by all
         * neighbouring columns. Lowers beds in {@code rows} where that is needed for it.
         */
        boolean holds(int river, double[][] rows, int from);
    }

    /** Points on a bend before its stations are laid out, and those at which it is measured. */
    private static final int MEASURED = 12;
    /** Stations of a tributary, at most, from which bends are tried. */
    private static final int STARTS = 24;

    private final CourseLine.Ground ground;
    private final Certificate certificate;
    private final int[] refused;
    private final SolveControl control;
    private Contacts contacts;
    String rounding = "";

    /**
     * @param drawn   the courses of all rivers, an entry is null where the stored line stays
     * @param refused counts the bends that are tried and refused, by reason
     * @param control asked before every bend, so that a solve can be cancelled between any two
     */
    CourseJoins(List<RiverCourses.River> rivers, CourseLine.Drawn[] drawn, CourseRules rules, CourseLine.Ground ground,
                Certificate certificate, int[] refused, SolveControl control) {
        this(rivers, drawn, rules, ground, certificate, refused, control, rules.valley != null);
    }

    CourseJoins(List<RiverCourses.River> rivers, CourseLine.Drawn[] drawn, CourseRules rules, CourseLine.Ground ground,
                Certificate certificate, int[] refused, SolveControl control, boolean byPlace) {
        super(rivers, drawn, rules, byPlace);
        this.ground = ground;
        this.certificate = certificate;
        this.refused = refused;
        this.control = control;
    }

    /** Draws all bends and returns the rivers whose join is refused. The result of a river is final only if none is. */
    BitSet lead() { return lead(null, 0); }

    BitSet lead(RowParallel workers, long room) {
        var result = new BitSet();
        var batch = workers != null && workers.threads() > 1 && rules.valley != null && prior != null && rivers.size() > 1
            ? new CourseTrials(workers, room, rivers.size(), result) : null;
        for (int k : receiversFirst()) {
            var river = rivers.get(k);
            int receiver = river.receiver();
            if (receiver < 0) continue;
            if (batch != null) batch.await(receiver, prior[k]);
            if (result.get(receiver)) {
                blocked(k);
                continue;
            }
            if (settled(k, receiver, result, batch)) continue;
            joins[k] = index[receiver][river.join()];
            if (river.tail() < 0) alone[k] = mouthLimit(k);
            else if (batch != null && !river.open()) {
                Tail tail;
                try {
                    // The rain survey belongs to the coordinator.
                    tail = new Tail(k, false);
                } catch (RuntimeException | Error failure) {
                    batch.publish();
                    throw failure;
                }
                batch.add(tail);
            } else {
                if (batch != null) batch.publish();
                if (!lead(k)) result.set(k);
            }
        }
        if (batch != null) batch.publish();
        for (var counts : failed) for (int i = 0; i < counts.length; i++) refused[i] += counts[i];
        return result;
    }

    private boolean lead(int k) {
        var tail = new Tail(k, false);
        if (rules.valley != null) {
            Tail early = rivers.get(k).open() && rules.join(tail.width) < CourseApproach.MAX_BLOCKS ? new Tail(k, true) : null;
            tail.surveyBanks();
            if (early != null) early.surveyBanks();
            for (int pass = 0; pass < 2; pass++) {
                tail.plain = pass == 1;
                if (early != null) early.plain = tail.plain;
                if (tail.lead(false) || early != null && early.lead(false)) return true;
                if ((rivers.get(k).open() || tail.aboveFall(tail.pin)) && tail.lead(true) || early != null && early.lead(true)) return true;
            }
            return false;
        }
        if (tail.lead()) return true;
        if (!rivers.get(k).open()) return false;
        var early = new Tail(k, true);
        // It has no old end to keep, so its last way in may be above a waterfall.
        return early.lead() || tail.leadAboveFall() || early.leadAboveFall();
    }

    /** Bends that were tried and refused for a river, by {@link Refusal}. */
    int[] refused(int river) { return failed[river]; }


    /** Rows as in {@link ChannelNetwork#profile}. */
    double[][] rows(int river) { return rows[river]; }

    /** Vertex of every stored vertex. One inside a bend has the nearest vertex downstream. */
    int[] index(int river) { return index[river]; }

    /** Vertex of the receiver at which the river ends, or -1. */
    int join(int river) { return joins[river]; }

    /** First vertex of the certified bend into the receiver, or -1 where the end of the stored line stays. */
    int bend(int river) { return bends[river]; }

    /** Rounding changes coordinates in place. Refit the bounds before checking a final approach. */
    void refresh(int river) {
        replace(river, rows[river]);
        open[river] = rows[river][0].length;
        alone[river] = mouthLimit(river);
    }

    private double mouthLimit(int k) {
        var river = rivers.get(k);
        int mouth = index[k][river.mouth()];
        if (river.receiver() < 0) return arc[k][mouth];
        if (river.tail() < 0) return arc[k][mouth] - rules.mouth(rows[river.receiver()][CourseLine.WIDTH][joins[k]]);
        return arc[k][Math.min(mouth, contacts.accepted[k])];
    }

    double[] distances(int river) { return arc[river]; }

    int lastPin(int river) {
        int station = 0;
        for (int k = contacts.head[river]; k >= 0; k = contacts.next[k]) station = Math.max(station, joins[k]);
        return station;
    }

    Refusal turn(int k, int from, double[][] trial) {
        return turn(k, from, trial, joins[k]);
    }

    /** A move on the same level may not cross another tributary or the receiver's own mouth. */
    int lastStation(int k) {
        int parent = rivers.get(k).receiver(), pin = joins[k];
        int origin = index[parent][rivers.get(k).join()];
        double width = rows[parent][CourseLine.WIDTH][origin];
        double limit = Math.min(alone[parent] - width * 0.5, arc[parent][origin] + CourseRules.JOIN_DOWNSTREAM_WIDTHS * width);
        int last = ChannelNetwork.atOrBefore(arc[parent], limit);
        for (int child = contacts.head[parent]; child >= 0; child = contacts.next[child]) {
            if (child != k && joins[child] >= pin) last = Math.min(last, joins[child] - 1);
        }
        int to = pin;
        double[] water = rows[parent][CourseLine.WATER];
        while (to < last && sameLevel(water[pin], water[to + 1])) to++;
        return to;
    }

    private boolean sameLevel(double start, double end) {
        return end <= start && start - end <= CourseRules.JOIN_LEVEL_BLOCKS && ground.waterTopY((float) start) == ground.waterTopY((float) end);
    }

    Refusal turn(int k, int from, double[][] trial, int pin) {
        for (int child = contacts.head[k]; child >= 0; child = contacts.next[child]) {
            if (firstWet(child, contacts.first[child], receiver(child, trial)) != contacts.accepted[child]) {
                return Refusal.OTHER_RIVER;
            }
        }
        var tail = new Tail(k, from, pin);
        boolean fixed = pin == joins[k];
        if (!fixed && tail.aboveFall(pin)) return Refusal.FALL;
        if (!fixed && tail.leavesStrip(trial)) return Refusal.THIN_STRIP;
        tail.surveyBanks();
        Refusal refusal = tail.verdict(trial, new Bend(from, pin, null, 0), fixed);
        if (refusal != null) return refusal;
        int start = Math.min(from, contacts.first[k]);
        double level = fixed ? contacts.level[k] : tail.trunk.line[CourseLine.WATER][pin];
        if (!pinsStay(k, trial) || !attached(k, trial, pin, level)) return Refusal.WATER_LEVEL;
        for (int child = contacts.head[k]; child >= 0; child = contacts.next[child]) {
            if (joins[child] >= from && trial[CourseLine.BED][joins[child]] != rows[k][CourseLine.BED][joins[child]]) {
                return Refusal.WATER_LEVEL;
            }
        }
        for (int r = CourseLine.X; r <= CourseLine.BED; r++) {
            System.arraycopy(trial[r], from, rows[k][r], from, tail.end - from + 1);
        }
        joins[k] = pin;
        contacts.level[k] = level;
        contacts.first[k] = start;
        contacts.accepted[k] = firstWet(k, start, tail.trunk);
        refresh(k);
        bends[k] = bends[k] < 0 ? from : Math.min(from, bends[k]);
        return null;
    }

    /** Keep the original network's vertex numbering at the boundary of the two drawings. */
    void originalIndices(int river, int[] original, int certified) {
        if (bends[river] < 0 && certified >= 0) bends[river] = index[river][certified];
        index[river] = CourseBasis.compose(original, index[river]);
    }

    private int intervals(double[][] line, int i) {
        double w = Math.min(line[CourseLine.WIDTH][i - 1], line[CourseLine.WIDTH][i]);
        double distance = length(line[0][i] - line[0][i - 1], line[1][i] - line[1][i - 1]);
        return Math.max(1, (int) Math.ceil(distance / CourseRules.stationStep(w)));
    }

    private int intervals(int k, int i, int first) {
        if (i > first) return intervals(rows[k], i);
        if (bends[k] >= 0 && i > bends[k]) return 1;
        return CourseCleft.coarse(rows[k], i, rules.node) ? intervals(rows[k], i) : 1;
    }

    long spacingBytes(int k, int first) {
        long n = rows[k][0].length, count = 1;
        for (int i = 1; i < n; i++) count += intervals(k, i, first);
        if (count == n) return 0;
        return 2 * AdaptiveLeaves.arrayBytes(4 * n) + 8 * AdaptiveLeaves.arrayBytes(8 * count);
    }

    /** A kept approach has its original, often node-spaced links. Keep every knot, including other joins. */
    void space(int k, int first) {
        double[][] line = rows[k];
        int n = line[0].length;
        int[] at = new int[n];
        for (int i = 1; i < n; i++) {
            at[i] = at[i - 1] + intervals(k, i, first);
        }
        double[][] fine = new double[line.length][at[n - 1] + 1];
        for (int r = 0; r < line.length; r++) {
            fine[r][0] = line[r][0];
            for (int i = 1; i < n; i++) {
                for (int q = at[i - 1] + 1; q < at[i]; q++) {
                    double share = (double) (q - at[i - 1]) / (at[i] - at[i - 1]);
                    fine[r][q] = EpochPlanformCorridor.lerp(line[r][i - 1], line[r][i], share);
                }
                fine[r][at[i]] = line[r][i];
            }
        }
        index[k] = index[k].clone();
        for (int i = 0; i < index[k].length; i++) index[k][i] = at[index[k][i]];
        if (bends[k] >= 0) bends[k] = at[bends[k]];
        for (int i = 0; i < joins.length; i++) if (rivers.get(i).receiver() == k) joins[i] = at[joins[i]];
        replace(k, fine);
    }

    /** The accepted contacts before rounding. A receiver may itself have a tail to grade. */
    private static final class Contacts {
        final int[] first, wet, head, next;
        final int[] accepted;
        final double[] level;

        Contacts(int n) {
            first = new int[n];
            wet = new int[n];
            accepted = new int[n];
            head = new int[n];
            next = new int[n];
            level = new double[n];
            Arrays.fill(head, -1);
        }
    }

    void remember(List<RiverCourses.River> lines, CourseNeighbours bands) {
        contacts = new Contacts(lines.size());
        for (int k = 0; k < lines.size(); k++) {
            var river = lines.get(k);
            int parent = river.receiver();
            if (parent < 0) continue;
            int pin = joins[k];
            int from = river.tail() >= 0 ? river.tail() : bends[k];
            if (from < 0) from = ChannelNetwork.atOrBefore(arc[k], arc[k][river.mouth()] - rules.mouth(rows[parent][CourseLine.WIDTH][pin]));
            contacts.first[k] = from;
            contacts.level[k] = rows[parent][CourseLine.WATER][pin];
            contacts.next[k] = contacts.head[parent];
            contacts.head[parent] = k;
            contacts.accepted[k] = contacts.wet[k] = firstWet(k, from, receiver(k, rows[parent]));
            if (river.tail() >= 0) bands.expose(k, contacts.wet[k]);
        }
    }

    private Receiver receiver(int k, double[][] line) {
        int pin = joins[k];
        return new Receiver(rivers.get(k).receiver(), pin, CourseApproach.MAX_BLOCKS + 2 * line[CourseLine.WIDTH][pin], line);
    }

    /**
     * Marks the banks that have to stay when all others still move, so that a tributary goes on to meet its receiver where it does now:
     * its own two, of the receiver the one that faces it, and both around the place where they touch.
     *
     * @param reach blocks by which the two rivers may still close in on one another
     * @param arm   stations of the tributary
     * @param left  stations of the receiver by their left bank, looking downstream
     * @param right the same by their right bank
     */
    void hold(int k, double reach, BitSet arm, BitSet left, BitSet right) {
        double[][] line = rows[k];
        var trunk = receiver(k, rows[rivers.get(k).receiver()]);
        int wet = Math.min(contacts.accepted[k], line[0].length - 1);
        arm.set(wet, line[0].length);
        for (int i = trunk.first < trunk.last ? wet : -1; i >= 0; i--) {
            double x = line[0][i], z = line[1][i];
            trunk.locate(x, z);
            boolean touch = i + 1 >= wet;
            if (!touch && trunk.distance - trunk.half - rules.halfWidth(line[CourseLine.WIDTH][i]) > reach) return;
            arm.set(i);
            int q = trunk.before;
            double width = trunk.line[CourseLine.WIDTH][q];
            int from = ChannelNetwork.atOrBefore(trunk.along, trunk.along[q] - width);
            int to = ChannelNetwork.atOrAfter(trunk.along, trunk.along[q + 1] + width);
            double across = (trunk.line[0][q + 1] - trunk.line[0][q]) * (z - trunk.line[1][q])
                - (trunk.line[1][q + 1] - trunk.line[1][q]) * (x - trunk.line[0][q]);
            if (touch || across <= 0) left.set(from, to + 1);
            if (touch || across >= 0) right.set(from, to + 1);
        }
    }

    /** Whether a tributary with these rows touches a receiver with those for the first time where the two finished ones do. */
    private boolean meets(int k, double[][] arm, double[][] trunk) {
        int last = arm[0].length - 1, pin = joins[k];
        return firstWet(arm, contacts.first[k], receiver(k, trunk)) == contacts.accepted[k]
            && arm[0][last] == trunk[0][pin] && arm[1][last] == trunk[1][pin];
    }

    /**
     * Takes back what moves two rivers whose join would not stay where it is. {@link #hold} leaves nothing to find here.
     *
     * @param moved new rows by river, null where a river keeps its own
     * @return how many rivers keep their own rows for this reason
     */
    int agree(double[][][] moved) {
        int withdrawn = 0;
        for (boolean again = true; again; ) {
            again = false;
            for (int k = 0; k < moved.length; k++) {
                int parent = rivers.get(k).receiver();
                if (parent < 0 || moved[k] == null && moved[parent] == null) continue;
                if (meets(k, moved[k] == null ? rows[k] : moved[k], moved[parent] == null ? rows[parent] : moved[parent])) continue;
                again = true;
                if (moved[k] != null) withdrawn++;
                if (moved[parent] != null) withdrawn++;
                moved[k] = moved[parent] = null;
            }
        }
        return withdrawn;
    }

    private int firstWet(int k, int from, Receiver trunk) { return firstWet(rows[k], from, trunk); }

    private int firstWet(double[][] arm, int from, Receiver trunk) {
        for (int i = from; i < arm[0].length; i++) {
            trunk.locate(arm[0][i], arm[1][i]);
            if (trunk.distance < trunk.half + rules.halfWidth(arm[CourseLine.WIDTH][i])) return i;
        }
        return arm[0].length;
    }

    private boolean pinsStay(int k, double[][] trial) {
        for (int arm = contacts.head[k]; arm >= 0; arm = contacts.next[arm]) {
            if (trial[CourseLine.WATER][joins[arm]] != contacts.level[arm]) return false;
        }
        return true;
    }

    /** The tributaries have not moved yet. Return the segment which would flood a formerly dry
     * station of one of them, or pull its first shared station out of the water. */
    int conflict(int parent, double[][] trial, BitSet moved) {
        if (contacts == null) return -1;
        for (int k = contacts.head[parent]; k >= 0; k = contacts.next[k]) {
            var trunk = receiver(k, trial);
            int wet = firstWet(k, contacts.first[k], trunk);
            if (wet != contacts.wet[k]) {
                int at = Math.min(wet, contacts.wet[k]);
                trunk.locate(rows[k][0][at], rows[k][1][at]);
                if (moved.get(trunk.before) || moved.get(trunk.before + 1)) return trunk.before;
                var old = receiver(k, rows[parent]);
                old.locate(rows[k][0][at], rows[k][1][at]);
                return old.before;
            }
        }
        return -1;
    }

    /** Check the completed pair, including short or entirely fixed tributaries. */
    void checkContacts() {
        for (int k = 0; k < rows.length; k++) {
            int parent = rivers.get(k).receiver();
            if (parent < 0) continue;
            int wet = firstWet(k, contacts.first[k], receiver(k, rows[parent]));
            if (!attached(k, rows[k]) || wet >= rows[k][0].length || wet != contacts.accepted[k]) {
                throw new IllegalStateException("Lost contact of river " + k + " with " + parent);
            }
        }
    }

    private boolean attached(int k, double[][] trial) {
        return contacts == null || attached(k, trial, joins[k], contacts.level[k]);
    }

    private boolean attached(int k, double[][] trial, int pin, double level) {
        int parent = rivers.get(k).receiver();
        if (parent < 0) return true;
        int last = trial[0].length - 1;
        var line = rows[parent];
        return trial[0][last] == line[0][pin] && trial[1][last] == line[1][pin]
            && (float) trial[CourseLine.WATER][last] == (float) level
            && line[CourseLine.WATER][pin] == level;
    }

    boolean contact(int k, int from, double[][] trial, boolean displaced) {
        if (displaced || contacts == null) return contact(k, from, trial);
        int parent = rivers.get(k).receiver();
        contacts.accepted[k] = firstWet(k, from, receiver(k, rows[parent]));
        return contacts.accepted[k] == contacts.wet[k] && attached(k, trial);
    }

    /** A rounded, previously refused tail still lands at its original pin. Find the start of shared water
     * on the finished receiver and certify the new spine before accepting any of its heights. */
    boolean contact(int k, int from, double[][] trial) {
        int receiver = rivers.get(k).receiver(), pin = joins[k], last = trial[0].length - 1;
        if (trial[0][last] != rows[receiver][0][pin] || trial[1][last] != rows[receiver][1][pin]) return false;
        var trunk = receiver(k, rows[receiver]);
        int original = contacts == null ? firstWet(k, from, trunk) : contacts.wet[k];
        int touch = -1;
        double[] levels = new double[last + 1];
        double before = Double.POSITIVE_INFINITY;
        for (int i = from; i <= last; i++) {
            trunk.locate(trial[0][i], trial[1][i]);
            if (touch >= 0 && trunk.distance > before + CourseRules.JOIN_TOLERANCE_BLOCKS) return false;
            if (touch < 0 && trunk.distance < trunk.half + rules.halfWidth(trial[CourseLine.WIDTH][i])) touch = i;
            levels[i] = trunk.water;
            before = trunk.distance;
        }
        if (touch < 0) return false;
        // A kept tributary can already fall into its receiver. Regrading that drop all the way
        // upstream would move its water through a wall even as the lateral change tends to zero.
        double outlet = trunk.line[CourseLine.WATER][pin];
        boolean sameFall = touch >= original
            && trial[CourseLine.WATER][touch] >= levels[touch] && trial[CourseLine.WATER][last] == outlet;
        if (touch < original && touch == from && trial[CourseLine.WATER][from] != levels[touch]) return false;
        if (!sameFall && !Tail.grade(trial, from, touch, levels, outlet)) return false;
        if (!certificate.holds(k, trial, from)) return false;
        if (contacts != null) {
            if (!pinsStay(k, trial) || !attached(k, trial)) return false;
            contacts.accepted[k] = touch;
        }
        return true;
    }

    /** The course of a receiver near a join. */
    private final class Receiver extends CourseChords {
        final double[] along;
        double half, water;

        Receiver(int river, int centre, double blocks) {
            this(river, centre, blocks, rows[river]);
        }

        Receiver(int river, int centre, double blocks, double[][] profile) {
            super(profile, arc[river].length, centre, blocks);
            along = arc[river];
        }

        void locate(double px, double pz) {
            nearest(px, pz);
            if (first >= last) return;
            double[] width = line[CourseLine.WIDTH];
            half = EpochPlanformCorridor.lerp(rules.halfWidth(width[before]), rules.halfWidth(width[before + 1]), fraction);
            water = EpochPlanformCorridor.lerp(line[CourseLine.WATER][before], line[CourseLine.WATER][before + 1], fraction);
        }
    }

    /**
     * A bend from a station of the tributary to the bank of its receiver, and from there straight on to a station on its axis.
     *
     * @param curve x and z of the two inner points and of the end of a cubic curve
     * @param cost  how far it is from what a river would do
     */
    private record Bend(int from, int to, double[] curve, double cost) {}

    private static double length(double dx, double dz) {
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** The last part of one tributary. */
    private final class Tail implements CourseTrials.Trial {
        final int river, receiver, first, end, pin;
        final double[][] line;
        final double[] along;
        final Receiver trunk;
        final double width, rain;
        /** Between which places on its receiver the river may end, in blocks along it. */
        final double lowest, uppermost;
        /** Vertex of the receiver beside the beginning of a strip that is longer than the tail, else {@code pin}. */
        final int highest;
        /** What the banks of both rivers already need near the join, in blocks. A cut may always be as deep as elsewhere on a river. */
        double cut, fill = CourseRules.FREE_BANK_BLOCKS;
        boolean plain;
        private CourseArms arms;
        private CourseChords storedTail;
        private List<Bend> candidates;
        private int next;
        private double[][] proposal;

        /** The final fit tests one station. Only the accepted trial moves a contact. */
        Tail(int river, int from, int station) {
            this.river = river;
            receiver = rivers.get(river).receiver();
            line = rows[river];
            along = arc[river];
            end = line[0].length - 1;
            first = from;
            highest = pin = station;
            width = rows[receiver][CourseLine.WIDTH][pin];
            lowest = uppermost = arc[receiver][pin];
            rain = 1;
            trunk = new Receiver(receiver, pin, CourseApproach.MAX_BLOCKS + 2 * width, rows[receiver]);
        }

        /** @param early for an open river: from farther up than its tail */
        Tail(int river, boolean early) {
            this.river = river;
            receiver = rivers.get(river).receiver();
            line = rows[river];
            along = arc[river];
            end = line[0].length - 1;
            pin = joins[river];
            width = rows[receiver][CourseLine.WIDTH][pin];
            rain = rules.valley == null ? 1 : rules.valley.rain().at((int) Math.round(rows[receiver][CourseLine.X][pin]),
                (int) Math.round(rows[receiver][CourseLine.Z][pin]));
            // Where a strip is longer than the tail, the tail begins with it, and so does the part of the receiver to meet.
            var whole = new Receiver(receiver, pin, Double.POSITIVE_INFINITY);
            int held = rivers.get(river).held().previousSetBit(rivers.get(river).mouth() - 1), top = held < 0 ? 0 : index[river][held];
            int from = open[river], beside = pin;
            for (; from > top && narrow(gap(whole, line, from), line, from); from--) beside = Math.min(beside, whole.before);
            double way = along[end] - CourseRules.OPEN_JOINS * rules.join(width);
            if (early) from = Math.min(from, Math.max(top, ChannelNetwork.atOrBefore(along, way)));
            if (rules.valley != null) {
                double span = early ? CourseApproach.MAX_BLOCKS : rules.join(width);
                from = Math.max(top, ChannelNetwork.atOrAfter(along, along[end] - span));
            }
            first = from;
            highest = beside;
            boolean open = rivers.get(river).open();
            // Above a waterfall it may end as far from the forbidden reach as from its old station elsewhere.
            double[] course = arc[receiver];
            int above = pin, below = pin;
            while (above > 0 && aboveFall(above)) above--;
            while (below < course.length - 1 && aboveFall(below)) below++;
            uppermost = course[above] - width * (open ? CourseRules.OPEN_UPSTREAM_WIDTHS : CourseRules.JOIN_UPSTREAM_WIDTHS);
            lowest = course[below] + width * (open ? CourseRules.OPEN_DOWNSTREAM_WIDTHS : CourseRules.JOIN_DOWNSTREAM_WIDTHS);
            double far = Math.max(lowest - course[pin], course[pin] - uppermost);
            for (int i = first; i <= end; i++) {
                far = Math.max(far, length(line[CourseLine.X][i] - rows[receiver][CourseLine.X][pin],
                    line[CourseLine.Z][i] - rows[receiver][CourseLine.Z][pin]));
            }
            trunk = new Receiver(receiver, pin, far + 2 * width);
        }

        @Override public int river() { return river; }

        @Override public long bytes() {
            int down = ChannelNetwork.atOrBefore(trunk.along, Math.max(trunk.along[pin], lowest));
            int up = Math.min(highest, ChannelNetwork.atOrAfter(trunk.along, uppermost));
            // One natural bend per pair, its handles and sort scratch. The new portion is at most MAX_BLOCKS long.
            long size = end + 2L + (long) Math.ceil(CourseApproach.MAX_BLOCKS / CourseRules.MIN_STATION_BLOCKS);
            return 8192L + CourseChords.SCRATCH / 2 + 12 * AdaptiveLeaves.arrayBytes(8 * size)
                + 144L * STARTS * (down - up + 1);
        }

        @Override public void prepare(boolean onLane) {
            surveyBanks();
            if (first >= end) return;
            candidates = bends(false);
            seek(onLane);
        }

        private void seek(boolean onLane) {
            proposal = null;
            while (next < candidates.size()) {
                // A lane finishes its survey before the coordinator can acknowledge a pause.
                if (!onLane) control.check();
                else if (control instanceof LiveSolveControl && control.cancelled()) throw new CancellationException("Join survey cancelled");
                Bend bend = candidates.get(next++);
                double[][] trial = CourseBend.lay(line, along, trunk.line, bend.from, bend.to, bend.curve, rules.valley != null);
                if (trial == null) continue;
                Refusal why = leavesStrip(trial) ? Refusal.THIN_STRIP : local(trial, bend, false);
                if (why == null) {
                    proposal = trial;
                    return;
                }
                refuse(why);
            }
        }

        @Override public boolean accept() {
            if (first >= end) return false;
            while (proposal != null) {
                Bend bend = candidates.get(next - 1);
                Refusal why = certify(proposal, bend);
                if (why == null) {
                    finish(proposal, bend);
                    return true;
                }
                refuse(why);
                seek(false);
            }
            candidates = null;
            if (aboveFall(pin) && lead(true)) return true;
            plain = true;
            return lead(false) || aboveFall(pin) && lead(true);
        }

        /** Where the whole reach is one cascade, a bend to any place of it is still better than the old end in the same one. */
        boolean lead() {
            surveyBanks();
            return lead(false) || aboveFall(pin) && lead(true);
        }

        /** After {@link #lead()} has failed: to the places above a waterfall if it has not tried them yet. */
        boolean leadAboveFall() { return !aboveFall(pin) && lead(true); }

        private boolean lead(boolean atFalls) {
            if (rules.valley != null && first >= end) return false;
            Bend spare = null;
            double[][] spareRows = null;
            for (Bend bend : bends(atFalls)) {
                control.check();
                double[][] drawn = CourseBend.lay(line, along, trunk.line, bend.from, bend.to, bend.curve, rules.valley != null);
                if (drawn == null) continue;
                boolean strip = leavesStrip(drawn);
                if (strip && rules.valley != null) {
                    refuse(Refusal.THIN_STRIP);
                    continue;
                }
                Refusal refusal = strip && spare != null ? Refusal.THIN_STRIP : verdict(drawn, bend);
                if (refusal == null && !strip) {
                    finish(drawn, bend);
                    return true;
                }
                if (refusal == null) {
                    spare = bend;
                    spareRows = drawn;
                    refusal = Refusal.THIN_STRIP;
                }
                refuse(refusal);
            }
            if (spare != null) finish(spareRows, spare);
            return spare != null;
        }

        /** Whether the ground between the two rivers is too narrow for too long before they meet. */
        private boolean leavesStrip(double[][] drawn) {
            double[] way = ChannelNetwork.arc(drawn);
            int last = way.length - 1, touch = last;
            while (touch > 0 && gap(drawn, touch - 1) < 0) touch--;
            double most = CourseRules.STRIP_WIDTHS * drawn[CourseLine.WIDTH][touch];
            for (int i = touch - 1; i >= 0 && narrow(gap(drawn, i), drawn, i); i--) if (way[touch] - way[i] > most) return true;
            return false;
        }

        private boolean narrow(double gap, double[][] at, int i) {
            return gap < Math.max(CourseRules.STRIP_BLOCKS, at[CourseLine.WIDTH][i]);
        }

        private double gap(double[][] at, int i) { return gap(trunk, at, i); }

        /** Blocks of ground between the receiver and the water of the tributary at a station, negative where they overlap. */
        private double gap(Receiver trunk, double[][] at, int i) {
            trunk.locate(at[CourseLine.X][i], at[CourseLine.Z][i]);
            return trunk.distance - trunk.half - rules.halfWidth(at[CourseLine.WIDTH][i]);
        }

        private void surveyBanks() {
            trunk.index();
            for (int i = first; i <= end; i++) surveyBanks(line, i, true);
            for (int i = trunk.first; i <= trunk.last; i++) {
                if (Math.abs(trunk.along[i] - trunk.along[pin]) <= width) surveyBanks(trunk.line, i, false);
            }
        }

        private void surveyBanks(double[][] at, int i, boolean outside) {
            double top = at[CourseLine.WATER][i] + rules.network.freeboard, bank = bank(at, i);
            double[] normal = normal(at, i);
            for (int side = -1; side <= 1; side += 2) {
                double px = at[CourseLine.X][i] + side * bank * normal[0], pz = at[CourseLine.Z][i] + side * bank * normal[1];
                if (outside && inReceiver(px, pz)) continue;
                double above = ground.height(px, pz) - top;
                cut = Math.max(cut, above + CourseRules.BANK_SLACK_BLOCKS);
                fill = Math.max(fill, CourseRules.BANK_SLACK_BLOCKS - above);
            }
        }

        private double bank(double[][] at, int i) {
            return rules.halfWidth(at[CourseLine.WIDTH][i]) + CourseRules.BANK_BLOCKS;
        }

        private double[] normal(double[][] at, int i) {
            int a = Math.max(0, i - 1), b = Math.min(at[0].length - 1, i + 1);
            double dx = at[CourseLine.X][b] - at[CourseLine.X][a], dz = at[CourseLine.Z][b] - at[CourseLine.Z][a], length = length(dx, dz);
            return length > 0 ? new double[] {-dz / length, dx / length} : new double[2];
        }

        private boolean inReceiver(double px, double pz) {
            trunk.locate(px, pz);
            return trunk.distance < trunk.half + CourseRules.BANK_BLOCKS;
        }

        /** Every bend worth a trial, the most natural one first: to the stations above a waterfall, or to all others. */
        private List<Bend> bends(boolean atFalls) {
            int most = first;
            // A bend leaves the tributary before it comes near the receiver.
            for (int i = first + 1; i < end; i++) {
                if (gap(line, i) < CourseRules.GAP_BLOCKS) break;
                most = i;
            }
            double last = Math.max(trunk.along[pin], Math.min(lowest, alone[receiver] - 0.5 * width));
            int down = ChannelNetwork.atOrBefore(trunk.along, last);
            int up = Math.min(highest, ChannelNetwork.atOrAfter(trunk.along, uppermost));
            var result = new ArrayList<Bend>();
            int step = Math.ceilDiv(most - first + 1, STARTS);
            boolean competing = prior != null && prior[river] >= 0;
            for (int from = most; from >= first; from -= step) {
                for (int to = Math.max(1, up); to <= down; to++) if (aboveFall(to) == atFalls) add(result, from, to);
                // A sparse, held trunk can have just one interior station. Its upstream end has a one-sided tangent.
                if (competing && up == 0 && aboveFall(0) == atFalls && separated(0)) add(result, from, 0);
            }
            for (int to = Math.max(1, up); to <= down && !atFalls; to++) if (aboveFall(to)) refuse(Refusal.FALL);
            Comparator<Bend> cost = Comparator.comparingDouble(Bend::cost);
            result.sort(competing ? Comparator.comparing((Bend b) -> !separated(b.to)).thenComparing(cost) : cost);
            return result;
        }

        private boolean separated(int to) {
            for (int other = prior[river]; other >= 0; other = prior[other]) {
                int contact = joins[other];
                if (contact < 0) continue;
                double need = rules.halfWidth(line[CourseLine.WIDTH][end])
                    + rules.halfWidth(rows[other][CourseLine.WIDTH][rows[other][0].length - 1])
                    + CourseRules.gap(trunk.line[CourseLine.WATER][to] - trunk.line[CourseLine.WATER][contact]);
                if (length(trunk.line[0][to] - trunk.line[0][contact], trunk.line[1][to] - trunk.line[1][contact]) < need) return false;
            }
            return true;
        }

        /** Whether the receiver falls too far from where a bend to this station meets it to where its lower water is out of reach. */
        private boolean aboveFall(int to) {
            double[] water = rows[receiver][CourseLine.WATER], way = arc[receiver];
            double before = ChannelNetwork.valueAt(water, way, way[to] - rules.halfWidth(rows[receiver][CourseLine.WIDTH][to]));
            return before - ChannelNetwork.valueAt(water, way, way[to] + rules.sideReach) > CourseRules.JOIN_FALL_BLOCKS;
        }

        private void refuse(Refusal refusal) {
            failed[river][refusal.ordinal()]++;
        }

        private void add(List<Bend> result, int from, int to) {
            double x = line[CourseLine.X][from], z = line[CourseLine.Z][from];
            double wayX = trunk.line[CourseLine.X][to] - x, wayZ = trunk.line[CourseLine.Z][to] - z, way = length(wayX, wayZ);
            if (!(way > 0)) return;
            int a = Math.max(0, from - 1), b = from + 1;
            double startX = line[CourseLine.X][b] - line[CourseLine.X][a], startZ = line[CourseLine.Z][b] - line[CourseLine.Z][a];
            double start = length(startX, startZ);
            int c = Math.max(0, to - 1), d = Math.min(trunk.line[0].length - 1, to + 1);
            double downX = trunk.line[CourseLine.X][d] - trunk.line[CourseLine.X][c], downZ = trunk.line[CourseLine.Z][d] - trunk.line[CourseLine.Z][c];
            double down = length(downX, downZ);
            if (!(start > 0 && down > 0)) return;
            // Angle of the way to the flow of the receiver, positive when the way comes from its left.
            double angle = StrictMath.atan2((downX * wayZ - downZ * wayX) / (down * way), (downX * wayX + downZ * wayZ) / (down * way));
            double meets = Math.toDegrees(Math.abs(angle)), natural = Math.clamp(meets, CourseRules.JOIN_LEAST_DEGREES, CourseRules.JOIN_MOST_DEGREES);
            if (rules.valley != null) natural = CourseApproach.angle(meets, rain);
            if (!plain) addBend(result, from, to, startX / start, startZ / start, downX / down, downZ / down, Math.copySign(natural, angle));
            if (rules.valley == null ? meets > natural : plain && meets > CourseRules.JOIN_MOST_DEGREES) {
                addBend(result, from, to, startX / start, startZ / start, downX / down, downZ / down,
                    Math.copySign(Math.min(meets, CourseRules.JOIN_PLAIN_DEGREES), angle));
            }
        }

        private void addBend(List<Bend> result, int from, int to, double startX, double startZ, double downX, double downZ,
                             double degrees) {
            double sin = StrictMath.sin(Math.toRadians(degrees)), cos = StrictMath.cos(Math.toRadians(degrees));
            double inX = cos * downX - sin * downZ, inZ = cos * downZ + sin * downX;
            double inside = rules.halfWidth(trunk.line[CourseLine.WIDTH][to]) / Math.abs(sin);
            double x = line[CourseLine.X][from], z = line[CourseLine.Z][from];
            double toX = trunk.line[CourseLine.X][to] - inside * inX, toZ = trunk.line[CourseLine.Z][to] - inside * inZ;
            double handle = CourseRules.JOIN_HANDLE * length(toX - x, toZ - z);
            double[] handles = {x + handle * startX, z + handle * startZ, toX - handle * inX, toZ - handle * inZ, toX, toZ};
            double sharpest = 0, turned = 0, beforeX = startX, beforeZ = startZ, before = 1;
            for (int i = 1; i <= MEASURED; i++) {
                double t = (double) i / MEASURED, s = 1 - t;
                double dx = s * s * (handles[0] - x) + 2 * s * t * (handles[2] - handles[0]) + t * t * (toX - handles[2]);
                double dz = s * s * (handles[1] - z) + 2 * s * t * (handles[3] - handles[1]) + t * t * (toZ - handles[3]);
                double ex = s * (handles[2] - 2 * handles[0] + x) + t * (toX - 2 * handles[2] + handles[0]);
                double ez = s * (handles[3] - 2 * handles[1] + z) + t * (toZ - 2 * handles[3] + handles[1]);
                double speed = length(dx, dz);
                if (!(speed > 0)) return;
                sharpest = Math.max(sharpest, Math.abs(dx * ez - dz * ex) * 2 / (3 * speed * speed * speed));
                // The sine is close enough for the small angle from one point to the next.
                turned += Math.abs(beforeX * dz - beforeZ * dx) / (before * speed);
                beforeX = dx;
                beforeZ = dz;
                before = speed;
            }
            double tight = sharpest * Math.max(CourseRules.MIN_RADIUS_WIDTHS * line[CourseLine.BASE_WIDTH][from], rules.node);
            if (tight > CourseRules.JOIN_TIGHTEST) return;
            double shift = (trunk.along[to] - trunk.along[pin]) / width;
            double replaced = (along[end] - along[from]) / (along[end] - along[first]);
            if (rules.valley != null) replaced = Math.abs(1 - (along[end] - along[from]) / rules.join(width));
            double oblique = Math.max(0, Math.abs(degrees) - CourseRules.JOIN_MOST_DEGREES) / CourseRules.JOIN_MOST_DEGREES;
            result.add(new Bend(from, to, handles, tight * tight + 0.5 * turned + 0.5 * Math.abs(shift) + 0.5 * replaced + 4 * oblique));
        }

        private Refusal verdict(double[][] drawn, Bend bend) {
            return verdict(drawn, bend, false);
        }

        private Refusal verdict(double[][] drawn, Bend bend, boolean fixed) {
            Refusal refusal = local(drawn, bend, fixed);
            return refusal == null ? certify(drawn, bend) : refusal;
        }

        private Refusal local(double[][] drawn, Bend bend, boolean fixed) {
            int last = drawn[0].length - 1, touch = -1;
            double[] receiverWater = new double[last + 1];
            boolean near = false;
            double before = Double.POSITIVE_INFINITY;
            for (int i = first; i <= last; i++) {
                double gap = gap(drawn, i);
                // Once near the receiver, the tributary only comes nearer.
                if (near && trunk.distance > before + CourseRules.JOIN_TOLERANCE_BLOCKS) return Refusal.SECOND_CONTACT;
                near |= gap < CourseRules.GAP_BLOCKS;
                if (touch < 0 && gap < 0) touch = i;
                receiverWater[i] = trunk.water;
                before = trunk.distance;
            }
            if (touch < 0) return Refusal.WATER_LEVEL;
            double outlet = trunk.line[CourseLine.WATER][bend.to];
            boolean sameFall = fixed && touch >= contacts.wet[river] && drawn[CourseLine.WATER][touch] >= receiverWater[touch]
                && drawn[CourseLine.WATER][last] == outlet;
            if (!sameFall && !grade(drawn, first, touch, receiverWater, outlet)) return Refusal.WATER_LEVEL;
            int checkFrom = bend.from + 1;
            if (rules.valley != null) {
                // The splice changes the bank normal. Grading can also have moved the water upstream of it.
                checkFrom = first;
                while (checkFrom < bend.from && drawn[CourseLine.WATER][checkFrom] == line[CourseLine.WATER][checkFrom]) checkFrom++;
            }
            int through = rules.valley == null ? last - 1 : last;
            for (int i = checkFrom; i <= through; i++) {
                Refusal refusal = across(drawn, i);
                if (refusal != null) return refusal;
            }
            return null;
        }

        private Refusal certify(double[][] drawn, Bend bend) {
            int last = drawn[0].length - 1;
            if (meetsOther(drawn, bend.from, last)) return Refusal.OTHER_RIVER;
            if (rules.valley != null && !rivers.get(river).open()
                && !CourseCleft.fits(rivers.get(river).rows(), drawn, bend.from, rules, ground)) return Refusal.HIGH_BANK;
            if (!certificate.holds(river, drawn, certified(bend))) return Refusal.CERTIFICATE;
            if (rules.valley != null) {
                if (arms == null) arms = new CourseArms(rules, line, along);
                double[][] tail = new double[drawn.length][];
                for (int r = 0; r < tail.length; r++) tail[r] = Arrays.copyOfRange(drawn[r], bend.from, last + 1);
                if (arms.place(bend.from, end, tail, ChannelNetwork.arc(tail)) != null) return Refusal.OTHER_RIVER;
            }
            return null;
        }

        /** First vertex that needs a certificate. The end of an open river has none before its bend begins either. */
        private int certified(Bend bend) {
            return rivers.get(river).open() ? Math.min(open[river], bend.from) : bend.from;
        }

        /** The fall of the tail ends where the waters touch, on the level of the receiver there. From then on both fall together. */
        private static boolean grade(double[][] drawn, int first, int touch, double[] receiverWater, double end) {
            double[] water = drawn[CourseLine.WATER], bed = drawn[CourseLine.BED];
            int last = water.length - 1;
            double top = water[first], stored = water[touch], level = Math.min(top, receiverWater[touch]);
            if (receiverWater[touch] - level > CourseRules.JOIN_LEVEL_BLOCKS || end > top) return false;
            double[] way = touch > first && !(top > stored) ? ChannelNetwork.arc(drawn) : null;
            for (int i = first + 1; i <= last; i++) {
                double depth = water[i] - bed[i];
                if (i <= touch) {
                    double fallen = way == null ? (top - water[i]) / (top - stored) : Planform.smooth((way[i] - way[first]) / (way[touch] - way[first]));
                    water[i] = i == touch ? level : top - fallen * (top - level);
                } else {
                    water[i] = Math.min(water[i - 1], receiverWater[i]);
                }
                water[i] = i == last ? end : Math.max(end, water[i]);
                bed[i] = water[i] - depth;
            }
            return true;
        }

        private Refusal across(double[][] drawn, int i) {
            double x = drawn[CourseLine.X][i], z = drawn[CourseLine.Z][i], bank = bank(drawn, i), top = drawn[CourseLine.WATER][i] + rules.network.freeboard;
            double[] normal = normal(drawn, i);
            int samples = (int) Math.ceil(bank / rules.node);
            for (int k = -samples; k <= samples; k++) {
                double t = bank * k / samples;
                if (ground.refusal(x + t * normal[0], z + t * normal[1]) != null) return Refusal.FOREIGN_GROUND;
            }
            for (int side = -1; side <= 1; side += 2) {
                double px = x + side * bank * normal[0], pz = z + side * bank * normal[1];
                if (inReceiver(px, pz)) continue;
                double above = ground.height(px, pz) - top;
                double limit = rules.cut(drawn[CourseLine.WIDTH][i]);
                boolean away = rules.valley != null && awayFromTail(x, z, rules.halfWidth(drawn[CourseLine.WIDTH][i]));
                if (above > (away ? limit : Math.max(cut, limit))) return Refusal.HIGH_BANK;
                if (-above > (away ? CourseRules.FREE_BANK_BLOCKS : fill)) return Refusal.LOW_BANK;
                if (rules.valley != null && ground.terrace(px, pz, top)) return Refusal.FOREIGN_GROUND;
            }
            return null;
        }

        private boolean awayFromTail(double x, double z, double half) {
            if (storedTail == null) {
                double[][] stored = rivers.get(river).rows();
                storedTail = new CourseChords(stored, stored[0].length, 0, Double.POSITIVE_INFINITY);
                storedTail.index();
            }
            return !storedTail.within(x, z, half);
        }

        /** Whether the bend comes too near to a third river before it is in the water of the receiver. */
        private boolean meetsOther(double[][] drawn, int from, int last) {
            double left = Double.POSITIVE_INFINITY, top = left, right = Double.NEGATIVE_INFINITY, bottom = right, reach = CourseRules.MAX_GAP_BLOCKS;
            for (int i = from; i <= last; i++) {
                double half = rules.halfWidth(drawn[CourseLine.WIDTH][i]) + reach;
                left = Math.min(left, drawn[CourseLine.X][i] - half);
                right = Math.max(right, drawn[CourseLine.X][i] + half);
                top = Math.min(top, drawn[CourseLine.Z][i] - half);
                bottom = Math.max(bottom, drawn[CourseLine.Z][i] + half);
            }
            queried(river, left, top, right, bottom);
            for (int other = 0; other < rivers.size(); other++) {
                if (other == river || other == receiver || outside(other, left, top, right, bottom)) continue;
                BitSet near = within(other, left, top, right, bottom);
                double missing = 0, relief = 0;
                for (int i = from + 1; i <= last && !near.isEmpty(); i++) missing = Math.max(missing, shortfall(drawn, i, other, near));
                if (missing == 0) continue;
                // Tributaries of one receiver end near each other. Between its banks and theirs they still keep their gap.
                if (rivers.get(other).receiver() != receiver) {
                    var all = new BitSet();
                    all.set(0, segments(other));
                    for (int i = first; i <= end; i++) relief = Math.max(relief, shortfall(line, i, other, all));
                }
                if (missing > relief) return true;
            }
            return false;
        }

        /** Those of them whose water reaches into a box. */
        private BitSet within(int other, double left, double top, double right, double bottom) {
            double[][] visible = obstacle(other);
            double[] x = visible[CourseLine.X], z = visible[CourseLine.Z], wide = visible[CourseLine.WIDTH];
            var result = new BitSet();
            for (int q = 0; q < segments(other); q++) {
                double half = Math.max(rules.halfWidth(wide[q]), rules.halfWidth(wide[q + 1]));
                if (Math.min(x[q], x[q + 1]) - half <= right && Math.max(x[q], x[q + 1]) + half >= left
                    && Math.min(z[q], z[q + 1]) - half <= bottom && Math.max(z[q], z[q + 1]) + half >= top) result.set(q);
            }
            return result;
        }

        /** Blocks missing between a station and these segments of another river, outside the water of the receiver. */
        private double shortfall(double[][] at, int i, int other, BitSet near) {
            double x = at[CourseLine.X][i], z = at[CourseLine.Z][i], half = rules.halfWidth(at[CourseLine.WIDTH][i]), most = 0;
            trunk.locate(x, z);
            if (trunk.distance <= trunk.half) return 0;
            double[][] third = obstacle(other);
            for (int q = near.nextSetBit(0); q >= 0; q = near.nextSetBit(q + 1)) {
                double ax = third[CourseLine.X][q], az = third[CourseLine.Z][q];
                double dx = third[CourseLine.X][q + 1] - ax, dz = third[CourseLine.Z][q + 1] - az, squared = dx * dx + dz * dz;
                double t = squared == 0 ? 0 : ChannelNetwork.clamp01(((x - ax) * dx + (z - az) * dz) / squared);
                double otherHalf = rules.halfWidth(EpochPlanformCorridor.lerp(third[CourseLine.WIDTH][q], third[CourseLine.WIDTH][q + 1], t));
                double level = EpochPlanformCorridor.lerp(third[CourseLine.WATER][q], third[CourseLine.WATER][q + 1], t);
                double missing = CourseRules.gap(at[CourseLine.WATER][i] - level) - (length(ax + t * dx - x, az + t * dz - z) - half - otherHalf);
                if (missing <= most) continue;
                trunk.locate(ax + t * dx, az + t * dz);
                if (trunk.distance > trunk.half) most = missing;
            }
            return most;
        }

        private void finish(double[][] drawn, Bend bend) {
            int[] moved = index[river].clone();
            for (int i = 0; i < moved.length; i++) {
                if (moved[i] > bend.from) moved[i] = ChannelNetwork.atOrAfter(drawn[CourseLine.PARAM], line[CourseLine.PARAM][moved[i]]);
            }
            index[river] = moved;
            replace(river, drawn);
            bends[river] = certified(bend);
            open[river] = drawn[0].length;
            joins[river] = bend.to;
            for (int i = first; i < drawn[0].length; i++) {
                trunk.locate(drawn[CourseLine.X][i], drawn[CourseLine.Z][i]);
                if (trunk.distance >= trunk.half + rules.halfWidth(drawn[CourseLine.WIDTH][i])) continue;
                alone[river] = arc[river][i];
                break;
            }
        }
    }
}
