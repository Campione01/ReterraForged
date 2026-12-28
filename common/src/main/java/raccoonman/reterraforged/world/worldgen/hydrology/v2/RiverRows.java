package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import java.util.concurrent.ThreadFactory;

/** One writer per stored river. A tributary marks its pin before workers take disjoint row ranges. */
final class RiverRows {
    private static final double SHOAL_SHARE = 0.25;
    private final RiverTable table;
    private final ChannelVectors lines;
    private final double[] arc;
    private final byte[] joins;
    private final int first, last, seed;
    private final boolean outlet;
    private final RiverRhythm rhythm;
    private final RiverIslands deposits;
    private int chord, piece;
    private double lastJoin = Double.NEGATIVE_INFINITY;
    private double nextDrop;
    private int spitSide;
    private final boolean shortRims = RiverPieces.SHORT_RIMS.on();
    private static final int WINDOW = 128 / RiverTable.ROW_BLOCKS;
    private final int firstRow;
    private int head, tail, unchecked, gentleThrough = -1, rimStart = -11, rimLength;

    static boolean secondIsland(List<ChannelNetwork.Stream> rivers) {
        for (var river : rivers) {
            if (river.kinds == null) continue;
            for (int i = 0; i < river.kinds.pieces(); i++) {
                if ((river.kinds.pieceType(i) & 127) != RiverTypes.BRAIDED) continue;
                for (double width : river.width) if (width >= 24) return true;
                break;
            }
        }
        return false;
    }

    static void write(RiverTable table, ChannelVectors v, List<ChannelNetwork.Stream> rivers, ChannelNetwork network,
                      int threads, ThreadFactory factory, SolveControl control, RiverTypes previous) {
        long scratch = AdaptiveLeaves.arrayBytes(8L * v.x.length) + AdaptiveLeaves.arrayBytes(v.x.length)
            + 512L * Math.min(threads, rivers.size());
        var lease = control.riverLease();
        lease.reserveRequired(RiverTable.PART, scratch);
        try (var workers = new RowParallel(threads, factory, control)) {
            var arc = new double[v.x.length];
            var joins = new byte[v.x.length];
            for (int s = 0; s < rivers.size(); s++) {
                if (v.receiving[s] >= 0 && v.start[s + 1] - v.start[s] >= 2) markJoin(v, s, joins);
            }
            workers.forTasks(rivers.size(), s -> {
                if (table.start[s] == table.start[s + 1]) return;
                if (previous != null) {
                    int first = table.start[s], end = table.start[s + 1];
                    int from = previous.pieceAt(first), to = previous.pieceAt(end - 1) + 1;
                    if (java.util.Arrays.equals(previous.type(), from, to, table.types.type(), from, to)) return;
                    for (byte[] values : table.columns()) java.util.Arrays.fill(values, first, end, (byte) 0);
                }
                var river = rivers.get(s);
                boolean outlet = network != null && network.reaches.get(river.reaches[0]).fromLake >= 0;
                int seed = network == null ? 0 : network.params.seed;
                RiverRows rows = new RiverRows(table, v, s, arc, joins, seed, outlet);
                rows.write(s, river.snowPools);
                rows.deposits.finish();
                RiverBarEnds.taper(table, s, arc[rows.last]);
                rows.clearBends(s);
                rows.ridges(s);
            });
        } finally {
            lease.releaseReserved(RiverTable.PART, scratch);
        }
    }

    // Keep the island writer's land. A submerged divide competes with the inner bar on a turn.
    private void clearBends(int stream) {
        int start = table.start[stream];
        chord = first;
        for (int row = start; row < table.start[stream + 1]; row++) {
            if (table.islandHalf[row] != 0 || RiverIslands.halfSteps(table, row) == 0) continue;
            double at = (row - start) * (double) RiverTable.ROW_BLOCKS;
            chord = segment(at);
            double w = RiverSection.width(lines, chord, portion(chord, at));
            clearShoal(table, row, bend(at, w));
        }
    }

