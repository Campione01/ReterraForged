package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.function.LongConsumer;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** Independent changes of the two half widths, stored as one displaced centre and one wet span. */
final class CourseBanks {
    private final CourseRules rules;
    private final Ground ground;
    private final CourseNeighbours neighbours;

    private CourseBanks(CourseRules rules, Ground ground, CourseNeighbours neighbours) {
        this.rules = rules;
        this.ground = ground;
        this.neighbours = neighbours;
    }

    static CourseNeighbours finish(List<RiverCourses.River> rivers, Drawn[] drawn, CourseJoins joined, CourseRules rules,
                       Ground ground, RowParallel workers, LongConsumer scratch) {
        var lines = new ArrayList<RiverCourses.River>(rivers.size());
        for (int k = 0; k < rivers.size(); k++) {
            var river = rivers.get(k);
            int[] index = joined.index(k);
            int mouth = index[river.mouth()];
            var fixed = new BitSet();
            fixed.set(0);
            fixed.set(mouth, joined.rows(k)[0].length);
            if (joined.bend(k) >= 0) fixed.set(joined.bend(k), mouth + 1);
            for (int i = river.held().nextSetBit(0); i >= 0; i = river.held().nextSetBit(i + 1)) {
                int start = i > 0 && river.held().get(i - 1) ? index[i - 1] : index[i];
                fixed.set(start, index[i] + 1);
            }
            lines.add(new RiverCourses.River(joined.rows(k), mouth, fixed, river.seed(), river.receiver(), joined.join(k)));
        }
        for (var river : lines) if (river.receiver() >= 0) lines.get(river.receiver()).held().set(river.join());
        // This index contains the joined arms. The survey of the original lattice cannot see a returning horseshoe.
        long workspace = bytes(lines, drawn) + RiverWork.bytes(lines.size());
        var banks = new CourseBanks(rules, ground, new CourseNeighbours(lines, rules, true, index -> scratch.accept(workspace + index)));
        RiverWork.longest(workers, workers.threads(), lines.size(), i -> lines.get(i).mouth(), (lane, k) -> {
            if (drawn[k] != null && drawn[k].trace() != null) banks.shape(k, lines.get(k), drawn[k].trace(), rivers.get(k));
        });
        return banks.neighbours;
    }

    /** Original and replaced tails, the actual joined lengths and the two banks. */
    static long bytes(List<RiverCourses.River> lines, Drawn[] drawn) {
        long bytes = CourseMouthIndex.bytes(lines.size());
        for (int k = 0; k < lines.size(); k++) {
            double[][] rows = lines.get(k).rows();
            bytes += 21 * AdaptiveLeaves.arrayBytes(8L * rows[0].length);
            if (drawn[k] != null) {
                if (rows != drawn[k].rows()) bytes += 7 * AdaptiveLeaves.arrayBytes(8L * drawn[k].rows()[0].length);
                var trace = drawn[k].trace();
                if (trace != null) {
                    bytes += AdaptiveLeaves.arrayBytes(4L * trace.swept().length);
                    bytes += 2 * AdaptiveLeaves.arrayBytes(4L * trace.left().length);
                if (trace.bankArc() != null) bytes += AdaptiveLeaves.arrayBytes(8L * trace.bankArc().length);
                    if (trace.widths() != null) bytes += AdaptiveLeaves.arrayBytes(8L * trace.widths().length);
                    for (var cut : trace.cuts()) bytes += 3 * AdaptiveLeaves.arrayBytes(8L * cut.loopX.length);
                }
            }
        }
        return bytes;
    }

