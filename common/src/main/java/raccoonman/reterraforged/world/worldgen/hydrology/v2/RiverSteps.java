package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/** Spend the fall between fixed stations on the shallows, first of all where the river crosses from one bend into the next. */
final class RiverSteps {
    private static final String PART = "river-steps";
    // Only whole blocks show. Banks, swamps and the coast read the height within the block, so below a step the old profile goes on.
    private static final double WITHIN_BLOCK = 0.9;
    private final Stream s;
    private final double[] arc, lead, leave;
    private final BitSet pins;
    private final int seed;
    private final boolean outlet;
    private final double half;
    private final double[] lip, foot, upper, low;
    private final ErosionState ground;
    private final Counts counts;
    private FallGrade cliffs;
    private int count;

    private static final class Counts {
        int pairs, triples, singles;
        int joins, drops, rises;
        int plunges, highest;
        final int[] hard = new int[6];
    }

    private RiverSteps(ChannelNetwork net, Stream s, CourseRules rules, BitSet pins, ErosionState ground, Counts counts) {
        this.s = s;
        this.ground = ground;
        this.counts = counts;
        this.pins = pins;
        this.seed = net.params.seed;
        half = rules.minHalfWidth;
        outlet = net.reaches.get(s.reaches[0]).fromLake >= 0;
        if (outlet) {
            int sill = 0;
            while (sill < s.mouthVertex && s.water[sill + 1] == s.water[0]) sill++;
            pins.set(sill);
        }
        arc = ChannelNetwork.arc(ChannelNetwork.profile(s));
        lead = new double[arc.length];
        leave = new double[arc.length];
        int steps = Math.max(0, top(s.water[0]) - top(s.water[s.mouthVertex]));
        lip = new double[steps];
        foot = new double[steps];
        upper = new double[steps];
        low = new double[steps];
    }

    /** @param land the finished ground that the courses were drawn on */
    static void grade(ChannelNetwork net, ErosionState state, CourseLine.Ground land, CourseRules rules, SolveControl control) {
        OutletPool.heads(net, state);
        int n = net.streams.size();
        long bytes = 2048L + 160L * n;
        double longest = 0;
        long highest = 0;
        for (Stream s : net.streams) {
            longest = Math.max(longest, s.length);
            highest = Math.max(highest, top(s.water[0]) - top(s.water[s.mouthVertex]));
        }
        bytes += RiverCrossings.bytes(longest) + CalmDrops.bytes(longest, highest);
        for (Stream s : net.streams) {
            int steps = Math.max(0, top(s.water[0]) - top(s.water[s.mouthVertex]));
            bytes += 104L * s.x.length + 160L * steps + 1024;
            if (state.tallFalls) bytes += FallGrade.bytes(s.x.length, steps);
            bytes += 64L + (long) Math.ceil(s.length / (8 * RiverTable.ROW_BLOCKS));
        }
        var lease = control.riverLease();
        lease.reserveRequired(PART, bytes);
        try {
            Counts totals = new Counts();
            boolean metrics = Boolean.getBoolean("rtf.fluvial.memoryMetrics");
            long start = EvolutionMetrics.threadCpu();
            // Its scratch is gone before the rivers need theirs.
            OutletPool.fill(net, land, rules, state.lakeStrip, control);
            var fixed = new BitSet[n];
            var moved = new int[n][];
            var runs = new RiverSteps[n];
            for (int k = 0; k < n; k++) {
                Stream s = net.streams.get(k);
                fixed[k] = new BitSet(s.x.length);
                fixed[k].set(0);
                fixed[k].set(s.mouthVertex);
                runs[k] = new RiverSteps(net, s, rules, fixed[k], state, totals);
            }
            for (var run : runs) if (run.s.receivingStream >= 0) {
                var receiver = runs[run.s.receivingStream];
                if (run.s.joinStation >= 0) run.contact(receiver);
                if (run.s.forkStation >= 0) receiver.pins.set(run.s.forkStation);
            }
            for (var arm : net.relicts) if (arm.joinVertex >= 0 && arm.kind == Planform.OPEN_BRANCH) {
                fixed[arm.stream].set(arm.joinVertex);
            }
            for (int k = 0; k < n; k++) {
                control.check();
                var run = runs[k];
                if (metrics) run.describe(k);
                run.plan(state.tallFalls);
                run.s.snowPools = SnowPools.shape(net, state, run.s, run.arc, run.pins, run.lip, run.foot, run.count, run.seed);
                moved[k] = run.merge();
                run.settle(moved[k]);
            }
            for (Stream s : net.streams) if (s.receivingStream >= 0) {
                int[] indices = moved[s.receivingStream];
                if (indices == null) continue;
                if (s.joinStation >= 0) s.joinStation = indices[s.joinStation];
                if (s.forkStation >= 0) s.forkStation = indices[s.forkStation];
            }
            for (var arm : net.relicts) if (arm.kind == Planform.OPEN_BRANCH && arm.joinVertex >= 0 && moved[arm.stream] != null) {
                arm.joinVertex = moved[arm.stream][arm.joinVertex];
            }
            if (metrics) System.err.println("RTF_FALLS hardByHeight=" + Arrays.toString(totals.hard)
                + " plunges=" + totals.plunges + " highest=" + totals.highest
                + " softPairs=" + totals.pairs + " softTriples=" + totals.triples + " isolated=" + totals.singles
                + " joins=" + totals.joins + " beforeDrops=" + totals.drops + " beforeRises=" + totals.rises
                + " cpuMs=" + (EvolutionMetrics.threadCpu() - start) / 1e6 + " bytes=" + bytes);
        } finally {
            lease.releaseReserved(PART, bytes);
        }
    }