    static void clearShoal(RiverTable table, int row, double bend) {
        if (Math.abs(bend) >= 0.25 && table.islandHalf[row] == 0) table.islandAt[row] = table.islandTop[row] = 0;
    }

    // One envelope per turn. The apex often pinches below the width of both approaches.
    private void ridges(int stream) {
        int start = table.start[stream], end = table.start[stream + 1];
        chord = first;
        for (int i = start; i < end;) {
            if (Math.abs(table.scroll[i]) < 32) {
                table.scroll[i++] = 0;
                continue;
            }
            int sign = Integer.signum(table.scroll[i]), from = i;
            double moment = 0, weight = 0, widest = 0;
            int peak = 0;
            while (i < end && sign * table.scroll[i] >= 32) {
                int turn = sign * table.scroll[i];
                peak = Math.max(peak, turn);
                double w = (double) turn * turn;
                double at = (i - start) * (double) RiverTable.ROW_BLOCKS;
                moment += at * w * w;
                weight += w * w;
                chord = segment(at);
                widest = Math.max(widest, sample(lines.width, at));
                table.scroll[i++] = 0;
            }
            if (widest < 21 || peak < 48 || i - from < 7) continue;
            double apex = moment / weight;
            double length = Math.min(60, 1.6 * widest);
            double reach = Math.min(length, Math.min(apex, arc[last] - apex));
            if (reach < 12) continue;
            double radius = bendRadius(apex, reach, sign);
            double half = 0.5 * sample(lines.width, apex);
            double room = radius - half;
            if (room < 20) continue;
            // Reserve the space for both arcs before starting either. A third needs a broader turn.
            int strength = Math.min(peak, room < 30 || half < 14 ? 80 : 127);
            for (int k = from; k < i; k++) {
                double at = (k - start) * (double) RiverTable.ROW_BLOCKS;
                double d = Math.abs(at - apex) / length;
                double ends = Math.min(k - from, i - 1 - k) / 4.0;
                double power = Math.clamp(Math.min(1 - d * d, ends), 0, 1);
                table.scroll[k] = (byte) (sign * Math.round(strength * power));
            }
        }
    }

    private double bendRadius(double at, double reach, int sign) {
        double x = sample(lines.x, at), z = sample(lines.z, at);
        double ax = x - sample(lines.x, at - reach), az = z - sample(lines.z, at - reach);
        double bx = sample(lines.x, at + reach) - x, bz = sample(lines.z, at + reach) - z;
        double cross = sign * (ax * bz - az * bx);
        if (cross <= 0) return 0;
        return Math.sqrt((ax * ax + az * az) * (bx * bx + bz * bz)
            * ((ax + bx) * (ax + bx) + (az + bz) * (az + bz))) / (2 * cross);
    }

