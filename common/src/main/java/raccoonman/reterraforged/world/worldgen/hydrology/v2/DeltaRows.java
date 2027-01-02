package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;

/**
 * The bed of a delta along the river's last stretch and all arms: where its deep water runs, how deep it is and how uneven. An arm is a
 * river: its pools lie at the outside of its bends and its shallows where one bend passes into the next. So the river's own rhythm goes on
 * from its last stretch through every fork to the sea. Every line has a value each {@link RiverTable#ROW_BLOCKS} blocks.
 */
final class DeltaRows {
    /** So much of the river before the first arm tells which bend it is in. */
    private static final double BEFORE_WIDTHS = 12;
    /** The pool of a bend trails its turn by about so many widths. */
    private static final double LAG_WIDTHS = 1;
    /** Rows on each side to which a change of depth carries its shoulder. */
    private static final int SHOULDER_ROWS = 4;
    private static final int STEP = RiverTable.ROW_BLOCKS;

    /** A number that belongs to this river. */
    private final int key;
    /** Per line the way of its first point from the head of the river, blocks. */
    private final double[] start;
    /** Per line and row the deep line, blocks to the right of the middle, and the depth there. */
    private final float[][] aside, deep;
    /** Per line and row the share of its unevenness that the grain leaves the bed, and how far its flanks are rounded, both 0 to 1. */
    private final float[][] rough, flank;
    private final RiverBedRelief relief = new RiverBedRelief();

    /** The river's last stretch and the lines from there to one mouth as one line. */
    private static final class Course {
        double[] x = new double[256], z = new double[256], width = new double[256], deep = new double[256], along = new double[256];
        int points;

        void add(double px, double pz, DeltaLines.Line line) {
            double way = 0;
            if (points > 0) {
                double dx = px - x[points - 1], dz = pz - z[points - 1], step = Math.sqrt(dx * dx + dz * dz);
                if (step == 0) return;
                way = along[points - 1] + step;
            }
            if (points == x.length) size(2 * points);
            x[points] = px;
            z[points] = pz;
            width[points] = 2 * line.half;
            deep[points] = line.depth;
            along[points++] = way;
        }

        void size(int length) {
            x = Arrays.copyOf(x, length);
            z = Arrays.copyOf(z, length);
            width = Arrays.copyOf(width, length);
            deep = Arrays.copyOf(deep, length);
            along = Arrays.copyOf(along, length);
        }

        double length() { return along[points - 1]; }

        /** A column at a place of the finished line. */
        double at(double[] column, double way) {
            int q = Math.min(points - 2, ChannelNetwork.atOrBefore(along, way));
            double t = Math.clamp((way - along[q]) / (along[q + 1] - along[q]), 0, 1);
            return column[q] + t * (column[q + 1] - column[q]);
        }

        /** How sharply it turns between the widths before and behind a place. */
        double bend(double way, double w) {
            double px = at(x, way), pz = at(z, way);
            return RiverRows.bend(px - at(x, way - w), pz - at(z, way - w), at(x, way + w) - px, at(z, way + w) - pz);
        }
    }

    /** Heap bytes for the rows of so many arms that reach so far, with the scratch of one course. */
    static long bytes(double reach, int arms) {
        double blocks = BEFORE_WIDTHS * reach / DeltaMouths.LEAST_REACH_WIDTHS + 2 * reach;
        long rows = 2 + (long) Math.ceil(blocks / STEP);
        return RiverBedRelief.BYTES + 5 * AdaptiveLeaves.arrayBytes(8L * 2 * rows) + 5 * AdaptiveLeaves.arrayBytes(8L * rows)
            + RiverCrossings.bytes(blocks) + (2L * arms + 1) * (4 * AdaptiveLeaves.arrayBytes(4L * rows) + 64);
    }

    /**
     * @param head  first station of the river in its lines
     * @param river blocks from there to the first point of the river's line of the delta
     * @param split blocks from there to the first point of the first arm
     */
    DeltaRows(ChannelVectors v, int head, double river, double split, DeltaLines lines) {
        key = RiverEdges.key(v, head);
        int count = lines.lines.size();
        start = new double[count];
        aside = new float[count][];
        deep = new float[count][];
        rough = new float[count][];
        flank = new float[count][];
        var mouths = new ArrayList<DeltaArms.Arm>();
        for (int k = 0; k < count; k++) {
            var line = lines.lines.get(k);
            if (line.kind == DeltaLines.Kind.RIVER) river(v, head, k, line, river);
            else if (line.kind == DeltaLines.Kind.ARM && line.arm.children.isEmpty()) mouths.add(line.arm);
        }
        // An arm goes on in the greater one of the two into which it divides, so that one is laid first.
        mouths.sort(Comparator.comparing(arm -> arm.key));
        for (var mouth : mouths) arms(v, head, split, lines, mouth);
    }

