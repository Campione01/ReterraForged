package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.SmoothSpan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/** Shape long D8 straights after the last receiving contact is fixed. All decisions use the original axes. */
final class UnboundSmoothing {
    private static final double LONG_STRAIGHT = 128.0;

    @FunctionalInterface
    interface Bank {
        double height(double x, double z);
    }

    @FunctionalInterface
    interface Check {
        String refusal(int stream, int centre, int x, int z, double water);
    }

    private final ChannelNetwork network;
    private final double spacing;
    private final SolveControl control;
    private final Bank bank;
    private final Check check;
    private final WetBandIndex bands;
    private final double minHalf;
    final List<SmoothSpan> spans = new ArrayList<>();
    final Map<String, Integer> rejections = new TreeMap<>();

    UnboundSmoothing(ChannelNetwork network, double spacing, double minHalf, SolveControl control, Bank bank, Check check) {
        this.network = network;
        this.spacing = spacing;
        this.minHalf = minHalf;
        bands = new WetBandIndex(minHalf, spacing);
        this.control = control;
        this.bank = bank;
        this.check = check;
    }

    void apply() {
        int n = network.streams.size();
        BitSet[] pins = pins(network, control);
        for (int k = 0; k < n; k++) {
            control.check();
            bands.replace(k, network.streams.get(k));
        }
        Change[] changes = new Change[n];
        for (int k = 0; k < n; k++) {
            control.check();
            Stream s = network.streams.get(k);
            if (s.mouthVertex < 2 || s.approachRefused) continue;
            double[][] rows = ChannelNetwork.profile(s);
            double[] arc = ChannelNetwork.arc(rows);
            BitSet fixed = protectedKnots(network, s, pins[k], arc, spacing);
            List<Bend> bends = new ArrayList<>();
            for (int a = 0, b; a < s.mouthVertex; a = b) {
                b = a + 1;
                while (b < s.mouthVertex && straight(s, b)) b++;
                if (arc[b] - arc[a] < LONG_STRAIGHT) continue;
                // A pin cuts a long run. Never put a sample in the chord entering or leaving it.
                for (int i = fixed.nextClearBit(a); i < b;) {
                    int stop = fixed.nextSetBit(i);
                    int end = stop < 0 ? b : Math.min(b, stop - 1);
                    if (end - i >= 3) shape(k, s, rows, arc, i, end, bends);
                    i = fixed.nextClearBit(end + 1);
                }
            }
            if (!bends.isEmpty()) {
                filterContacts(k, s, bends);
                if (!bends.isEmpty()) changes[k] = splice(rows, bends);
            }
        }
        for (int k = 0; k < n; k++) {
            Stream s = network.streams.get(k);
            if (s.receivingStream >= 0 && s.joinStation >= 0 && changes[s.receivingStream] != null) {
                s.joinStation = changes[s.receivingStream].index[s.joinStation];
            }
            Change change = changes[k];
            if (change == null) continue;
            s.mouthVertex = change.index[s.mouthVertex];
            ChannelNetwork.setProfile(s, change.rows);
            s.length = ChannelNetwork.arc(change.rows)[s.x.length - 1];
        }
    }

    /** Vertices at which another river ends, for each stream. */
    static BitSet[] pins(ChannelNetwork network, SolveControl control) {
        BitSet[] pins = new BitSet[network.streams.size()];
        for (int k = 0; k < pins.length; k++) {
            control.check();
            Stream s = network.streams.get(k);
            pins[k] = new BitSet();
            for (int j = s.junctions.nextSetBit(0); j >= 0; j = s.junctions.nextSetBit(j + 1)) {
                pins[k].set(ChannelNetwork.atOrAfter(s.param, j));
            }
        }
        for (Stream s : network.streams) {
            if (s.receivingStream >= 0 && s.joinStation >= 0) pins[s.receivingStream].set(s.joinStation);
        }
        return pins;
    }

