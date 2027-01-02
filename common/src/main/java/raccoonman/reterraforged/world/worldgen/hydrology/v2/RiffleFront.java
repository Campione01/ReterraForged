package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * The marks of the drops of a landmass, one byte a row, and the way from a mark to the shape it stands for. In a landmass without soft
 * waters every isolated one-block fall has one transverse profile, and only wet positions borrow a later station.
 */
final class RiffleFront {
    static final int WATER = 1;
    static final int GRAVEL = 2;
    static final int SHOAL = 3;
    private static final int STEP = RiverTable.ROW_BLOCKS, REACH = 24;
    // Offset of the lip from the row start, in eighths. Zero is ordinary water.
    private static final int SCALE = 8, ZERO = 2 * SCALE + 1;
    static final byte PIN = -1;

    private RiffleFront() {}

    static boolean exposed(int front) {
        return front == SHOAL || front == StepFront.BOULDER;
    }

    static long bytes(int rows) {
        return 8L + AdaptiveLeaves.arrayBytes(rows);
    }

    static byte[] build(FluvialReader r) {
        ChannelVectors v = r.v;
        double[] arc = r.arcAt;
        byte[] out = new byte[v.table.rows()];
        for (int s = 0; s < v.streamCount; s++) {
            int parent = v.receiving[s];
            if (parent < 0 || v.isDry(s)) continue;
            protect(v, arc, out, parent, v.start[s]);
            protect(v, arc, out, parent, v.start[s + 1] - 1);
        }
        Riffle riffle = r.rp.softWaters ? new Riffle() : null;
        for (int s = 0; s < v.streamCount; s++) {
            // Where a lake may hold the first drops, the river waits for its answer, see FluvialReader.fronts.
            if (riffle == null || r.pending == null || r.pending[s] == null) mark(r, riffle, s, out);
        }
        return out;
    }

    /** The drops of one river of a landmass with soft waters. */
    static void mark(FluvialReader r, int s, byte[] out) {
        mark(r, new Riffle(), s, out);
    }