    private void rows(int k, DeltaLines.Line line, double from) {
        int rows = 2 + (int) Math.ceil(line.along[line.along.length - 1] / STEP);
        start[k] = from;
        aside[k] = new float[rows];
        deep[k] = new float[rows];
        rough[k] = new float[rows];
        flank[k] = new float[rows];
        Arrays.fill(deep[k], (float) Math.max(DeltaShape.LEAST_BED, line.depth));
    }

    /** The river has its rows already. */
    private void river(ChannelVectors v, int head, int k, DeltaLines.Line line, double from) {
        rows(k, line, from);
        int s = v.streamOf(head), last = v.start[s + 1] - 1;
        if (!tabled(v, s)) return;
        int q = head;
        double way = 0, step = step(v, q);
        double[] depth = new double[deep[k].length];
        for (int i = 0; i < depth.length; i++) {
            double at = from + i * (double) STEP;
            while (q + 1 < last && way + step <= at) {
                way += step;
                step = step(v, ++q);
            }
            int row = row(v, s, at);
            depth[i] = RiverSection.depth(v, q, step > 0 ? Math.clamp((at - way) / step, 0, 1) : 0)
                + v.table.deepBy[row] * RiverTable.FINE_BLOCKS;
            deep[k][i] = (float) Math.max(DeltaShape.LEAST_BED, depth[i]);
            aside[k][i] = line(line.half, deep[k][i], v.table.deepAt[row] * RiverTable.DEEP_AT_SHARE);
            rough[k][i] = (float) RiverBedRelief.rough(v.table, row);
        }
        for (int i = 0; i < depth.length; i++) flank[k][i] = (float) flank(depth, i);
    }

    private static float line(double half, double depth, double share) {
        return (float) RiverSection.armLine(-half, half, depth, share, half);
    }

    /** How far the flanks are rounded at a row, by the changes of depth round it. */
    private static double flank(double[] depth, int row) {
        double most = 0;
        for (int k = Math.max(-SHOULDER_ROWS, -row); k <= Math.min(SHOULDER_ROWS, depth.length - 2 - row); k++) {
            double change = PoolLips.change(depth[row + k + 1] - depth[row + k]);
            most = Math.max(most, k == 0 ? change : change * PoolLips.carried(k, 0));
        }
        return most;
    }

    private static boolean tabled(ChannelVectors v, int s) { return v.table != null && v.table.start[s] < v.table.start[s + 1]; }

    private static int row(ChannelVectors v, int s, double arc) {
        return Math.min(v.table.start[s] + (int) Math.round(arc / STEP), v.table.start[s + 1] - 1);
    }