    private void shape(int k, RiverCourses.River river, CourseMotion.Trace trace, RiverCourses.River source) {
        double[][] rows = river.rows();
        var kinds = source.kinds();
        boolean gravel = CourseBraids.present(kinds);
        double[] arc = ChannelNetwork.arc(rows);
        int n = arc.length;
        double[] left = new double[n], right = new double[n], share = new double[n];
        double[][] normal = ChannelNetwork.normals(rows);
        double phase = FlowRouting.ditherHash(river.seed(), 11);
        for (int q = 1; q < river.mouth(); q++) {
            double w = rows[BASE_WIDTH][q], x = rows[X][q], z = rows[Z][q];
            // Keep the phase of a downstream bend when a reach above it acquires more swing.
            double[] along = trace.bankArc() != null && q < trace.bankArc().length ? trace.bankArc() : arc;
            phase += (along[q] - along[q - 1]) / (w < 24 ? 140 : 8 * w);
            if (river.held().get(q) || rules.valley.besideFan(x, z, w)) continue;
            double width = rows[WIDTH][q];
            double main = StrictMath.sin(2 * Math.PI * phase);
            double scale = w < 8 ? 0.12 : w < 24 ? 0.275 : 0.275 + 0.325 * Planform.smooth((trace.left()[q] + trace.right()[q]) / (6 * w));
            double a = shift(river.seed(), phase, main, scale, w, width);
            double b = shift(river.seed() + 37, phase, main, scale, w, width);
            if (gravel && kinds.typeAt(rows[PARAM][q]) == RiverTypes.BRAIDED) {
                double ordinary = width + a + b;
                double band = CourseBraids.width(kinds, rows[PARAM][q], w, ordinary,
                    ChannelNetwork.slopeOver(rows[WATER], arc, q, 4 * w), ValueNoise.along(river.seed() + 61, phase));
                // A pinch may consume one side. Leave the centre shift to the ordinary banks.
                double extra = Math.min(0.5 * (band - ordinary), Math.min(trace.left()[q] - a, trace.right()[q] - b));
                if (extra > 0) {
                    a += extra;
                    b += extra;
                }
            }
            left[q] = Math.min(trace.left()[q], a);
            right[q] = Math.min(trace.right()[q], b);
            double half = rules.halfWidth(width);
            double expansion = Math.max(0, Math.max(left[q], right[q]));
            var from = new CourseNeighbours.Station(k, arc[q], rules.farArm(w), x, z, rows[WATER][q]);
            double dry = neighbours.free(from, half + 2 * expansion) - half;
            if (dry < 0) continue;
            double allowed = expansion > 0 ? Math.min(1, 0.5 * dry / expansion) : 1;
            double offset = 0.5 * (right[q] - left[q]);
            allowed = Math.min(allowed, CourseCleft.share(source.rows(), rows, q, normal[X][q] * offset, normal[Z][q] * offset, rules, ground));
            double change = 0.5 * (right[q] - left[q]) * allowed;
            double span = width + (left[q] + right[q]) * allowed;
            if (permitted(x, z, normal[X][q], normal[Z][q], change, span, rows[WATER][q])) share[q] = allowed;
        }
        double[] fit = ChannelNetwork.envelope(share, arc, rows[BASE_WIDTH]);
        for (int q = 1; q < river.mouth(); q++) {
            boolean braid = gravel && kinds.typeAt(rows[PARAM][q]) == RiverTypes.BRAIDED;
            if (braid && rows[WIDTH][q] > WidthLaw.MAX_WIDTH_BLOCKS) rows[WIDTH][q] = WidthLaw.MAX_WIDTH_BLOCKS;
            if (!(fit[q] > 0)) continue;
            double centre = 0.5 * (right[q] - left[q]) * fit[q];
            double width = rows[WIDTH][q] + (right[q] + left[q]) * fit[q];
            if (braid) width = Math.min(WidthLaw.MAX_WIDTH_BLOCKS, width);
            if (fit[q] != share[q] && !permitted(rows[X][q], rows[Z][q], normal[X][q], normal[Z][q], centre, width, rows[WATER][q])) continue;
            rows[X][q] += normal[X][q] * centre;
            rows[Z][q] += normal[Z][q] * centre;
            rows[WIDTH][q] = width;
        }
    }

    private static double shift(int seed, double phase, double main, double scale, double base, double width) {
        double bank = 2 * ValueNoise.along(seed, 1.7 * phase) - 1;
        double wave = 0.8 * main + 0.2 * bank;
        double target = base * (1 + Math.max(-0.3, scale * wave));
        return 0.5 * (target - width);
    }

    private boolean permitted(double x, double z, double nx, double nz, double shift, double width, double water) {
        double bank = rules.halfWidth(width) + CourseRules.BANK_BLOCKS, top = water + rules.network.freeboard;
        int samples = (int) Math.ceil(bank / rules.node);
        for (int i = -samples; i <= samples; i++) {
            double offset = shift + bank * i / samples;
            double px = x + nx * offset, pz = z + nz * offset;
            if (ground.refusal(px, pz) != null || ground.terrace(px, pz, top)) return false;
            if (Math.abs(i) != samples) continue;
            double up = ground.height(px, pz) - top;
            if (up > rules.cut(width) || -up > CourseRules.FREE_BANK_BLOCKS) return false;
        }
        return true;
    }
}
