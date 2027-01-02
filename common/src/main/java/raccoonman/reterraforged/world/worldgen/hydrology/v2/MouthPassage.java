package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.DeltaColumns.*;

/** The connected passage after the shore and cut decisions. No proposed shoulder participates in this search. */
final class MouthPassage {
    private static final byte DRY = 1, KEEP = 2, HIGH = 3, WET = 4, BAY = 5, SEA = 6, SHALLOW = 7;
    private static final int BAY_AREA = 400;
    private final HydrologyInput in;
    private final FluvialReader reader;
    private final DeltaMouths mouths;
    private final Q4PlacementGate.RillIndex kept;
    private final Builder columns;
    private final BlockSample sample = new BlockSample();
    private final int stream, end, x, z, side, middle, radius, reach;
    private final double width, span;
    private final MouthBanks banks;
    private final MouthBed bed;
    /** Blocks from the sea to the end of the river, and those over which the shoulders open. */
    private double exitArc = -1, run;
    private double continuation;
    private boolean direct;
    private final byte[] kind;
    private final int[] parent, queue;
    private final short[] proposed;
    private int tail;

    double outletDistance() { return exitArc; }
    int wetColumns() { return tail; }

    static double opening(double width, double flare) {
        return width * (flare - 1) * MouthFans.smooth((width - 6) / 2) * MouthFans.smooth((40 - width * flare) / 5);
    }

    private static int radius(double width, double span) {
        // Read a half-span beyond the last permitted cut, plus the disk and its eight neighbours.
        return (int) Math.ceil(Math.max(3.5 * span, 3 * width) + span) + 3;
    }

    static long bytes(double width, double span, HeapRegions regions) {
        long edge = 2L * radius(width, span) + 1;
        long n = edge * edge, cells = Math.ceilDiv(edge, CELL) + 1;
        long knots = Math.ceilDiv(n, knotStep(width)) + 1;
        return 4096 + MouthBanks.BYTES + MouthBed.BYTES + regions.array(n) + 2 * regions.array(4 * n) + regions.array(2 * n)
            + 2 * regions.array(8 * knots)
            + cells * cells * (AdaptiveLeaves.arrayBytes(2L * COLUMNS) + 96);
    }

    MouthPassage(HydrologyInput in, FluvialReader reader, DeltaMouths mouths, Q4PlacementGate.RillIndex kept,
                 Builder columns, int stream, double width) {
        this.in = in;
        this.reader = reader;
        this.mouths = mouths;
        this.kept = kept;
        this.columns = columns;
        this.stream = stream;
        this.width = width;
        banks = reader.rp.softWaters ? new MouthBanks(reader, stream, width) : null;
        bed = banks == null ? null : new MouthBed();
        span = width * in.network.mouthFlare;
        end = reader.v.start[stream + 1] - 1;
        x = Math.round(reader.v.x[end]);
        z = Math.round(reader.v.z[end]);
        radius = radius(width, span);
        reach = (int) Math.ceil(3.5 * span);
        side = radius * 2 + 1;
        middle = radius * side + radius;
        kind = new byte[side * side];
        parent = new int[kind.length];
        queue = new int[kind.length];
        proposed = new short[kind.length];
    }

    private int dx(int at) { return at % side - radius; }
    private int dz(int at) { return at / side - radius; }

    private int node(int bx, int bz) {
        int i = (int) Math.round((bx - in.originX) / in.spacing), j = (int) Math.round((bz - in.originZ) / in.spacing);
        return i < 0 || j < 0 || i >= in.width || j >= in.height ? -1 : j * in.width + i;
    }

    private byte read(int at) {
        if (kind[at] != 0) return kind[at];
        int bx = x + dx(at), bz = z + dz(at);
        byte state = classify(bx, bz);
        // The mouth label covers even empty columns of its cell. Follow existing water without cutting it.
        if (banks != null && (state == DRY || state == SHALLOW) && columns.foreign(bx, bz, x, z, stream)) {
            state = state == DRY ? KEEP : SEA;
        }
        kind[at] = state;
        return kind[at];
    }