    private static double step(ChannelVectors v, int q) {
        double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** The rows of all arms on the way to one mouth that have none yet. */
    private void arms(ChannelVectors v, int head, double split, DeltaLines lines, DeltaArms.Arm mouth) {
        var way = new ArrayList<Integer>();
        for (var arm = mouth; arm != null; arm = arm.parent) way.addFirst(line(lines, DeltaLines.Kind.ARM, arm));
        int tail = line(lines, DeltaLines.Kind.TAIL, mouth);
        if (tail >= 0) way.add(tail);

        var course = new Course();
        int s = v.streamOf(head);
        var first = lines.lines.get(way.getFirst());
        double arc = 0;
        for (int q = head; q < v.start[s + 1] - 1 && arc < split; arc += step(v, q++)) {
            if (arc >= split - BEFORE_WIDTHS * 2 * first.half) course.add(v.x[q], v.z[q], first);
        }
        double[] from = new double[way.size()];
        for (int n = 0; n < from.length; n++) {
            var line = lines.lines.get(way.get(n));
            for (int q = 0; q < line.x.length; q++) course.add(line.x[q], line.z[q], line);
            from[n] = course.length() - line.along[line.along.length - 1];
        }
        if (course.points < 2) {
            for (int k : way) if (deep[k] == null) rows(k, lines.lines.get(k), split);
            return;
        }
        course.size(course.points);
        double begin = split - from[0];

        var rhythm = new RiverRhythm(key, RiverCrossings.of(q -> course.x[q], q -> course.z[q], q -> course.width[q], q -> course.along[q],
            course.points - 1));
        // Up to its first crossing the course is where the river is.
        if (tabled(v, s)) rhythm.phase = (v.table.phase[row(v, s, Math.max(0, begin))] & 255) * RiverTable.PHASE_SHARE;
        int rows = 2 + (int) Math.ceil(course.length() / STEP);
        double[] share = new double[rows], depth = new double[rows], uneven = new double[rows], round = new double[rows];
        for (int i = 0; i < rows; i++) {
            double at = i * (double) STEP, w = course.at(course.width, at), most = course.at(course.deep, at);
            rhythm.advance(at, i == 0 ? 0 : STEP, w, RiverTypes.MOUTH, 0, course.bend(at - LAG_WIDTHS * w, w), 1, false);
            // The deep water lies away from the bar.
            share[i] = RiverRows.deepLineRoom(w) * RiverRhythm.offset(-rhythm.side, rhythm.pool);
            depth[i] = Math.max(DeltaShape.LEAST_BED, RiverRows.depth(Math.min(most, RiverRows.riffle(w, rhythm.roll)), most, rhythm.pool));
            uneven[i] = RiverBedRelief.rough(RiverRows.mouthGrain(rhythm.pool));
        }
        for (int i = 0; i < rows; i++) round[i] = flank(depth, i);
        for (int n = 0; n < from.length; n++) {
            int k = way.get(n);
            if (deep[k] != null) continue;
            var line = lines.lines.get(k);
            rows(k, line, begin + from[n]);
            for (int i = 0; i < deep[k].length; i++) {
                double place = from[n] / STEP + i;
                deep[k][i] = (float) read(depth, place);
                aside[k][i] = line(line.half, deep[k][i], read(share, place));
                rough[k][i] = (float) read(uneven, place);
                flank[k][i] = (float) read(round, place);
            }
        }
    }

    private static int line(DeltaLines lines, DeltaLines.Kind kind, DeltaArms.Arm arm) {
        for (int k = 0; k < lines.lines.size(); k++) if (lines.lines.get(k).kind == kind && lines.lines.get(k).arm == arm) return k;
        return -1;
    }

    private static double read(double[] rows, double place) {
        int a = Math.min((int) place, rows.length - 2);
        return rows[a] + Math.min(1, place - a) * (rows[a + 1] - rows[a]);
    }

    private static double read(float[] rows, double place) {
        int a = Math.min((int) place, rows.length - 2);
        return rows[a] + Math.min(1, place - a) * (rows[a + 1] - rows[a]);
    }

    /**
     * Blocks from the water down to the bed in a column of a line's water, by the section of a river.
     *
     * @param along  blocks along the line
     * @param offset blocks from its middle, positive on the right
     * @param half   half the width of the line, blocks
     */
    double bed(int line, double along, double offset, double half, int x, int z) {
        double place = Math.max(0, along) / STEP, arc = start[line] + along, shore = DeltaShape.LEAST_BED, width = 2 * half;
        double middle = read(aside[line], place), depth = read(deep[line], place), uneven = read(rough[line], place);
        double across = offset - middle, side = Math.abs(across), span = across < 0 ? half + middle : half - middle;
        boolean right = across >= 0;
        double slope = RiverEdges.slope(right, arc, key, width), graded = across;
        if (width > 24 && depth > 3) {
            graded = RiverBedRelief.wall(across, span, true, depth, slope, RiverEdges.noise(right ? 22 : 21, arc, key, width, 13, 19, 22),
                uneven * Planform.smooth((width - 24) / 16));
        }
        double bed = relief.depth(key, arc, across, uneven, graded, span, depth, shore, true, slope, width, 1);
        if (bed <= shore) return bed;
        bed = RiverBedRelief.foot(bed, shore, depth, span - side, span, span, half);
        double round = read(flank[line], place) * Planform.smooth(half - 4);
        return round > 0 ? RiverBedRelief.shoulder(x, z, side, span, bed, shore, depth, round) : bed;
    }
}
