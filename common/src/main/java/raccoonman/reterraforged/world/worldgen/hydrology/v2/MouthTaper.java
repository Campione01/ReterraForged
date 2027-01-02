package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/** Lengths in blocks back from blind ends. Inspect the mouth before either bank retreats. */
final class MouthTaper {
    private MouthTaper() {}

    static void require(ChannelVectors v, float[] lengths) {
        if (lengths.length != v.streamCount) throw new IllegalArgumentException("terminal length count");
        for (int s = 0; s < lengths.length; s++) {
            float length = lengths[s];
            if (length == 0) continue;
            if (!(length > 0) || v.end[s] != ChannelVectors.END_OCEAN
                    || v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE
                    || v.start[s + 1] - v.start[s] < 2 || length > (float) run(v, s)) {
                throw new IllegalArgumentException("invalid river taper " + s);
            }
        }
    }

    private static double run(ChannelVectors v, int s) {
        double width = v.width[v.start[s + 1] - 1];
        return Math.max(8, width * (1.5 + MouthFans.smooth((width - 16) / 64)));
    }

    // RiverEdges.read takes the original arc even when the bank moves. All consumers use this same fraction.
    static double fraction(FluvialReader reader, int stream, double arc) {
        var v = reader.v;
        if (!reader.rp.softWaters || v.tapers == null || v.tapers[stream] == 0) return 0;
        double back = reader.arcAt[v.start[stream + 1] - 1] - arc;
        return MouthFans.smooth(1 - back / v.tapers[stream]);
    }

    // Hand the incoming ripples to the taper's own wave window and warp.
    // Keep both the value and tangent at the join.
    static double entry(double progress) {
        return Planform.smooth(4 * progress);
    }

    // Beside the last tributary two equally near chords can be many rows
    // apart. Project the approach to one common tangent, retaining distance
    // to the actual channel and the original station on its centreline.
    static double station(FluvialReader r, int s, double origin, double span, double arc, double offset, double x, double z) {
        double gap = Math.abs(arc - origin);
        if (gap >= span || Math.abs(offset) <= 1) return arc;
        var v = r.v;
        double from = Math.max(0, origin - .5 * span), to = origin + .5 * span;
        int a = RiverEdges.segment(r, s, from), b = RiverEdges.segment(r, s, to);
        int mid = RiverEdges.segment(r, s, origin);
        double f = RiverEdges.fraction(r, a, from), g = RiverEdges.fraction(r, b, to);
        double t = RiverEdges.fraction(r, mid, origin);
        double dx = position(v.x, b, g) - position(v.x, a, f);
        double dz = position(v.z, b, g) - position(v.z, a, f);
        double length = Math.hypot(dx, dz);
        if (length == 0) return arc;
        double u = ((x - position(v.x, mid, t)) * dx + (z - position(v.z, mid, t)) * dz) / length;
        // Slow the bank past the handover. A swing of one block per block
        // there can align a diagonal shore with a whole row of columns.
        double side = Planform.smooth(2 * Math.abs(offset) / span);
        u *= 1 - .65 * side * Planform.smooth(1 - 2 * Math.abs(u) / span);
        double share = Planform.smooth(2 * (1 - gap / span)) * Planform.smooth((Math.abs(offset) - 1) / 4);
        return Math.clamp(arc + share * (origin + u - arc), 0, r.arcAt[v.start[s + 1] - 1]);
    }

    private static double position(float[] a, int q, double t) {
        return a[q] + t * ((double) a[q + 1] - a[q]);
    }

    static double halfWidth(FluvialReader reader, double half, double fraction, double wave) {
        // Retreat towards a three- to four-block tip without widening a narrower brook.
        double end = Math.max(1.75 + 0.25 * wave, reader.rp.minHalfWidth);
        if (fraction <= 0 || half <= end) return half;
        return end + (half - end) * (1 - fraction);
    }

    // One bend of the axis, then an independent long wave on each shore.
    // Both spend only the width still available above the tip.
    static double bend(int key, double f) {
        // Radius already contributes (1 - f). Centre the bend on the
        // middle of the taper instead of pushing it into the upstream bank.
        return ((key & 1) == 0 ? 3.3 : -3.3) * f * f * (1 - f);
    }