    /** Vertices that keep their place: head, certified approach, sea or lake mouth, committed corridors and two widths round every pin.
     * {@code arc} is the length along the stream in blocks, {@code spacing} the lattice step. */
    static BitSet protectedKnots(ChannelNetwork network, Stream s, BitSet pins, double[] arc, double spacing) {
        BitSet fixed = new BitSet();
        double head = s.headTaperEnd;
        if (network.reaches.get(s.reaches[0]).fromLake >= 0) head = Math.max(1, head);
        for (int i = 0; i <= s.mouthVertex; i++) {
            if (s.param[i] <= head || s.param[i] >= s.terminalRepairStart
                    || s.receivingStream < 0 && arc[s.mouthVertex] - arc[i] <= network.params.mouthNodes * spacing) {
                fixed.set(i);
            }
        }
        for (var link : s.phaseLinks) {
            fixed.set(ChannelNetwork.atOrBefore(s.param, link.start()), ChannelNetwork.atOrAfter(s.param, link.end()) + 1);
        }
        for (int i = pins.nextSetBit(0); i >= 0; i = pins.nextSetBit(i + 1)) {
            double reach = 2 * s.width[i];
            fixed.set(ChannelNetwork.atOrAfter(arc, arc[i] - reach), ChannelNetwork.atOrBefore(arc, arc[i] + reach) + 1);
        }
        return fixed;
    }

    private static boolean straight(Stream s, int i) {
        double ax = s.x[i] - s.x[i - 1], az = s.z[i] - s.z[i - 1];
        double bx = s.x[i + 1] - s.x[i], bz = s.z[i + 1] - s.z[i];
        return ax * bz == az * bx && ax * bx + az * bz > 0;
    }

    private record Bend(int start, int end, double[][] rows, SmoothSpan span) {}
    private record Change(double[][] rows, int[] index) {}

    /** Integrate distance in local wet widths. Stretch each half wave by 50% on average and vary its
     * length at the original upstream node, so consecutive peaks need not lock to one lattice period. */
    private void shape(int k, Stream s, double[][] rows, double[] arc, int start, int end, List<Bend> bends) {
        int seed = network.params.seed ^ s.nodes[0];
        double phase = 0;
        for (int a = start, b; a < end; a = b) {
            double wavelength = network.params.meanderWavelengthWidths * s.width[a];
            int centre = s.nodes[(int) s.param[a]];
            double noise = ValueNoise.at(seed, centre, 0);
            double factor = 1.5 * (1 + ChannelNetwork.WAVELENGTH_VARIATION * (2 * noise - 1));
            double half = 0;
            b = a;
            do {
                double width = 0.5 * (s.width[b] + s.width[b + 1]);
                half += (arc[b + 1] - arc[b]) / (network.params.meanderWavelengthWidths * width * factor);
                b++;
            } while (b < end && (b - a < 3 || half < 0.5 || end - b < 3));
            double strength = 1 - ChannelNetwork.AMPLITUDE_VARIATION
                * ValueNoise.along(~seed, arc[a] / wavelength + phase / ChannelNetwork.AMPLITUDE_NOISE_WAVELENGTHS);
            double[][] curve = bend(rows, arc, a, b, factor);
            double[] x = curve[0].clone(), z = curve[1].clone();
            double sign = ValueNoise.along(seed, s.param[a]) < 0.5 ? -1 : 1;
            double peak = 0.5 + ChannelNetwork.KINOSHITA_SKEW * (1.5 * ValueNoise.at(seed, centre, 1) - 0.5);
            SmoothSpan span = deflect(k, curve, x, z, strength, sign, peak);
            String failure = validate(k, centre, curve);
            if (failure == null) {
                bends.add(new Bend(a, b, curve, span));
            } else {
                reject(k, curve, failure);
            }
            phase += half;
        }
    }

    private void reject(int stream, double[][] curve, String reason) {
        rejections.merge(reason, 1, Integer::sum);
    }