    /** The block of water at a level. */
    static int top(double y) { return (int) Math.floor((float) y); }

    // The fixed vertex can be far inside the shared band. Keep the two approaches level through
    // the first touching faces, including the block between centres and the chord thinning margin.
    private void contact(RiverSteps trunk) {
        Stream r = trunk.s;
        int pin = s.joinStation, end = s.mouthVertex;
        trunk.pins.set(pin);
        double centre = trunk.arc[pin], margin = 1 + 2 * ChannelVectors.THIN_MARGIN;
        double ahead = 2 * r.width[pin], behind = 0.5 * s.width[end] + margin;
        double reach = 2 * s.width[end];
        int difference = 0;
        for (int i = end; i >= 0; i--) {
            double best = Double.POSITIVE_INFINITY, at = 0, w = 0, y = 0;
            for (int q = 0; q < r.mouthVertex; q++) {
                double dx = r.x[q + 1] - r.x[q], dz = r.z[q + 1] - r.z[q];
                double u = s.x[i] - r.x[q], v = s.z[i] - r.z[q], d = dx * dx + dz * dz;
                double t = d == 0 ? 0 : Math.clamp((u * dx + v * dz) / d, 0, 1);
                double x = u - dx * t, z = v - dz * t, square = x * x + z * z;
                if (square >= best) continue;
                best = square;
                at = trunk.arc[q] + t * (trunk.arc[q + 1] - trunk.arc[q]);
                w = r.width[q] + t * (r.width[q + 1] - r.width[q]);
                y = r.water[q] + t * (r.water[q + 1] - r.water[q]);
            }
            double radius = Math.max(half, s.width[i] * 0.5);
            double gap = Math.sqrt(best) - radius - Math.max(half, w * 0.5);
            if (gap < 0) difference = top(s.water[i]) - top(y);
            reach = Math.max(reach, arc[end] - arc[i] + radius + margin);
            ahead = Math.max(ahead, centre - at + radius + margin);
            behind = Math.max(behind, at - centre + radius + margin);
            if (gap >= margin) break;
        }
        counts.joins++;
        if (difference > 0) counts.drops++;
        if (difference < 0) counts.rises++;
        lead[end] = Math.max(lead[end], reach);
        trunk.lead[pin] = Math.max(trunk.lead[pin], ahead);
        trunk.leave[pin] = Math.max(trunk.leave[pin], behind);
    }