    private byte classify(int bx, int bz) {
        int n = node(bx, bz);
        if (n < 0) return KEEP;
        boolean offshore = in.owned[n] == 0;
        double base;
        if (in.blockBase == null) base = MouthPlan.base(in, bx, bz);
        else if (offshore && in.blockBase.source() instanceof RiverDeltas.SeaFloor sea) base = sea.seaHeight(bx, bz);
        else base = in.blockBase.source().height(bx, bz);
        if (!Double.isFinite(base)) return KEEP;
        reader.sampleForPlacement(bx, bz, base, sample);
        if (higher(sample.water, in.seaLevel, reader.rp)) return HIGH;
        if (offshore && (in.nodeKind[n] != HydrologyInput.OCEAN && in.nodeKind[n] != HydrologyInput.UNOWNED_LAND
                || !mouths.owns(n))) return KEEP;
        if (kept.touches(bx, bz) || sample.lake >= 0 || sample.relict >= 0 || sample.entrenched >= 0
                || sample.cliffBand || sample.stream >= 0 && sample.stream != stream) return KEEP;
        short code = columns.at(bx, bz);
        int type = DeltaColumns.kind(code);
        if (type == ARM || type == OPEN) return WET;
        if (type == LAND) return aboveSea(code) < 0 ? WET : KEEP;
        if (sample.owned && Double.isFinite(sample.water)) {
            if (sample.landform == BlockSample.CHANNEL) return WET;
            if (sample.landform != BlockSample.SEA) return KEEP;
            if (!mouths.ocean().get(n)) return BAY;
            return sample.exactColumn == null && sample.height > in.seaLevel - 1.5 ? SHALLOW : SEA;
        }
        if (!sample.owned && base < in.seaLevel) {
            if (!mouths.ocean().get(n)) return BAY;
            return base > in.seaLevel - 1.5 ? SHALLOW : SEA;
        }
        if (offshore && in.nodeKind[n] != HydrologyInput.OCEAN
                || sample.exactColumn != null || ColumnClass.place(sample.columnClass) == ColumnClass.PLACE_BAR) return KEEP;
        return (sample.owned ? sample.height : base) <= in.seaLevel + 3 ? DRY : KEEP;
    }

    private void visit(int i, int from) {
        if (parent[i] != 0) return;
        int a = dx(i), b = dz(i);
        if (a * a + b * b > reach * reach || read(i) < WET) return;
        parent[i] = from;
        queue[tail++] = i;
    }

    private boolean clear(int at) {
        double square = span * span / 36;
        int n = (int) Math.floor(span / 6);
        for (int j = -n; j <= n; j++) {
            for (int i = -n; i <= n; i++) {
                if (i * i + j * j <= square && read(at + j * side + i) < WET) return false;
            }
        }
        return true;
    }

    private int outlet() {
        visit(middle, middle);
        int first = -1, bay = -1, area = 0;
        for (int i = 0; i < tail; i++) {
            int at = queue[i];
            if (kind[at] >= SEA) {
                if (first < 0) first = at;
                if (clear(at)) return at;
            } else if (kind[at] == BAY) {
                // Only the shoulders can use a bay. Count actual sea-level columns
                // reached from the lip, excluding both the river and our own arms.
                if (bay < 0 && clear(at)) bay = at;
                area++;
            }
            // A long inlet can reach the area threshold before the first disk fits.
            if (area >= BAY_AREA && (first >= 0 || bay >= 0)) return first >= 0 ? first : bay;
            visit(at - 1, at);
            visit(at + 1, at);
            visit(at - side, at);
            visit(at + side, at);
        }
        return first;
    }