    /** Simultaneously test the proposed arms and the original arms. If either arm has to stay
     * put, the other one must still be safe. No stream or hash-table iteration order breaks a tie. */
    private void filterContacts(int stream, Stream s, List<Bend> bends) {
        var proposed = new WetBandIndex(minHalf, 0);
        var pieces = new ArrayList<List<WetBandIndex.Band>>();
        for (Bend bend : bends) {
            var chords = new ArrayList<WetBandIndex.Band>();
            pieces.add(chords);
            SmoothSpan span = bend.span;
            int segment = bend.start;
            for (int i = 0; i + 1 < span.x().length; i++) {
                if (bend.rows[6][i] == s.param[segment + 1]) segment++;
                var source = bands.chord(stream, segment, span.originalX(), span.originalZ(), span.width(), i, null);
                var moved = bands.chord(stream, segment, span.x(), span.z(), span.width(), i, source);
                chords.add(moved);
                proposed.add(moved, null);
            }
        }
        int accepted = 0;
        for (int i = 0; i < bends.size(); i++) {
            Bend bend = bends.get(i);
            if (pieces.get(i).stream().anyMatch(b -> bands.createsContact(b) || proposed.createsContact(b))) {
                reject(stream, bend.rows, "selfContact");
            } else {
                spans.add(bend.span);
                bends.set(accepted++, bend);
            }
        }
        bends.subList(accepted, bends.size()).clear();
    }

    /** Keep the exact source knots, with extra stations at most half a width or 1/16 of a wavelength apart. */
    private double[][] bend(double[][] source, double[] arc, int a, int b, double factor) {
        int[] cuts = new int[b - a];
        int size = 1;
        for (int i = a; i < b; i++) {
            double width = Math.min(source[4][i], source[4][i + 1]);
            double step = Math.max(1.0, width * Math.min(0.5, network.params.meanderWavelengthWidths * factor / 16));
            int pieces = Math.max(2, (int) Math.ceil((arc[i + 1] - arc[i]) / step));
            cuts[i - a] = pieces;
            size += pieces;
        }
        double[][] curve = new double[source.length][size];
        for (int r = 0; r < source.length; r++) {
            int q = 0;
            for (int i = a; i < b; i++) {
                curve[r][q++] = source[r][i];
                int count = cuts[i - a];
                for (int j = 1; j < count; j++) {
                    curve[r][q++] = EpochPlanformCorridor.lerp(source[r][i], source[r][i + 1], (double) j / count);
                }
            }
            curve[r][q] = source[r][b];
        }
        return curve;
    }

    private SmoothSpan deflect(int k, double[][] v, double[] x, double[] z, double strength, double tie, double peak) {
        double[] arc = ChannelNetwork.arc(v);
        int last = arc.length - 1;
        double chord = Math.hypot(x[last] - x[0], z[last] - z[0]);
        double nx = -(z[last] - z[0]) / chord, nz = (x[last] - x[0]) / chord;
        double bias = 0, contrast = 0;
        for (int i = 1; i < last; i++) {
            double w = v[4][i] * 0.5;
            double left = bank.height(x[i] + nx * w, z[i] + nz * w);
            double right = bank.height(x[i] - nx * w, z[i] - nz * w);
            double difference = (right - left) * (arc[i + 1] - arc[i - 1]);
            bias += difference;
            contrast += Math.abs(difference);
        }
        // A bank carrying at least three quarters of the integrated contrast sets a full-height peak.
        if (contrast > 0) strength += (1 - strength) * Math.min(1, 2 * Math.abs(bias) / contrast);
        double scale = strength * (bias == 0 ? tie : Math.signum(bias));
        double target = EpochPlanformCorridor.lerp(arc[1], arc[last - 1], peak);
        int apex = ChannelNetwork.atOrAfter(arc, target);
        if (target - arc[apex - 1] < arc[apex] - target) apex--;
        apex = Math.clamp(apex, 2, last - 2);
        double max = 0, integral = 0;
        // Anchor the peak on an actual station. Both flanks meet it and the tangent stubs with zero derivative.
        for (int i = 2; i < last - 1; i++) {
            double t = i <= apex ? (arc[i] - arc[1]) / (arc[apex] - arc[1])
                : (arc[last - 1] - arc[i]) / (arc[last - 1] - arc[apex]);
            double envelope = t * (2 - t);
            double limit = Math.min(spacing, v[4][i]) * 0.5;
            double shift = scale * envelope * envelope * limit;
            v[0][i] += nx * shift;
            v[1][i] += nz * shift;
            double offset = Math.hypot(v[0][i] - x[i], v[1][i] - z[i]);
            if (offset > limit) {
                // Rounding the two world coordinates can put the peak a fraction of an ulp over the cap.
                double inward = Math.nextDown(limit / offset);
                v[0][i] = Math.nextAfter(x[i] + (v[0][i] - x[i]) * inward, x[i]);
                v[1][i] = Math.nextAfter(z[i] + (v[1][i] - z[i]) * inward, z[i]);
                offset = Math.hypot(v[0][i] - x[i], v[1][i] - z[i]);
            }
            max = Math.max(max, offset);
            integral += 0.5 * offset * (arc[i + 1] - arc[i - 1]);
        }
        return new SmoothSpan(k, v[6][0], v[6][last], x, z, v[0], v[1], v[4], max, integral / arc[last]);
    }