    static double swing(int key, double progress, boolean right) {
        double phase = ((right ? key : key >>> 8) & 255) / 256.0 + (right ? .25 : 0);
        return .30 * StrictMath.sin(2 * Math.PI * (phase + progress * (right ? 1.65 : 1.95)));
    }

    static double bank(FluvialReader r, RiverEdges edges, boolean right, int key, double origin, double run,
                       double along, double share) {
        double bank = right ? edges.right() : -edges.left();
        if (along == 0) return bank;
        double progress = along / run, f = Planform.smooth(progress);
        double half = edges.taperRadius();
        double width = Math.clamp(2 * halfWidth(r, half, f, 0), 8, 32);
        double wave = RiverEdges.swing(right, origin + 1.2 * along, key, width);
        double tip = halfWidth(r, half, 1, wave / RiverEdges.amplitude(width));
        double radius = tip + (half - tip) * (1 - f);
        double shift = swing(key, progress, right) + (right ? 1 : -1) * bend(key, f);
        // Keep the displacement and bed foot of the incoming grade. Trade
        // them for the narrower channel's own waves over one parent width.
        double turn = (radius - tip) * shift * Planform.smooth(1.35 * f);
        double ripple = wave * Planform.smooth((run - along) / 7);
        return Math.max(Math.min(1.5, half), radius + turn + (1 - share) * (bank - half) + share * ripple);
    }

    // Scale the deepest point before shaping its walls, including the two local bank waves.
    static double depth(double depth, double original, double narrowed) {
        return Math.min(depth, Math.max(1, depth * narrowed / original));
    }

    static float[] survey(HydrologyInput in, FluvialReader r, DeltaColumns.Builder columns, Q4PlacementGate.RillIndex kept,
                          BitSet pending, RiverDeltas.Account account) {
        if (pending.isEmpty()) return null;
        var v = r.v;
        var regions = ErosionSolver.regions(in.control);
        long retained = kept.bytes() + columns.bytes();
        account.take(retained);
        var clear = new float[v.streamCount];
        for (int s = pending.nextSetBit(0); s >= 0; s = pending.nextSetBit(s + 1)) clear[s] = (float) free(r, s);
        for (int s = 0; s < v.streamCount; s++) {
            int receiver = v.receiving[s];
            if (receiver < 0 || clear[receiver] <= 0) continue;
            protect(r, clear, receiver, v.start[s]);
            protect(r, clear, receiver, v.start[s + 1] - 1);
        }
        boolean any = false;
        for (int s = pending.nextSetBit(0); s >= 0; s = pending.nextSetBit(s + 1)) {
            if (clear[s] < 1) {
                clear[s] = 0;
                continue;
            }
            in.control.check();
            int end = v.start[s + 1] - 1;
            int radius = (int) Math.ceil(.5 * v.width[end]) + 3;
            long side = 2L * radius + 1;
            account.take(retained + regions.array(side * side) + regions.array(Integer.BYTES * side * side)
                + 4096 + FluvialReader.PointDetail.SAMPLE_BYTES + MouthWater.bytes(v.width[end], regions));
            if (new Rim(in, r, columns, kept, s, radius).closed()) any = true;
            else clear[s] = 0;
        }
        return any ? clear : null;
    }

    private static void protect(FluvialReader r, float[] clear, int parent, int vertex) {
        int pin = RiverJoin.contact(r.v, parent, vertex);
        if (pin < 0) return;
        double distance = r.arcAt[r.v.start[parent + 1] - 1] - r.arcAt[pin];
        clear[parent] = (float) Math.max(0, Math.min(clear[parent], distance - 16));
    }