    int widen() {
        double extra = opening(width, in.network.mouthFlare);
        if (extra <= 0) return 0;
        int exit = outlet();
        if (exit < 0) return 0;
        exitArc = Math.hypot(dx(exit), dz(exit));
        run = 3 * width;
        if (banks != null) {
            // The shoulders are the work of the tide. They begin where the river has come down to the sea, and then open less.
            run = Math.clamp(exitArc + MouthPlan.tidal(reader, stream, reader.arcAt[end], run), MouthPlan.TIDE_STEP, run);
            extra *= run / (3 * width);
        }
        // A bay suffices for a shoulder. Only a path to open water carries
        // the bed out along the final chord, a third of a width into the sea.
        if (banks != null && kind[exit] >= SEA && !columns.traced(x, z)) {
            continuation = Math.max(span, reader.v.width[end]) / 3;
        }
        double drift = MouthPlan.drift(x, z, in.network.seed);
        double way = passage(exit, extra, drift);
        double heading = DeltaMouths.heading(reader.v, stream, 1.5 * width);
        double cosine = dx(exit) * StrictMath.cos(heading) + dz(exit) * StrictMath.sin(heading);
        boolean turn = direct && banks != null && exitArc >= .5 * width && exitArc <= 2.5 * width
            && cosine < .8 * exitArc && cosine > -.5 * exitArc && !columns.traced(x, z);
        ChannelVectors v = reader.v;
        double px = 0, pz = 0;
        for (int q = end - 1; q >= v.start[stream] && way < run; q--) {
            double bx = (double) v.x[q] - x, bz = (double) v.z[q] - z;
            way = chord(px, pz, bx, bz, way, extra, drift);
            px = bx;
            pz = bz;
        }
        // Seed only from the original wet path. Add a shoulder from its wet neighbour outwards.
        int before = tail;
        for (int i = 0; i < tail; i++) {
            int p = queue[i];
            attach(p - 1);
            attach(p + 1);
            attach(p - side);
            attach(p + side);
        }
        if (turn) bend(new MouthTurn(heading, dx(exit), dz(exit), width, extra, banks, bed));
        return tail - before;
    }

    private static int knotStep(double width) { return Math.max(2, (int) Math.round(width / 3)); }

    private void bend(MouthTurn turn) {
        // The flood stops when it finds the neck. Its queue need not include
        // the whole outer bank drawn by the shore plan.
        int n = (int) Math.ceil(2.5 * width);
        for (int j = -n; j <= n; j++) {
            for (int i = -n; i <= n; i++) {
                int bx = x + i, bz = z + j;
                short code = columns.at(bx, bz);
                if (DeltaColumns.kind(code) != ARM || !columns.belongs(bx, bz, x, z)
                        || columns.foreign(bx, bz, x, z, stream)) continue;
                short changed = turn.floor(bx, bz, i, j, reader.v.depth[end], -aboveSea(code), true);
                if (changed != 0) columns.turn(bx, bz, changed, x, z, width, span);
            }
        }
        for (int i = 0; i < tail; i++) {
            int at = queue[i], bx = x + dx(at), bz = z + dz(at);
            if (kind[at] != WET || columns.at(bx, bz) != 0 || in.owned[node(bx, bz)] == 0
                    || columns.foreign(bx, bz, x, z, stream)) continue;
            double base = in.blockBase == null ? MouthPlan.base(in, bx, bz) : in.blockBase.source().height(bx, bz);
            reader.sampleForPlacement(bx, bz, base, sample);
            if (sample.landform != BlockSample.CHANNEL || sample.stream != stream || sample.exactColumn != null) continue;
            short changed = turn.floor(bx, bz, dx(at), dz(at), reader.v.depth[end], in.seaLevel - sample.height, false);
            if (changed != 0) columns.turn(bx, bz, changed, x, z, width, span);
        }
    }

    private double passage(int exit, double extra, double drift) {
        if (exit == middle) return 0;
        // A four-sided flood can turn through a square corner even in open water.
        int a = dx(exit), b = dz(exit);
        int samples = 2 * Math.max(Math.abs(a), Math.abs(b));
        boolean straight = true;
        for (int i = 1; i < samples; i++) {
            double t = (double) i / samples;
            if (read(middle + (int) Math.round(a * t) + side * (int) Math.round(b * t)) < WET) {
                straight = false;
                break;
            }
        }
        direct = straight;
        if (straight) return chord(a, b, 0, 0, 0, extra, drift);

        int steps = 0;
        for (int at = exit; at != middle; at = parent[at]) steps++;
        int chords = Math.ceilDiv(steps, knotStep(width));
        double[] px = new double[chords + 1], pz = new double[chords + 1];
        for (int k = 0, at = exit, walked = 0; k < chords; k++) {
            int stop = (int) Math.round(k * (double) steps / chords);
            for (; walked < stop; walked++) at = parent[at];
            px[k] = dx(at);
            pz[k] = dz(at);
        }
        MouthCut.smooth(px);
        MouthCut.smooth(pz);
        double way = 0;
        for (int k = 0; k < chords; k++) {
            way = chord(px[k], pz[k], px[k + 1], pz[k + 1], way, extra, drift);
        }
        return way;
    }