    // A fractional mismatch can remain even on a reach without a single whole step.
    private void settle(int[] moved) {
        for (int b = pins.nextSetBit(1); b >= 0; b = pins.nextSetBit(b + 1)) {
            if (lead[b] == 0) continue;
            int end = moved == null ? b : moved[b];
            int first = pins.previousSetBit(b - 1);
            if (moved != null) first = moved[first];
            double width = 0;
            for (int i = end - 1; i > first; i--) {
                width += Math.hypot(s.x[i + 1] - s.x[i], s.z[i + 1] - s.z[i]);
                if (width > lead[b]) break;
                s.bed[i] += s.water[end] - s.water[i];
                s.water[i] = s.water[end];
            }
        }
    }

    /** Bind the hydraulic breaks to the actual four-block stations, including shortened last rows. */
    static StoredForm finish(StoredForm form) {
        var v = form.vectors;
        var table = v.table;
        for (int s = 0; s < v.streamCount; s++) {
            if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) continue;
            int first = v.start[s], end = v.start[s + 1] - 1;
            int begin = table.start[s], last = table.start[s + 1] - 1;
            double length = 0;
            for (int q = first; q < end; q++) length += span(v, q);
            double at = 0;
            double lip = Double.NEGATIVE_INFINITY;
            int face = 0, head = first;
            for (int q = first; q < end; q++) {
                double step = span(v, q);
                double a = v.water[q], b = v.water[q + 1];
                for (int y = top(a); y > top(b); y--) {
                    // Crossing in the stored float profile, including the lower side of an integer tie.
                    double threshold = 0.5 * (y + (double) Math.nextDown((float) y));
                    double fall = at + step * ((a - threshold) / (a - b));
                    if (fall - lip > 1) {
                        if (face > 0) lay(form, s, begin, last, length, head, lip, face);
                        lip = fall;
                        head = q;
                        face = 0;
                    }
                    face++;
                }
                at += step;
            }
            if (face > 0) lay(form, s, begin, last, length, head, lip, face);
        }
        return form;
    }

    private static void lay(StoredForm form, int stream, int begin, int last, double length, int head, double lip, int face) {
        var v = form.vectors;
        RiverSill.lay(v, begin, last, length, head, lip, face);
        if (face >= 3 && FallRules.enabled(form.header.read)) {
            FallLip.pool(v, stream, begin, last, length, head, lip, face);
        }
    }

    private static double span(ChannelVectors v, int q) {
        double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
        return Math.sqrt(dx * dx + dz * dz);
    }

    private int kind(int i) {
        return s.kinds == null ? RiverTypes.NONE : s.kinds.typeAt(s.param[i]);
    }

    private boolean hard(int i) {
        if (s.nodes.length == 0) return false;
        return ground.kRock[node(i)] <= 0.65;
    }

    private void describe(int river) {
        var rock = new StringBuilder();
        for (int i = 0; i < s.mouthVertex;) {
            if (!hard(i)) { i++; continue; }
            int start = i++;
            while (i < s.mouthVertex && hard(i)) i++;
            if (!rock.isEmpty()) rock.append(',');
            rock.append(arc[start]).append('-').append(arc[i]);
        }
        System.err.println("RTF_FALL_LINE river=" + river + " x=" + s.x[0] + " z=" + s.z[0]
            + " hard=" + (rock.isEmpty() ? "-" : rock));
    }

    private void plan(boolean tall) {
        if (low.length == 0) return;
        var crossings = RiverCrossings.of(i -> s.x[i], i -> s.z[i], i -> s.width[i], i -> arc[i], s.mouthVertex);
        var rhythm = RiverRhythm.of(seed, s, crossings);
        var calm = new CalmDrops(crossings, arc[s.mouthVertex], low.length, (at, least) -> straight(at, least, CalmDrops.LENGTH));
        double next = 0, tail = Double.NEGATIVE_INFINITY;
        int q = 0;
        for (int a = 0, b; (b = pins.nextSetBit(a + 1)) >= 0; a = b) {
            int high = top(s.water[a]), end = top(s.water[b]);
            if (high <= end || arc[b] <= arc[a]) continue;
            calm.reach();
            double stop = Math.max(arc[a] + Math.min(1, arc[b] - arc[a]), arc[b] - lead[b]);
            double start = Math.min(arc[a] + leave[a], stop - Math.min(1, 0.5 * (stop - arc[a])));
            int first = count;
            // The pool below a join is still water where there is room for it.
            double quiet = leave[a] == 0 ? start : Math.max(start, Math.min(arc[a] + 2.5 * s.width[a] + RiverSill.approach(s.width[a]),
                stop - 2 * (high - end)));
            for (int i = a; i < b; i++) {
                double drop = s.water[i] - s.water[i + 1];
                while (high > top(s.water[i + 1])) {
                    double t = Math.clamp((s.water[i] - high) / drop, 0.0, 1.0);
                    double falls = arc[i] + t * (arc[i + 1] - arc[i]), due = Math.min(stop, falls);
                    while (next <= due) {
                        while (q + 1 < arc.length && arc[q + 1] <= next) q++;
                        double width = Math.max(2, ChannelNetwork.valueAt(s.width, arc, next));
                        double slope = ChannelNetwork.slopeOver(s.water, arc, q, RiverRhythm.reach(width));
                        rhythm.advance(next, next == 0 ? 0 : RiverTable.ROW_BLOCKS, width, kind(q), slope, 0, 1, outlet);
                        double candidate = rhythm.drop();
                        if (candidate <= due) tail = candidate;
                        if (candidate <= next) calm.shallow(candidate);
                        next += RiverTable.ROW_BLOCKS;
                    }
                    double previous = first == count ? start : foot[count - 1];
                    double want = tail > previous && tail <= due ? tail : Double.NaN;
                    if (Double.isNaN(want) && !rhythm.rapid && due > previous) want = crossings.straight(previous, due);
                    if (Double.isNaN(want)) want = due - Math.max(0, due - previous) * (0.08 + 0.25 * rhythm.roll);
                    double from = straight(Math.min(want, due - CalmDrops.LENGTH), previous, CalmDrops.LENGTH);
                    lip[count] = from;
                    foot[count] = from + CalmDrops.LENGTH;
                    int at = ChannelNetwork.atOrBefore(arc, from);
                    double width = Math.max(ChannelNetwork.valueAt(s.width, arc, due), s.width[at]);
                    // The pools of a snow brook have distances of their own.
                    boolean free = !rhythm.rapid && width >= Riffle.LEAST_WIDTH && !steep(at) && (width >= 14 || kind(at) != RiverTypes.SNOW);
                    calm.add(falls, free ? Math.max(start, Math.min(stop, Math.max(due, quiet)) - CalmDrops.LENGTH) : from, width, free);
                    upper[count] = high;
                    low[count++] = Math.max(s.water[b], --high + WITHIN_BLOCK);
                }
            }
            boolean still = calm.lay(start, quiet, stop, lip, foot, first);
            group(first, start, stop, tall, calm);
            // Keep the stair spacing where possible and leave the next pin's quiet approach intact.
            if (leave[a] > 0 && !still) {
                double clear = arc[a] + 2.5 * s.width[a] + RiverSill.approach(s.width[a]);
                start = Math.max(start, Math.min(clear, stop - 2 * (count - first)));
            }
            fit(first, start, stop);
        }
    }

    // Kinds of river that fall in steps, and every reach that is as steep.
    private boolean steep(int i) {
        int kind = kind(i);
        return kind == RiverTypes.STEP_POOL || kind == RiverTypes.BEDROCK
            || ChannelNetwork.slopeOver(s.water, arc, i, Math.max(32, 4 * s.width[i])) >= 0.025;
    }

    // Consolidate neighbouring units of the same steep run. A long level between units stays a pool.
    private void group(int first, double start, double stop, boolean tall, CalmDrops calm) {
        int used = first;
        for (int k = first; k < count;) {
            int i = ChannelNetwork.atOrBefore(arc, lip[k]);
            boolean rapid = !calm.single(k - first) && (calm.rapid(k - first) || steep(i));
            boolean rock = hard(i);
            double roll = ValueNoise.at(seed + 73, s.x[i] / 17, s.z[i] / 17);
            int want = Math.min(rock ? 5 : 3, 2 + (int) (roll * (rock ? 4 : 2)));
            int n = 1;
            while (rapid && n < want && k + n < count && !calm.single(k + n - first) && lip[k + n] - lip[k + n - 1] <= Math.max(40, 5 * s.width[i])
                    && hard(ChannelNetwork.atOrBefore(arc, lip[k + n])) == rock) n++;
            if (n > 2 && k + n == count - 1) n--;
            if (tall && rapid && rock && count - k >= 16) {
                int drop = plunge(k, i, start, stop, roll);
                if (drop > 0) n = drop;
            }
            if (n == 1) {
                if (rapid) counts.singles++;
                lip[used] = lip[k];
                foot[used] = foot[k];
                upper[used] = upper[k];
                low[used++] = low[k];
            } else if (rock) {
                if (n < counts.hard.length) counts.hard[n]++;
                else {
                    counts.plunges++;
                    counts.highest = Math.max(counts.highest, n);
                }
                // Seat a plunge on one chord. A bend vertex partway down
                // the sheet would give the lip and landing different normals.
                double from = lip[k];
                if (n >= 16 && from + 0.6 > arc[i + 1] && arc[i + 1] - arc[i] >= 0.6) {
                    from = arc[i + 1] - 0.6;
                }
                if (n >= 16) {
                    used = ledges(used, k, n, from, start, stop, roll);
                } else {
                    lip[used] = from;
                    foot[used] = from + 0.6;
                    upper[used] = upper[k];
                    low[used++] = low[k + n - 1];
                }
            } else {
                if (n == 2) counts.pairs++;
                else counts.triples++;
                double begin = lip[k];
                for (int j = 0; j < n; j++) {
                    lip[used] = Math.min(lip[k + j], begin + j * (3 + 2 * roll));
                    foot[used] = lip[used] + 0.8;
                    upper[used] = upper[k + j];
                    low[used++] = low[k + j];
                }
            }
            k += n;
        }
        count = used;
    }

    // Keep a ledge below the main plunge. All lips spend whole levels
    // of the same face and end before its last original unit of descent.
    private int ledges(int used, int k, int n, double from, double start, double stop, double roll) {
        double length = Math.min(lip[k + n - 1] - from, 6 + 0.17 * n + 2 * roll);
        boolean shelf = n >= 30 && length >= 9;
        int head = (int) Math.round(n * (0.49 + 0.16 * roll));
        int bench = shelf ? 4 + (int) (3 * roll) : 0;
        int end = used + (shelf ? 2 : 1);
        double previous = used == 0 ? start : Math.max(start, foot[used - 1]);
        if (cliffs != null) previous = Math.max(previous, cliffs.stop());
        double next = k + n == count ? stop : Math.min(stop, 0.5 * (from + length + lip[k + n]));
        cliffs = new FallGrade(used, end, previous, next, roll, cliffs);
        for (int j = 0; used <= end; used++, j++) {
            int units = used == end ? n : j == 0 ? head : head + bench;
            lip[used] = from + (j == 0 ? 0 : used == end ? length : length * (0.31 + .23 * roll));
            foot[used] = lip[used] + 0.6;
            upper[used] = upper[k + (j == 0 ? 0 : j == 1 ? head : head + bench)];
            low[used] = low[k + units - 1];
        }
        return used;
    }

    // Only spend the units falling on this face. A quiet shelf ends the face even
    // when there is enough descent on the far side to make another plunge.
    private int plunge(int k, int i, double start, double stop, double roll) {
        double width = Math.max(2 * half, s.width[i]);
        double room = Math.max(8, 0.65 * width);
        if (lip[k] < start + room || stop - lip[k] < room + 4) return 0;
        int n = 1;
        while (k + n < count && lip[k + n] - lip[k] <= 96 && lip[k + n] - lip[k + n - 1] <= 10
                && hard(ChannelNetwork.atOrBefore(arc, lip[k + n]))) n++;
        if (n < 16 || lip[k + n - 1] - lip[k] > 4 * n) return 0;

        // Leave some of the available fall for smaller, separately graded lips below the pool.
        int head = Math.max(16, (int) Math.round(n * (0.65 + 0.23 * roll)));
        while (head < n && lip[k + head] - lip[k] < room) head++;
        if (lip[k + head - 1] - lip[k] < 4) return 0;
        int footRow = ChannelNetwork.atOrBefore(arc, lip[k] + room);
        if (top(s.water[i]) - top(s.water[footRow]) < 2 || !supported(i, width, upper[k])) return 0;
        int landing = node(footRow);
        if (NodeFlags.fixed(ground.flags[landing]) || (ground.flags[landing] & NodeFlags.LAKE_OUTLET) != 0
                || low[k + head - 1] <= ground.seaLevel) return 0;
        return head;
    }

    private int node(int i) {
        return s.nodes[Math.clamp(Math.round(s.param[i]), 0, s.nodes.length - 1)];
    }

    // The live lattice must carry both sides of the lip. No raised dam across a saddle.
    private boolean supported(int i, double width, double high) {
        int next = i + 1;
        while (next < s.mouthVertex && arc[next] <= arc[i]) next++;
        if (arc[next] <= arc[i]) return false;
        var grid = ground.lattice;
        int centre = node(i);
        double offset = Math.max(1, (0.5 * width + 1) / grid.spacing) / (arc[next] - arc[i]);
        int dx = (int) Math.round((s.z[next] - s.z[i]) * offset);
        int dz = (int) Math.round((s.x[i] - s.x[next]) * offset);
        for (int side = -1; side <= 1; side += 2) {
            int x = centre % grid.width + side * dx, z = centre / grid.width + side * dz;
            if (x <= 0 || x >= grid.width - 1 || z <= 0 || z >= grid.height - 1) return false;
            int bank = z * grid.width + x;
            if (NodeFlags.fixed(ground.flags[bank]) || ground.z[bank] < high - 1) return false;
        }
        return true;
    }

    // Move the lip ahead of a bend's shared plane, where it still belongs to the same reach.
    private double straight(double at, double previous, double span) {
        for (int i = Math.min(s.mouthVertex - 1, ChannelNetwork.atOrAfter(arc, at + span)); i > 0; i--) {
            double width = Math.max(s.width[i], Math.max(s.width[i - 1], s.width[i + 1]));
            if (arc[i] < at - 4 * (width + FluvialReader.BEND_MARGIN)) break;
            double zone = StreamBends.bendZone(s.x[i] - s.x[i - 1], s.z[i] - s.z[i - 1],
                s.x[i + 1] - s.x[i], s.z[i + 1] - s.z[i], Math.max(half, 0.5 * width));
            if (zone > 0 && arc[i] + zone >= at && arc[i] - zone <= at + span) at = arc[i] - zone - span;
            if (at <= previous) return previous;
        }
        return Math.max(previous, at);
    }

    private void fit(int first, double start, double stop) {
        double pitch = Math.min(2, (stop - start) / (count - first));
        for (int k = count - 1; k >= first; k--) {
            double length = Math.min(foot[k] - lip[k], pitch * 0.8);
            lip[k] = Math.max(start + (k - first) * pitch, Math.min(lip[k], stop - length));
            foot[k] = lip[k] + length;
            stop = lip[k] - (pitch - length);
        }
    }

    // Merge only the lip and the foot into the existing profile. Pins keep their original values and indices map forward.
    private int[] merge() {
        if (count == 0) return null;
        int n = arc.length;
        int[] index = new int[n];
        double[][] old = ChannelNetwork.profile(s);
        int size = n;
        for (int k = 0; k < count; k++) {
            if (inside(lip[k])) size++;
            if (inside(foot[k])) size++;
        }
        double[][] rows = new double[old.length][size];
        float[] shoulders = s.shoulder == null ? null : new float[size];
        double level = s.water[0];
        boolean joined = false;
        int k = 0, out = 0, nextPin = 0;
        for (int i = 0; i < n; i++) {
            while (k < count && foot[k] <= arc[i]) level = low[k++];
            if (pins.get(i)) {
                level = s.water[i];
                joined = leave[i] > 0;
                nextPin = pins.nextSetBit(i + 1);
            }

            index[i] = out;
            for (int r = 0; r < old.length; r++) rows[r][out] = old[r][i];
            if (shoulders != null) shoulders[out] = s.shoulder[i];
            if (!pins.get(i) && i < s.mouthVertex) {
                double y = level;
                if (k < count && lip[k] < arc[nextPin] && arc[i] >= lip[k]) {
                    double t = (arc[i] - lip[k]) / (foot[k] - lip[k]);
                    y = upper[k] + t * (low[k] - upper[k]);
                }
                grade(rows, out, y, joined);
            }
            out++;
            if (i >= s.mouthVertex) continue;
            for (int j = k; j < count && lip[j] < arc[i + 1]; j++) {
                if (lip[j] > arc[i]) out = add(rows, old, shoulders, out, i, lip[j], upper[j], joined);
                if (foot[j] > arc[i] && foot[j] < arc[i + 1]) out = add(rows, old, shoulders, out, i, foot[j], low[j], joined);
            }
        }
        if (cliffs != null) {
            double[] stations = ChannelNetwork.arc(rows);
            for (FallGrade cliff = cliffs; cliff != null; cliff = cliff.next()) {
                cliff.dress(stations, rows[4], lip, foot, half);
            }
        }
        s.mouthVertex = index[s.mouthVertex];
        s.shoulder = shoulders;
        ChannelNetwork.setProfile(s, rows);
        return index;
    }

    private boolean inside(double at) {
        return at > 0 && at < arc[s.mouthVertex] && Arrays.binarySearch(arc, at) < 0;
    }

    private int add(double[][] rows, double[][] old, float[] shoulders, int out, int i, double at, double y, boolean joined) {
        double t = (at - arc[i]) / (arc[i + 1] - arc[i]);
        for (int r = 0; r < rows.length; r++) rows[r][out] = old[r][i] + t * (old[r][i + 1] - old[r][i]);
        if (shoulders != null) shoulders[out] = (float) (s.shoulder[i] + t * (s.shoulder[i + 1] - s.shoulder[i]));
        grade(rows, out, y, joined);
        return out + 1;
    }

    private static void grade(double[][] rows, int i, double y, boolean joined) {
        // A displaced fall can outlast its old ground. Carry only the necessary whole level across that gap.
        double level = Math.min(y, rows[2][i]);
        if (joined) level = Math.max(level, Math.floor(y));
        double delta = level - rows[2][i];
        // Reconstructing a plateau by adding the difference can round adjacent stations in opposite directions.
        rows[2][i] = level;
        rows[3][i] += delta;
    }
}