    /** Walk continuous shore polylines as well as the centre, including both tangent stubs and a legal four-neighbour
     * bridge on every diagonal. A rejected first bridge does not veto a legal second one. */
    private String validate(int stream, int centre, double[][] curve) {
        double[][] normal = ChannelNetwork.normals(curve);
        double[][] chord = new double[2][2];
        for (int i = 0; i + 1 < curve[0].length; i++) {
            for (int side = -1; side <= 1; side++) {
                for (int j = 0; j < 2; j++) {
                    int q = i + j;
                    double offset = 0.5 * side * curve[4][q];
                    chord[0][j] = curve[0][q] + normal[0][q] * offset;
                    chord[1][j] = curve[1][q] + normal[1][q] * offset;
                }
                var guard = new Strip(stream, centre, chord, curve[2][i], curve[2][i + 1]);
                if (!ChannelNetwork.legalExistingApproach(chord, 0, guard, true)) {
                    return (side == 0 ? "centre." : "bank.") + guard.reason;
                }
            }
        }
        return null;
    }

    private final class Strip implements TerminalApproach.LegalStep {
        final int stream, centre;
        final double x0, z0, dx, dz, squared, start, end;
        String reason;

        Strip(int stream, int centre, double[][] chord, double start, double end) {
            this.stream = stream;
            this.centre = centre;
            x0 = chord[0][0];
            z0 = chord[1][0];
            dx = chord[0][1] - x0;
            dz = chord[1][1] - z0;
            squared = dx * dx + dz * dz;
            this.start = start;
            this.end = end;
        }

        @Override
        public boolean permits(int fx, int fz, int x, int z) {
            double t = squared == 0 ? 0 : ChannelNetwork.clamp01(((x - x0) * dx + (z - z0) * dz) / squared);
            reason = check.refusal(stream, centre, x, z, EpochPlanformCorridor.lerp(start, end, t));
            if (reason != null) return false;
            if (bands.reservedByOther(stream, x, z)) {
                reason = "otherStream";
                return false;
            }
            return true;
        }
    }

    private static Change splice(double[][] source, List<Bend> bends) {
        int count = source[0].length;
        for (Bend b : bends) count += b.rows[0].length - 1 - (b.end - b.start);
        double[][] result = new double[source.length][count];
        int[] index = new int[source[0].length];
        int q = 0, pos = 0;
        for (Bend b : bends) {
            for (int r = 0; r < result.length; r++) {
                System.arraycopy(source[r], q, result[r], pos, b.start - q);
                System.arraycopy(b.rows[r], 0, result[r], pos + b.start - q, b.rows[r].length - 1);
            }
            while (q < b.start) index[q++] = pos++;
            for (int i = 0; i < b.rows[6].length - 1; i++) {
                if (b.rows[6][i] == source[6][q]) index[q++] = pos;
                pos++;
            }
        }
        for (int r = 0; r < result.length; r++) System.arraycopy(source[r], q, result[r], pos, index.length - q);
        while (q < index.length) index[q++] = pos++;
        return new Change(result, index);
    }
}