    private static double free(FluvialReader reader, int stream) {
        var v = reader.v;
        int last = v.start[stream + 1] - 1;
        double length = reader.arcAt[last];
        double free = Math.min(run(v, stream), length);
        var table = v.table;
        if (table == null) return free;
        int first = table.start[stream];
        var fronts = reader.rp.riffleFronts ? reader.fronts(stream) : null;
        for (int i = table.start[stream + 1] - 1; i >= first; i--) {
            double gap = length - (i - first) * (double) RiverTable.ROW_BLOCKS;
            if (gap > free + RiverTable.ROW_BLOCKS) break;
            // A bank bar stays on the old shore as the tip retreats past it.
            if (table.islandHalf[i] != 0 || table.island2Half != null && table.island2Half[i] != 0
                    || table.reach[i] == ColumnClass.PLACE_STEP
                    || fronts != null && fronts[i] > 0) {
                return Math.max(0, Math.min(free, gap - RiverTable.ROW_BLOCKS));
            }
        }
        return free;
    }

    private static final class Rim {
        private final HydrologyInput in;
        private final FluvialReader reader;
        private final DeltaColumns.Builder columns;
        private final Q4PlacementGate.RillIndex kept;
        private final BlockSample sample = new BlockSample();
        private final int stream, left, top, side;
        private final double dx, dz, throat;
        private final byte[] seen;
        private final int[] queue;
        /** Tells a puddle at the tip from water that takes the river up. Null for a brook, which any water holds open. */
        private final MouthWater standing;
        private int tail;

        Rim(HydrologyInput in, FluvialReader reader, DeltaColumns.Builder columns, Q4PlacementGate.RillIndex kept,
            int stream, int radius) {
            this.in = in;
            this.reader = reader;
            this.columns = columns;
            this.kept = kept;
            this.stream = stream;
            int end = reader.v.start[stream + 1] - 1;
            double width = reader.v.width[end];
            double heading = DeltaMouths.heading(reader.v, stream, width);
            dx = StrictMath.cos(heading);
            dz = StrictMath.sin(heading);
            throat = Math.max(1.5, width / 6);
            left = Math.round(reader.v.x[end]) - radius;
            top = Math.round(reader.v.z[end]) - radius;
            side = 2 * radius + 1;
            seen = new byte[side * side];
            queue = new int[seen.length];
            standing = width >= MouthPlan.ESTUARY ? new MouthWater(in, reader, columns, stream, width, null) : null;
        }

        boolean closed() {
            if (!visit(seen.length / 2) || tail == 0) return false;
            for (int i = 0; i < tail; i++) {
                int p = queue[i];
                if (!visit(p - 1) || !visit(p + 1) || !visit(p - side) || !visit(p + side)) return false;
            }
            return true;
        }

        private boolean visit(int at) {
            if (seen[at] != 0) return true;
            seen[at] = 1;
            int i = at % side, j = at / side;
            // Only the downstream third of the cap can carry the tip on. A pond next to
            // the bank, even one touching the flank, must not hold the whole river open.
            int u = i - side / 2, v = j - side / 2;
            if (u * dx + v * dz < 0 || Math.abs(v * dx - u * dz) > throat) return true;
            if (i == 0 || j == 0 || i == side - 1 || j == side - 1) return false;
            int x = left + i, z = top + j;
            if (kept.touches(x, z)) return false;
            short code = columns.at(x, z);
            if (code != 0 && !DeltaColumns.flat(DeltaColumns.kind(code))) {
                return DeltaColumns.kind(code) == DeltaColumns.LAND && DeltaColumns.aboveSea(code) >= 0;
            }
            double base = in.blockBase == null ? MouthPlan.base(in, x, z) : in.blockBase.source().height(x, z);
            if (!Double.isFinite(base)) return false;
            reader.sampleForPlacement(x, z, base, sample);
            if (!sample.owned) return base >= in.seaLevel || puddle(x, z);
            if (sample.lake >= 0 || sample.relict >= 0 || sample.atLake()) return false;
            if (!Double.isFinite(sample.water)) return true;
            if (sample.landform == BlockSample.SEA && sample.exactColumn == null && puddle(x, z)) return true;
            if (sample.landform != BlockSample.CHANNEL || sample.stream != stream || sample.exactColumn != null) return false;
            queue[tail++] = at;
            return true;
        }

        private boolean puddle(int x, int z) { return standing != null && !standing.receives(x, z, false); }
    }
}