    private double chord(double ax, double az, double bx, double bz, double way, double extra, double drift) {
        double dx = ax - bx, dz = az - bz, length = Math.sqrt(dx * dx + dz * dz);
        if (length == 0) return way;
        dx /= length;
        dz /= length;
        if (way == 0 && continuation > 0) {
            int steps = (int) Math.ceil(continuation / .75);
            for (int k = 1; k <= steps; k++) {
                double d = k * continuation / steps;
                station(ax + dx * d, az + dz * d, dx, dz, -d, extra, drift);
            }
        }
        int steps = (int) Math.ceil(length / .75);
        for (int k = 0; k < steps; k++) {
            double d = k * length / steps;
            station(ax - dx * d, az - dz * d, dx, dz, way + d, extra, drift);
        }
        return way + length;
    }

    private void station(double ax, double az, double dx, double dz, double distance, double extra, double drift) {
        double room = banks == null ? 0 : RiverEdges.amplitude(width);
        int n = (int) Math.ceil(.5 * (width + extra) + 2 * room) + 1;
        double range = continuation > 0 ? Math.max(3 * span, exitArc + continuation) : 3 * span;
        double core = continuation / 2 + 1;
        for (int j = -4 * n; j <= 4 * n; j++) {
            double bx = ax - dz * j * .25, bz = az + dx * j * .25;
            if (bx * bx + bz * bz > range * range) continue;
            int at = middle + (int) Math.round(bx) + side * (int) Math.round(bz);
            double rx = dx(at) - ax, rz = dz(at) - az;
            double back = distance - (rx * dx + rz * dz);
            if (back < -continuation) continue;
            double u = back / run, opening = MouthFans.smooth(1 - u), radius = .5 * (width + extra * opening);
            // A long tidal inlet can pinch at the river end, upstream of the flare.
            // Keep the wet route there and take only enough shoulder for the throat.
            if (back > run) radius -= (.5 * width - (width / 6 + 1)) * MouthFans.smooth(u - 1);
            // Turn over the whole flare. At its steepest the swing adds at most a fifth
            // to the bank's outward slope, keeping an oblique shore off the diagonal.
            double shift = Math.copySign(.2 * extra, drift) * opening * (1 - opening) * (1 - 2 * opening);
            double signed = rz * dx - rx * dz - shift;
            if (banks != null) radius += opening * banks.swing(signed > 0, exitArc - back);
            if (continuation > 0 && back <= exitArc) {
                radius = core + Math.max(0, radius - core) * MouthFans.smooth(1 + back / continuation);
            }
            double offset = Math.abs(signed);
            if (offset >= radius) continue;
            byte state = read(at);
            if (continuation > 0 && state == SHALLOW && offset < core && back <= exitArc) {
                columns.extend(x + dx(at), z + dz(at), encode(OPEN, -1.5), x, z);
                kind[at] = SEA;
            }
            if (state >= WET && parent[at] == 0 && j == 0) {
                parent[at] = at;
                queue[tail++] = at;
            }
            if (state != DRY) continue;
            double blend = MouthFans.smooth((radius - offset) / Math.max(1, radius - .5 * width));
            double depth = 1 + blend * Math.max(0, reader.v.depth[end] - 1);
            if (bed != null) depth = bed.depth(x + dx(at), z + dz(at), signed, radius, reader.v.depth[end], 1,
                banks.wall(signed > 0, exitArc - back));
            if (continuation > 0 && offset < core && back <= exitArc) depth = Math.max(1.5, depth);
            proposed[at] = encode(ARM, -depth);
        }
    }

    private void attach(int i) {
        if (proposed[i] == 0) return;
        for (int j = -side; j <= side; j += side) {
            for (int k = -1; k <= 1; k++) if (read(i + j + k) == HIGH) return;
        }
        int bx = x + dx(i), bz = z + dz(i);
        columns.shoulder(bx, bz, proposed[i], x, z, width, span);
        proposed[i] = 0;
        queue[tail++] = i;
    }
}