    /** Once hydraulic steps have set their pools, carry shallows both ways at one block per two of run. */
    static void grade(ChannelVectors v) {
        for (int s = 0; s < v.streamCount; s++) {
            if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) continue;
            int first = v.start[s], last = v.start[s + 1] - 1;
            if (last <= first || v.table.types.type()[v.table.types.pieceAt(v.table.start[s])] == RiverTypes.NONE) continue;
            double length = 0;
            for (int q = first; q < last; q++) length += span(v, q);
            grade(v, s, length, 1);
            grade(v, s, length, -1);
        }
    }

    private static double span(ChannelVectors v, int q) {
        double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static void grade(ChannelVectors v, int s, double length, int direction) {
        RiverTable table = v.table;
        int begin = table.start[s], end = table.start[s + 1] - 1;
        int first = v.start[s], last = v.start[s + 1] - 1;
        int q = direction > 0 ? first : last - 1;
        double step = span(v, q), start = direction > 0 ? 0 : length - step;
        double previous = Double.POSITIVE_INFINITY, position = 0;
        for (int row = direction > 0 ? begin : end; row >= begin && row <= end; row += direction) {
            double at = Math.min(length, (row - begin) * (double) RiverTable.ROW_BLOCKS);
            while (q + 1 < last && at > start + step) {
                start += step;
                step = span(v, ++q);
            }
            while (q > first && at < start) {
                step = span(v, --q);
                start -= step;
            }
            double t = step > 0 ? Math.clamp((at - start) / step, 0, 1) : 0;
            double base = RiverSection.depth(v, q, t);
            // The lip is a break in the bed. Its shallow water does not limit the pool below the fall, and the pool rises steeply to its tail.
            boolean plunge = row > begin && table.reach[row] == ColumnClass.PLACE_POOL
                && table.reach[row - 1] == ColumnClass.PLACE_STEP;
            if (plunge && direction > 0) previous = Double.POSITIVE_INFINITY;
            double cap = previous + Math.abs(at - position) * (plunge ? 1 : 0.5);
            if (RiverSection.width(v, q, t) < 8 && table.reach[row] == ColumnClass.PLACE_RIFFLE
                && (table.deepBy[row] | table.deepAt[row]) != 0) cap = Math.min(1, cap);
            if (previous == 1 && !plunge) cap = Math.min(cap, 2);
            if (direction > 0) {
                double width = RiverSection.width(v, q, t);
                cap = Math.min(cap, RiverSection.armDepth(table, row, width));
            }
            double unit = RiverTable.FINE_BLOCKS;
            int offset = Math.min(table.deepBy[row], (int) Math.floor((cap - base) / unit + 1.0e-8));
            table.deepBy[row] = (byte) Math.clamp(offset, -128, 127);
            previous = Math.max(1, base + table.deepBy[row] * unit);
            position = at;
        }
    }

    private static void markJoin(ChannelVectors v, int s, byte[] joins) {
        int end = v.start[s + 1] - 1, trunk = v.receiving[s];
        int cell = ColumnComposer.channelCell(v, Math.round(v.x[end]), Math.round(v.z[end]));
        if (cell < 0) return;
        for (int i = v.cellStart[cell]; i < v.cellStart[cell + 1]; i++) {
            int q = v.cellSegment[i];
            if (q < v.start[trunk] || q >= v.start[trunk + 1] - 1 || v.x[q] != v.x[end] || v.z[q] != v.z[end]) continue;
            double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
            joins[q] = (byte) (dx * (v.z[end - 1] - v.z[q]) >= dz * (v.x[end - 1] - v.x[q]) ? 1 : -1);
            return;
        }
    }

    private RiverRows(RiverTable table, ChannelVectors lines, int stream, double[] arc, byte[] joins, int seed, boolean outlet) {
        this.table = table;
        this.lines = lines;
        this.arc = arc;
        this.joins = joins;
        this.outlet = outlet;
        head = tail = chord = first = lines.start[stream];
        unchecked = firstRow = table.start[stream];
        last = lines.start[stream + 1] - 1;
        piece = table.types.pieceAt(table.start[stream]);
        this.seed = seed * 977 + Math.round(lines.x[first]) * 73856093 + Math.round(lines.z[first]) * 19349663;
        rhythm = new RiverRhythm(this.seed);
        deposits = new RiverIslands(table, lines, this.seed, RiverPieces.MIDDLE_BARS.on(), arc, firstRow);
        for (int q = first; q < last; q++) {
            double dx = (double) lines.x[q + 1] - lines.x[q], dz = (double) lines.z[q + 1] - lines.z[q];
            arc[q + 1] = arc[q] + Math.sqrt(dx * dx + dz * dz);
        }
    }

    private void write(int s, java.util.BitSet snowPools) {
        int start = table.start[s], end = table.start[s + 1];
        double previous = 0;
        if (joins[first] != 0) join(first);
        for (int row = start; row < end; row++) {
            double at = Math.min(arc[last], (row - start) * (double) RiverTable.ROW_BLOCKS);
            while (chord + 1 < last && arc[chord + 1] <= at) {
                chord++;
                if (joins[chord] != 0) join(chord);
            }
            int[] starts = table.types.firstRow();
            if (piece + 1 < starts.length && row == starts[piece + 1]) piece++;
            int kind = table.types.type()[piece] & 127;
            if (kind == RiverTypes.NONE && !outlet) return;
            double t = portion(chord, at);
            double width = Math.max(2, RiverSection.width(lines, chord, t));
            double depth = RiverSection.depth(lines, chord, t);
            double slope = slope(at, width);
            double apex = at - width * (0.8 + 0.4 * ValueNoise.at(seed + 19, at / 128, 0));
            double afterJoin = (at - lastJoin) / width;
            double strength = strength(row, start, end, width);
            double poolBend = bend(apex, width);
            rhythm.advance(at, at - previous, width, kind, slope, poolBend, strength, outlet);
            if (shortRims && rhythm.inGroup && row - rimStart >= 11) {
                // Interpolation covers at most three intervals per start, nine in any 32 rows.
                rimStart = row;
                rimLength = rhythm.shape < 0.5 ? 1 : 2;
            }
            double bend = width >= 8 && slope < 0.025 ? bend(at, width) : poolBend;
            previous = at;
            table.phase[row] = (byte) (256 * rhythm.phase);
            bed(row, kind, at, width, depth, afterJoin, slope, bend);
            if (kind == RiverTypes.SNOW && snowPools != null
                    && SnowPools.section(table, row, row - start, snowPools, width, depth)) continue;
            boolean middle = width >= 18 && (afterJoin <= 5 || rhythm.roll >= 0.66
                || width >= 1.3 * Math.max(2, sample(lines.width, at - 3 * width)));
            boolean sideBar = banks(row, kind, width, bend, afterJoin, slope, row == start || row + 1 == end);
            if (row != start && row + 1 != end && GorgeTrace.allowsIsland(table.types, piece, row)) {
                islands(row, kind, at, width, slope, afterJoin, middle, sideBar, bend);
            }
        }
    }

    private void join(int pin) {
        lastJoin = arc[pin];
        spitSide = joins[pin];
        nextDrop = Double.POSITIVE_INFINITY;
        double y = Math.floor(lines.water[pin]);
        for (int q = pin; q < last; q++) {
            if (lines.water[q + 1] >= y) continue;
            double t = (lines.water[q] - y) / ((double) lines.water[q] - lines.water[q + 1]);
            nextDrop = arc[q] + t * (arc[q + 1] - arc[q]);
            break;
        }
    }

    private double strength(int row, int start, int end, double width) {
        int[] starts = table.types.firstRow();
        double run = Math.clamp(6 * width, 48, 160) / (2 * RiverTable.ROW_BLOCKS);
        double fade = 1;
        if (starts[piece] > start) fade = Math.min(fade, (row - starts[piece]) / run);
        if (piece + 1 < starts.length && starts[piece + 1] < end) fade = Math.min(fade, (starts[piece + 1] - row) / run);
        return fade * (table.types.strength()[piece] & 255) / 255.0;
    }

    private double portion(int q, double at) {
        double length = arc[q + 1] - arc[q];
        return length > 0 ? Math.clamp((at - arc[q]) / length, 0, 1) : 0;
    }

    private int segment(double at) {
        int q = chord;
        while (q > first && arc[q] > at) q--;
        while (q + 1 < last && arc[q + 1] < at) q++;
        return q;
    }

    private double sample(float[] column, double at) {
        int q = segment(at);
        return column[q] + portion(q, at) * ((double) column[q + 1] - column[q]);
    }

    private double slope(double at, double w) {
        double a = Math.max(0, at - w), b = Math.min(arc[last], at + w);
        return b > a ? Math.max(0, sample(lines.water, a) - sample(lines.water, b)) / (b - a) : 0;
    }

    /** Positive turns have their beach on the right. The pool trails the apex by about one width. */
    private double bend(double apex, double w) {
        double x = sample(lines.x, apex), z = sample(lines.z, apex);
        double ax = x - sample(lines.x, apex - w), az = z - sample(lines.z, apex - w);
        double bx = sample(lines.x, apex + w) - x, bz = sample(lines.z, apex + w) - z;
        double length = Math.sqrt((ax * ax + az * az) * (bx * bx + bz * bz));
        return length > 0 ? Math.clamp(2.5 * (ax * bz - az * bx) / length, -1, 1) : 0;
    }

    private void bed(int row, int kind, double at, double w, double depth, double afterJoin, double slope, double bend) {
        double roll = rhythm.roll, pool = rhythm.pool;
        double riffle = w < 8 ? 1 : w < 21 ? 1 + roll : 2 + roll;
        double deep = w < 8 ? 2 + 2 * roll : w < 21 ? 4 + 3 * roll : 7 + 5 * roll;
        deep = switch (kind) {
            case RiverTypes.STEP_POOL -> w < 8 ? 2 + roll : 4 + 2 * roll;
            case RiverTypes.BEDROCK -> w < 8 ? 3 + roll : w < 21 ? 5 + 2 * roll : 7 + 3 * roll;
            case RiverTypes.BRAIDED -> 2 + roll;
            case RiverTypes.ANASTOMOSING -> w < 8 ? 2 + roll : 4 + 3 * roll;
            case RiverTypes.DESERT_GUEST -> w < 21 ? 2 + roll : 3 + 3 * roll;
            case RiverTypes.SNOW -> w < 14 ? 3 + 2 * roll : 4 + 2 * roll;
            case RiverTypes.KARST -> w < 8 ? 2 : 2 + roll;
            case RiverTypes.MOUTH -> Math.max(1, depth);
            default -> deep;
        };
        double target = riffle + (deep - riffle) * Planform.smooth((pool - 0.32) / 0.36);
        double room = afterJoin <= 2.5 ? Math.clamp((nextDrop - lastJoin - RiverSill.approach(w)) / (2.5 * w), 0, 1) : 0;
        double along = room > 0 ? afterJoin / room : Double.POSITIVE_INFINITY;
        boolean hole = along >= 0.5 && along <= 2.5;
        double scour = room * Planform.smooth(Math.min(along, 2.5 - along));
        target += scour * Math.max(0, depth * (1.4 + 0.3 * roll) - target);
        int reach = hole || pool >= 0.68 ? ColumnClass.PLACE_POOL
            : rhythm.rapid && pool < 0.45 ? ColumnClass.PLACE_STEP
            : pool < 0.32 ? ColumnClass.PLACE_RIFFLE : ColumnClass.PLACE_BED;
        if (kind == RiverTypes.WADI) {
            boolean pond = rhythm.roll > 0.62 && Math.abs(rhythm.phase - 0.5) * rhythm.period <= 3 + 4 * rhythm.roll;
            reach = pond ? ColumnClass.PLACE_POOL : ColumnClass.PLACE_DRY_BED;
            target = pond ? 1 + roll : w < 8 ? 1 + roll : 2 + 3 * roll;
        }
        if (outlet && at < w) {
            reach = ColumnClass.PLACE_RIFFLE;
            target = riffle;
        }
        double side = rhythm.side;
        if (w >= 8) side += Planform.smooth(Math.abs(bend) / 0.25) * (bend - side);
        double outside = -side * (0.25 + 0.4 * pool);
        outside += scour * (-spitSide * 0.6 - outside);
        // The round caps have no preferred side.
        outside *= Math.min(1, Math.min(at, arc[last] - at) / (w * 0.5));
        table.deepAt[row] = (byte) Math.round(127 * outside * Math.min(1, (w - 2) / 2));
        table.deepBy[row] = (byte) Math.clamp(Math.round((target - depth) / RiverTable.FINE_BLOCKS), -128, 127);
        table.reach[row] = (byte) reach;
        int grain = switch (kind) {
            case RiverTypes.STEP_POOL, RiverTypes.BEDROCK -> ColumnClass.GRAIN_ROCK;
            case RiverTypes.POOL_RIFFLE, RiverTypes.BRAIDED, RiverTypes.SNOW -> ColumnClass.GRAIN_COARSE_GRAVEL;
            case RiverTypes.KARST, RiverTypes.WADI -> ColumnClass.GRAIN_GRAVEL_SAND;
            case RiverTypes.ANASTOMOSING -> ColumnClass.GRAIN_MUD;
            case RiverTypes.MOUTH -> pool > 0.5 ? ColumnClass.GRAIN_MUD : ColumnClass.GRAIN_FINE_SAND;
            default -> slope >= 0.005 ? ColumnClass.GRAIN_GRAVEL_SAND : ColumnClass.GRAIN_FINE_SAND;
        };
        table.grain[row] = (byte) (grain | (int) Math.round(7 * rhythm.strength) << RiverTable.GRAIN_STRENGTH_SHIFT);
    }

    /** Only a locally steep bank can need the longer test. Skip starts whose window can no longer reach this row.
     * Stop at the first match and keep both cursors there until another bank needs them. */
    private boolean gentleWindow(int row) {
        if (row <= gentleThrough) return true;
        unchecked = Math.max(unchecked, row - WINDOW);
        while (unchecked <= row) {
            double at = (unchecked - firstRow) * (double) RiverTable.ROW_BLOCKS;
            double end = at + 128;
            if (end > arc[last]) return false;
            while (head + 1 < last && arc[head + 1] <= at) head++;
            while (tail + 1 < last && arc[tail + 1] < end) tail++;
            double from = lines.water[head] + portion(head, at) * ((double) lines.water[head + 1] - lines.water[head]);
            double to = lines.water[tail] + portion(tail, end) * ((double) lines.water[tail + 1] - lines.water[tail]);
            int start = unchecked++;
            if (from - to < 128 * 0.008) {
                gentleThrough = start + WINDOW;
                return true;
            }
        }
        return false;
    }

    /** Whether a bar of a straight reach comes out of the water here. */
    private boolean banks(int row, int kind, double w, double bend, double afterJoin, double slope, boolean cap) {
        double side = Math.abs(bend) >= 0.2 ? bend : rhythm.side;
        boolean rock = kind == RiverTypes.STEP_POOL || kind == RiverTypes.BEDROCK;
        boolean marsh = kind == RiverTypes.ANASTOMOSING || kind == RiverTypes.MOUTH;
        boolean slopeBank = rock || kind == RiverTypes.WADI || slope >= 0.025 || (table.types.type()[piece] & RiverTypes.GORGE) != 0;
        boolean spit = afterJoin < 1.5 && (table.types.type()[piece] & RiverTypes.GORGE) == 0;
        if (spit) side = spitSide;
        double roll = rhythm.roll;
        double beach = w < 8 ? 1 : w < 21 ? 2 + 4 * roll : 6 + 9 * roll;
        double bar = w < 10 ? 0 : w < 21 ? 2 + 2 * roll : 4 + 5 * roll;
        double sharp = Math.abs(bend);
        double shallow = w < 8 ? (sharp >= 0.7 ? 1 : 0)
            : Math.max(beach * sharp, bar * rhythm.pool * Math.abs(side));
        if (kind == RiverTypes.BRAIDED || kind == RiverTypes.DESERT_GUEST) shallow = Math.max(shallow, bar * (0.5 + 0.5 * rhythm.pool));
        if (slopeBank || kind == RiverTypes.ANASTOMOSING || kind == RiverTypes.KARST) shallow = 0;
        if (spit) {
            // Leave the tributary mouth open. The gravel widens quickly below it and trails away downstream.
            double along = (afterJoin - 0.15) * w;
            double length = w < 8 ? 6 : w < 21 ? 9 : 16;
            double tip = Planform.smooth(Math.min(along / (length * 0.3), (length - along) / (length * 0.6)));
            shallow = Math.min(w - 2, RiverSection.limit(w) * tip);
        }
        if (!spit) shallow = Math.min(w - 2, shallow * (0.5 + 0.5 * rhythm.strength));
        int fine = Math.clamp(Math.round(shallow / RiverTable.FINE_BLOCKS), 0, 255);
        if (side > 0) table.barRight[row] = (byte) fine;
        else table.barLeft[row] = (byte) fine;
        int cause = switch (kind) {
            case RiverTypes.STEP_POOL, RiverTypes.BEDROCK, RiverTypes.SNOW, RiverTypes.KARST -> RiverTable.CAUSE_ROCK;
            case RiverTypes.ANASTOMOSING -> RiverTable.CAUSE_ROOTS;
            case RiverTypes.DESERT_GUEST -> RiverTable.CAUSE_WATERING_PLACE;
            case RiverTypes.WADI, RiverTypes.BRAIDED -> RiverTable.CAUSE_SLUMP;
            default -> rhythm.mark;
        };
        int outer = rhythm.inGroup ? cause : RiverTable.CAUSE_NONE;
        // Between bends the bars change sides with the pools. Some cycles stay a shoal. An island sinks the bar of its cycle.
        boolean exposed = sharp >= 0.25 || RiverIslands.single(kind) && rhythm.shape >= SHOAL_SHARE;
        boolean inside = !cap && exposed && fine * RiverTable.FINE_BLOCKS >= RiverIslands.BAR_BLOCKS;
        int inner = spit ? RiverTable.CAUSE_SPIT : inside ? RiverTable.CAUSE_BAR : RiverTable.CAUSE_NONE;
        table.causes[row] = (byte) (side > 0 ? outer | inner << RiverTable.CAUSE_RIGHT_SHIFT
            : inner | outer << RiverTable.CAUSE_RIGHT_SHIFT);
        int high = slopeBank ? RiverTable.BANK_AS_GROUND : marsh || outer == RiverTable.CAUSE_WATERING_PLACE ? 0 : 8;
        if (shortRims && high == 8 && !cap && row - rimStart >= rimLength && (slope < 0.008 || gentleWindow(row))) high = RiverTable.SHORT_BANK;
        int low = slopeBank && !spit ? RiverTable.BANK_AS_GROUND : 0;
        if (cap) high = low;
        table.bankLeft[row] = (byte) (side > 0 ? high : low);
        table.bankRight[row] = (byte) (side > 0 ? low : high);
        if (kind == RiverTypes.MEANDERING) table.scroll[row] = (byte) Math.round(127 * bend * rhythm.strength);
        return !spit && inside && sharp < 0.25;
    }

    private void islands(int row, int kind, double at, double w, double slope, double afterJoin, boolean middle, boolean sideBar,
                         double bend) {
        if (w < RiverKinds.BAND_LEAST_WIDTH_BLOCKS || slope >= 0.025 || afterJoin < 1.5
            || (table.types.type()[piece] & RiverTypes.GORGE) != 0 || outlet && at <= LakeOutletSill.RUN) return;
        boolean branches = kind == RiverTypes.BRAIDED || kind == RiverTypes.ANASTOMOSING;
        if (!branches && (w < 18 || !RiverIslands.single(kind))) return;
        if (Math.abs(rhythm.phase - 0.5) > 0.32 + 0.09 * rhythm.shape) return;
        deposits.include(row, chord, kind, w, slope, rhythm, branches || middle, sideBar, bend);
    }
}