    private static void mark(FluvialReader r, Riffle riffle, int s, byte[] out) {
        ChannelVectors v = r.v;
        double[] arc = r.arcAt;
        if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) return;
        int first = v.start[s], last = v.start[s + 1] - 1;
        double previous = 0, lip = -1;
        int segment = -1;
        for (int q = first; q < last; q++) {
            double a = v.water[q], b = v.water[q + 1];
            for (int high = (int) Math.floor(a); high > Math.floor(b); high--) {
                double threshold = 0.5 * (high + (double) Math.nextDown((float) high));
                double next = arc[q] + (arc[q + 1] - arc[q]) * ((a - threshold) / (a - b));
                // The reader takes the lip from its mark, in the same eighths.
                if (riffle != null) next = Math.round(next * SCALE) / (double) SCALE;
                if (segment >= 0) mark(r, riffle, s, out, segment, previous, lip, next);
                previous = Math.max(0, lip);
                lip = next;
                segment = q;
            }
        }
        if (segment >= 0) mark(r, riffle, s, out, segment, previous, lip, arc[last]);
    }

    private static void protect(ChannelVectors v, double[] arc, byte[] out, int parent, int q) {
        int pin = RiverJoin.contact(v, parent, q);
        if (pin < 0) return;
        int start = v.table.start[parent], end = v.table.start[parent + 1];
        int row = start + (int) (arc[pin] / STEP);
        int radius = 1 + (int) Math.ceil((v.width[pin] + 0.5 * v.width[q]) / STEP);
        Arrays.fill(out, Math.max(start, row - radius), Math.min(end, row + radius + 1), PIN);
    }

    private static void mark(FluvialReader r, Riffle riffle, int stream, byte[] out, int q, double before, double lip, double after) {
        if (riffle != null) riffle.mark(r, stream, out, before, lip, after);
        else mark(r.v, r.arcAt, stream, out, q, before, lip, after);
    }

    private static void mark(ChannelVectors v, double[] arc, int stream, byte[] out, int q,
                             double before, double lip, double after) {
        double span = arc[q + 1] - arc[q];
        if (span <= 0) return;
        double width = RiverSection.width(v, q, (lip - arc[q]) / span);
        if (width < 6) return;
        double reach = Math.min(REACH, width * 0.5);
        double room = Math.max(reach + STEP, width);
        if (lip - before < reach + STEP || after - lip < reach + STEP
                || lip < room || arc[v.start[stream + 1] - 1] - lip < room) return;
        int start = v.table.start[stream], stop = v.table.start[stream + 1];
        int first = start + (int) ((lip - reach - 1) / STEP), last = start + (int) ((lip + 1) / STEP);
        for (int i = first; i <= last; i++) {
            if (out[i] != 0 || RiverSill.crest(v.table, i) || i + 1 < stop && RiverSill.crest(v.table, i + 1)) return;
        }
        int fixed = (int) Math.round(lip * SCALE);
        for (int i = first; i <= last; i++) out[i] = (byte) (ZERO + fixed - (i - start) * STEP * SCALE);
    }

    // Two neighbouring sources fill a concave step. Separate successive tongues with low, tapered
    // spurs for the length of the offset. A negative answer denotes the top of the spur.
    private static double advance(FluvialReader r, int x, int z, int q, double lip, int seed, double half,
                                  double offset, double left, double right, double across, double distance) {
        double middle = (left + right) * 0.5;
        double radius = (right - left) * 0.5;
        double gap = RiverIslands.BANK_GAP * 0.5;
        if (radius <= gap) return 0;
        double desired = left < 0 && right > 0 ? offset * half : middle + offset * radius;
        double line = Math.clamp(desired, left + gap, right - gap);
        // A narrow run has only one spur. Leave the whole fairway together on its other side.
        if (half < 8) line = (seed & 1) == 0 ? Math.max(left + gap, line - 1.25) : Math.min(right - gap, line + 1.25);
        boolean positive = across >= line;
        if (half < 8 && positive != ((seed & 1) == 0)) return 0;
        double room = (positive ? right - line : line - left) - gap;
        double side = Math.abs(across - line) - gap;
        if (room < 1.25 || side <= 0) return 0;
        int count = room >= 13 ? 2 : 1;
        double shape = ValueNoise.along(seed, positive ? 1 : -1);
        double reach = Math.min(REACH, half) * (0.92 + 0.08 * shape);
        if (count == 2 && half >= 16) {
            return broad(r, x, z, q, lip, seed, positive, line, room, side, distance, Math.min(REACH, half), shape);
        }
        double shift = 0;
        for (int i = 0; i < count; i++) {
            double end = i + 1 == count ? reach : reach * (0.42 + 0.16 * shape);
            double centre = room * (i + 0.31 + 0.19 * shape) / count;
            double t = (distance - shift) / (end - shift);
            // A short spur on a narrow stream must leave water on its outside as well.
            if (t >= -0.12 && t <= 1.12 && side < room - 1.25) {
                double belly = Math.max(0, 4 * t * (1 - t));
                double width = Math.min(room * 0.39, 0.86 + belly * (0.65 + 0.7 * shape));
                double nose = centre + Math.min(1.6, 0.12 * room) * (t - 0.5);
                if (Math.abs(side - nose) <= width) return -1;
            }
            if (side < centre) break;
            shift = end;
        }
        return shift;
    }

    // Leave one shoulder continuous to hold the difference in level. On the other, one of the
    // two spurs breaks up, or both one time in three: four broken spurs in twelve.
    private static double broad(FluvialReader r, int x, int z, int q, double lip, int seed, boolean positive,
                                double line, double room, double side, double distance, double limit, double shape) {
        int sign = positive ? 1 : -1;
        int broken = positive == ((seed & 1) != 0) ? (seed >>> 1) % 3 : -1;
        double reach = limit * (broken < 0 ? 0.81 + 0.15 * shape : 0.58 + 0.37 * shape);
        double low = Math.max(3, reach - 14);
        double split = low + (reach - 2 * low) * ValueNoise.at(seed, sign, 2);
        for (int i = 0; i < 2; i++) {
            double start = i == 0 ? 0 : split;
            double length = i == 0 ? split : reach - split;
            double draw = ValueNoise.at(seed, sign, 3 + 2 * i);
            double centre = room * (i + 0.36 + 0.23 * draw) * 0.5;
            // tan(25 degrees), bounded again by the space between arms.
            double drift = Math.min(length * 0.466, room * 0.25) * (2 * ValueNoise.at(seed, sign, 4 + 2 * i) - 1);
            if (broken == 2 || broken == i) {
                int stones = length < 7 || draw < 0.5 ? 2 : 3;
                for (int j = 0; j < stones; j++) {
                    double t = 0.1 + 0.8 * j / (stones - 1);
                    double d = start + t * length;
                    if (Math.abs(d - distance) > 2) continue;
                    double across = line + sign * (RiverIslands.BANK_GAP * 0.5 + centre + drift * (t - 0.5));
                    if (stone(r, q, lip - d, across, x, z)) return -1;
                }
            } else if (distance >= start && distance <= start + length && side < room - 1.25) {
                double t = (distance - start) / length;
                double width = 0.85 + 4 * t * (1 - t) * (0.45 + draw);
                if (Math.abs(side - centre - drift * (t - 0.5)) <= width) return -1;
            }
            if (side < centre) return start;
        }
        return reach;
    }

    // Round the centre once in world coordinates. Rounding in the frame of a diagonal
    // stream can turn a single stone into two or miss it altogether.
    private static boolean stone(FluvialReader r, int q, double at, double across, int x, int z) {
        double[] arc = r.arcAt;
        while (arc[q] > at) q--;
        while (arc[q + 1] < at) q++;
        double length = arc[q + 1] - arc[q];
        if (length <= 0) return false;
        double dx = (r.v.x[q + 1] - (double) r.v.x[q]) / length;
        double dz = (r.v.z[q + 1] - (double) r.v.z[q]) / length;
        return Math.round(r.v.x[q] + (at - arc[q]) * dx - across * dz) == x
            && Math.round(r.v.z[q] + (at - arc[q]) * dz + across * dx) == z;
    }

    /** Move the wet projection or mark a dry spur at the original upper level. */
    static int move(FluvialReader r, int s, double row, double across, int x, int z, BlockSample out) {
        return move(r, s, row, across, x, z, out, null);
    }

    static int move(FluvialReader r, int s, double row, double across, int x, int z, BlockSample out, RiverEdges edges) {
        int i = (int) row;
        byte tag = r.fronts(s)[i];
        if (tag == 0) return 0;
        if (tag == PIN) {
            if (edges != null) edges.bedShift = edges.pool(r, i).turn(r, s, row, across, x, z);
            return 0;
        }
        if (!r.rp.softWaters) return spurs(r, s, i, tag, across, x, z, out);
        if (Riffle.marks(tag)) return edges == null && Riffle.beds(r, tag) ? 0 : Riffle.move(r, s, i, tag, across, x, z, out);
        if (tag == StepFront.RUBBLE) return StepFront.loose(r, s, row, across, x, z, out);
        // The level of a tributary or a lake holds this drop where it is.
        if (StepFront.held(tag)) return 0;
        int front = tag == StepFront.PLUNGE ? StepFront.landing(r, s, row, across, out)
            : StepFront.move(r, s, i, tag, across, x, z, out);
        // Keep the local bank. Only the submerged profile follows the water station.
        if (edges != null && front != 0 && !exposed(front)) {
            edges.bedShift = RiverSection.row(r.v, r.arcAt, s, out.waterSegment, out.waterParameter) - row;
        }
        return front;
    }

    private static int spurs(FluvialReader r, int s, int i, byte tag, double across, int x, int z, BlockSample out) {
        double[] arc = r.arcAt;
        int q = out.waterSegment;
        double base = arc[q] + (arc[q + 1] - arc[q]) * out.waterParameter;
        int start = r.v.table.start[s];
        double lip = (i - start) * (double) STEP + ((tag & 255) - ZERO) / (double) SCALE;
        double distance = lip - base;
        if (distance <= -1 || distance > REACH + 1) return 0;
        int k = q;
        while (arc[k] > lip) k--;
        while (arc[k + 1] < lip) k++;
        double span = arc[k + 1] - arc[k];
        double width = RiverSection.width(r.v, k, span > 0 ? (lip - arc[k]) / span : 0);
        int crest = start + (int) (lip / STEP);
        int seed = RiverSill.crestSeed(r.v.table, start, crest);
        double at = start + lip / STEP;
        double left = RiverSection.edge(r.v.table, s, at, width * 0.5, across, false);
        double right = RiverSection.edge(r.v.table, s, at, width * 0.5, across, true);
        double deep = r.v.table.deepAt[(int) Math.round(at)] * RiverTable.DEEP_AT_SHARE;
        double shift = advance(r, x, z, q, lip, seed, width * 0.5, deep, left, right, across, distance);
        if (shift < 0) return SHOAL;
        // At a fixed offset min(base + shift, lip + 1) never retreats. No other fall lies in this interval.
        double next = Math.min(lip + 1, base + shift);
        while (arc[q + 1] < next) q++;
        out.waterSegment = q;
        if (arc[q + 1] > arc[q]) out.waterParameter = (next - arc[q]) / (arc[q + 1] - arc[q]);
        return Math.abs(distance - shift) > 1.8 ? WATER : GRAVEL;
    }
}
