package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.TreeSet;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Valley;

/** Projects the final active lines and classified floor windows into immutable point geometry. */
final class ValleyPointAssembly {
    private static final Valley[] CLASSES = Valley.values();

    private ValleyPointAssembly() {}

    static LandformFacts compile(HydrologyInput input, ErosionState state, FlowRouting flow, ChannelNetwork network,
                                 StoredForm finalForm, SolveControl control) {
        var active = new ArrayList<LandformFacts.ActivePiece>();
        var valleys = new ArrayList<LandformFacts.ValleyRun>();
        var entries = new ArrayList<PointMembershipIndex.Entry>();
        var outlets = new HashMap<Integer, Integer>();
        var vectors = finalForm.vectors;
        var reader = new FluvialReader(finalForm);
        var sample = new BlockSample();
        var probe = new BlockSample();
        var history = finalForm.epochHistory();
        var events = new java.util.HashSet<Long>();
        for (var event : history.events()) {
            if (event.receipt().kind() == Round6Contracts.EventKind.CAPTURE) events.add(event.receipt().reachKey());
        }
        for (int s = 0; s < network.streams.size(); s++) {
            control.check();
            var stream = network.streams.get(s);
            double[] arc = arc(stream.x, stream.z);
            double[] storedArc = retainedArc(vectors, s, stream, arc);
            int basin = outlet(flow, stream.endNode, outlets);
            if (basin >= 0 && ActiveChannelSelection.legalMouth(state, basin)) addBasin(vectors, s, basin, entries);
            int first = 0;
            for (int index = 0; index < stream.reaches.length; index++) {
                var reach = network.reaches.get(stream.reaches[index]);
                int end = first + reach.nodes.length;
                int key = reach.nodes[0];
                int outlet = outlet(flow, reach.endNode, outlets);
                double a = atParam(stream, arc, first);
                double b = atParam(stream, arc, end);
                if (outlet >= 0 && ActiveChannelSelection.legalMouth(state, outlet)) {
                    // All visible vectors have an active parent, including the explicit mouth and lake extensions.
                    double visibleA = index == 0 ? 0.0 : a;
                    double visibleB = index == stream.reaches.length - 1 ? arc[arc.length - 1] : b;
                    addActive(vectors, s, key, outlet, visibleA, visibleB, storedArc, active, entries);
                    if (input.blockBase != null && state.epochDrivers != null && b - a >= 2 * input.spacing) {
                        classify(input, state, reader, stream, s, reach, first, outlet, arc, a, b,
                            history.phases(), events, sample, probe, valleys, entries, control);
                    }
                }
                first = end;
            }
        }
        return LandformFacts.of(List.of(), valleys, entries, active);
    }

    private static int outlet(FlowRouting flow, int start, HashMap<Integer, Integer> known) {
        int node = start;
        while (node >= 0 && flow.receiver[node] >= 0 && !known.containsKey(node)) node = flow.receiver[node];
        if (node < 0) return -1;
        int outlet = known.getOrDefault(node, node);
        for (int q = start; q != node; q = flow.receiver[q]) known.put(q, outlet);
        return outlet;
    }

    private static double[] arc(double[] x, double[] z) {
        double[] out = new double[x.length];
        for (int q = 1; q < x.length; q++) out[q] = out[q - 1] + Math.hypot(x[q] - x[q - 1], z[q] - z[q - 1]);
        return out;
    }

    /** Replay only the stable subsequence of vertices selected by ChannelVectors thinning. */
    private static double[] retainedArc(ChannelVectors vectors, int streamId, ChannelNetwork.Stream stream, double[] arc) {
        int start = vectors.start[streamId];
        var retained = new double[vectors.start[streamId + 1] - start];
        int raw = 0;
        for (int i = 0; i < retained.length; i++) {
            int q = start + i;
            while (raw < arc.length && ((float) stream.x[raw] != vectors.x[q] || (float) stream.z[raw] != vectors.z[q]
                    || (float) stream.width[raw] != vectors.width[q])) raw++;
            if (raw == arc.length) throw new IllegalStateException("Active vector no longer matches stream " + streamId);
            retained[i] = arc[raw++];
        }
        return retained;
    }

    private static double atParam(ChannelNetwork.Stream stream, double[] arc, double node) {
        return ChannelNetwork.valueAt(arc, stream.param, node);
    }

    private static void addActive(ChannelVectors v, int stream, int reach, int outlet, double first, double last, double[] arc,
                                  List<LandformFacts.ActivePiece> pieces, List<PointMembershipIndex.Entry> entries) {
        int base = v.start[stream];
        int begin = ChannelNetwork.atOrBefore(arc, first);
        for (int i = begin; i + 1 < arc.length && arc[i] < last; i++) {
            double length = arc[i + 1] - arc[i];
            if (length <= 0) continue;
            int q = base + i;
            double a = Math.max(first, arc[i]), b = Math.min(last, arc[i + 1]);
            if (!(b > a)) continue;
            double from = (a - arc[i]) / length, to = (b - arc[i]) / length;
            pieces.add(new LandformFacts.ActivePiece(reach, outlet, outlet, stream, q, from, to, a, b));
            double x0 = mix(v.x[q], v.x[q + 1], from), z0 = mix(v.z[q], v.z[q + 1], from);
            double x1 = mix(v.x[q], v.x[q + 1], to), z1 = mix(v.z[q], v.z[q + 1], to);
            if (x0 == x1 && z0 == z1) continue;
            var band = new PointMembershipIndex.Band(x0, z0, x1, z1,
                0.5 * mix(v.width[q], v.width[q + 1], from), 0.5 * mix(v.width[q], v.width[q + 1], to));
            entries.add(new PointMembershipIndex.Entry(Membership.ACTIVE, reach, q, band));
        }
    }

    private static void addBasin(ChannelVectors vectors, int stream, int basin, List<PointMembershipIndex.Entry> entries) {
        for (int q = vectors.start[stream]; q + 1 < vectors.start[stream + 1]; q++) {
            if (vectors.x[q] == vectors.x[q + 1] && vectors.z[q] == vectors.z[q + 1]) continue;
            var band = new PointMembershipIndex.Band(vectors.x[q], vectors.z[q], vectors.x[q + 1], vectors.z[q + 1],
                0.5 * vectors.width[q], 0.5 * vectors.width[q + 1]);
            entries.add(new PointMembershipIndex.Entry(Membership.BASIN, basin, q, band));
        }
    }

    private record Section(ValleyClassification.Station station, double left, double right, double nx, double nz) {}

    private static void classify(HydrologyInput in, ErosionState st, FluvialReader reader, ChannelNetwork.Stream stream,
                                 int streamId, ChannelNetwork.Reach reach, int firstNode, int outlet, double[] arc,
                                 double start, double end, List<EpochHistoryFacts.Phase> phases, java.util.Set<Long> events,
                                 BlockSample sample, BlockSample probe, List<LandformFacts.ValleyRun> runs,
                                 List<PointMembershipIndex.Entry> entries, SolveControl control) {
        var cuts = new TreeSet<Double>();
        cuts.add(start);
        cuts.add(end);
        for (int i = 1; i < reach.nodes.length; i++) {
            if (events.contains((long) reach.nodes[i])) cuts.add(atParam(stream, arc, firstNode + i));
        }
        var lineage = lineage(reach.nodes[0], outlet, stream, arc, start, end, phases);
        double a = start;
        for (double b : cuts.tailSet(start, false)) {
            if (b - a >= 2 * in.spacing) {
                evaluate(in, st, reader, stream, streamId, reach.nodes[0], outlet, arc, a, b,
                    lineage, sample, probe, runs, entries, control);
            }
            a = b;
        }
    }

    private static List<ValleyClassification.LineageSpan> lineage(int reach, int basin, ChannelNetwork.Stream stream,
                                                                 double[] arc, double a, double b,
                                                                 List<EpochHistoryFacts.Phase> phases) {
        if (phases.isEmpty() || stream.phaseLinks.isEmpty()) return List.of();
        var matches = new ArrayList<ValleyClassification.LineageSpan>();
        for (var link : stream.phaseLinks) {
            double start = Math.max(a, atParam(stream, arc, link.start()));
            double end = Math.min(b, atParam(stream, arc, link.end()));
            if (!(end > start)) continue;
            for (int index = phases.size() - 1; index >= 0; index--) {
                var phase = phases.get(index);
                if (phase.reach() != link.span().reach() || phase.basin() != link.basin()
                        || !sameAxis(phase.later(), link.span())) continue;
                var proof = new ValleyClassification.Lineage(reach, basin, index, phase.earlierKey().epoch(),
                    phase.laterKey().epoch(), sinuosity(phase.earlier()), true, phase.meanCutBlocks(), true);
                matches.add(new ValleyClassification.LineageSpan(start, end, proof));
                break;
            }
        }
        return matches;
    }

    private static boolean sameAxis(Round6Contracts.Span archived, FineCorridor.Span live) {
        if (archived.size() != live.size()) return false;
        for (int i = 0; i < archived.size(); i++) {
            if (archived.x(i) != live.x(i) || archived.z(i) != live.z(i)) return false;
        }
        return true;
    }

    private static double sinuosity(Round6Contracts.Span span) {
        double length = 0;
        for (int q = 1; q < span.size(); q++) length += Math.hypot(span.x(q) - span.x(q - 1), span.z(q) - span.z(q - 1));
        int last = span.size() - 1;
        double chord = Math.hypot(span.x(last) - span.x(0), span.z(last) - span.z(0));
        return chord > 0 ? length / chord : Double.NaN;
    }

    private static void evaluate(HydrologyInput in, ErosionState st, FluvialReader reader, ChannelNetwork.Stream stream,
                                 int streamId, int reach, int outlet, double[] arc, double a, double b,
                                 List<ValleyClassification.LineageSpan> lineage, BlockSample sample, BlockSample probe,
                                 List<LandformFacts.ValleyRun> runs, List<PointMembershipIndex.Entry> entries,
                                 SolveControl control) {
        int count = Math.max(2, (int) Math.ceil((b - a) / Math.max(4.0, in.spacing * 0.5)));
        var sections = new ArrayList<Section>(count + 1);
        for (int i = 0; i <= count; i++) {
            if ((i & 63) == 0) control.check();
            double station = i == count ? b : mix(a, b, (double) i / count);
            Section section = measure(in, st, reader, stream, streamId, arc, station, sample, probe);
            if (section == null) {
                appendRuns(in, reach, outlet, sections, lineage, runs, entries, control);
                sections.clear();
            } else sections.add(section);
        }
        appendRuns(in, reach, outlet, sections, lineage, runs, entries, control);
    }

    private static void appendRuns(HydrologyInput in, int reach, int outlet, List<Section> sections,
                                   List<ValleyClassification.LineageSpan> lineage, List<LandformFacts.ValleyRun> runs,
                                   List<PointMembershipIndex.Entry> entries, SolveControl control) {
        if (sections.size() < 2) return;
        var facts = ValleyClassification.compile(new ValleyClassification.Reach(reach, outlet, in.spacing,
            sections.stream().map(Section::station).toList(), null, lineage), control);
        for (int i = 0; i < facts.size(); i++) {
            long id = runs.size();
            double from = facts.start(i), to = facts.end(i);
            Valley kind = CLASSES[facts.code(i)];
            runs.add(new LandformFacts.ValleyRun(id, reach, outlet, from, to, kind));
            addValley(id, from, to, sections, entries);
        }
    }

    private static Section measure(HydrologyInput in, ErosionState st, FluvialReader reader, ChannelNetwork.Stream stream,
                                   int streamId, double[] arc, double at, BlockSample sample, BlockSample probe) {
        double x = ChannelNetwork.valueAt(stream.x, arc, at), z = ChannelNetwork.valueAt(stream.z, arc, at);
        int ix = (int) Math.round(x), iz = (int) Math.round(z);
        double raw = in.blockBase.source().height(ix, iz);
        if (!Double.isFinite(raw)) return null;
        reader.sample(ix, iz, raw, sample);
        if (!sample.owned) return null;
        int q = Math.min(arc.length - 2, ChannelNetwork.atOrBefore(arc, at));
        double dx = stream.x[q + 1] - stream.x[q], dz = stream.z[q + 1] - stream.z[q];
        double len = Math.hypot(dx, dz);
        if (!(len > 0)) return null;
        double nx = -dz / len, nz = dx / len;
        double width = ChannelNetwork.valueAt(stream.width, arc, at);
        double bed = ChannelNetwork.valueAt(stream.bed, arc, at);
        double bank = ChannelNetwork.valueAt(stream.water, arc, at) + in.network.freeboard;
        int node = stream.nodes[Math.max(0, Math.min(stream.nodes.length - 1,
            (int) Math.round(ChannelNetwork.valueAt(stream.param, arc, at))))];
        double cover = st.alluvium == null ? 0 : st.alluvium[node];
        // Native cover never exceeds alluviumMax. Use the exact opening balance when the solve retained it.
        double opening = st.openingNativeCover == null ? in.erosion.alluviumMax : st.openingNativeCover[node];
        double incision = Math.max(0, raw - opening - (sample.height - cover));
        double left = floor(in, reader, x, z, nx, nz, width, bank, streamId, probe);
        double right = floor(in, reader, x, z, -nx, -nz, width, bank, streamId, probe);
        return new Section(new ValleyClassification.Station(at, x, z, bed, incision, cover,
            ChannelNetwork.clamp01(reader.sideHardness(ix, iz)), st.epochDrivers.bankResistance(node), width, left + right),
            left, right, nx, nz);
    }

    private static double floor(HydrologyInput in, FluvialReader reader, double x, double z, double nx, double nz,
                                double width, double bank, int streamId, BlockSample probe) {
        double last = 0;
        double step = Math.max(1.0, width * 0.5);
        for (double d = Math.min(step, width * 2); d <= width * 2; d += step) {
            int ix = (int) Math.round(x + nx * d), iz = (int) Math.round(z + nz * d);
            double raw = in.blockBase.source().height(ix, iz);
            if (!Double.isFinite(raw)) break;
            reader.sample(ix, iz, raw, probe);
            if (!probe.owned || probe.height > bank + 0.5
                    || Double.isFinite(probe.water) && (probe.landform != BlockSample.CHANNEL || probe.stream != streamId)) break;
            last = d;
        }
        return last;
    }

    private static void addValley(long id, double from, double to, List<Section> sections,
                                  List<PointMembershipIndex.Entry> entries) {
        for (int q = 0; q + 1 < sections.size(); q++) {
            Section a = sections.get(q), b = sections.get(q + 1);
            var sa = a.station();
            var sb = b.station();
            double first = Math.max(from, sa.arc()), last = Math.min(to, sb.arc());
            if (!(last > first)) continue;
            double t0 = (first - sa.arc()) / (sb.arc() - sa.arc()), t1 = (last - sa.arc()) / (sb.arc() - sa.arc());
            double ca = (a.left() - a.right()) * 0.5, cb = (b.left() - b.right()) * 0.5;
            double ax = sa.x() + ca * a.nx(), az = sa.z() + ca * a.nz();
            double bx = sb.x() + cb * b.nx(), bz = sb.z() + cb * b.nz();
            double x0 = mix(ax, bx, t0), z0 = mix(az, bz, t0), x1 = mix(ax, bx, t1), z1 = mix(az, bz, t1);
            double r0 = mix(sa.floorWidth(), sb.floorWidth(), t0) * 0.5;
            double r1 = mix(sa.floorWidth(), sb.floorWidth(), t1) * 0.5;
            if ((x0 != x1 || z0 != z1) && (r0 > 0 || r1 > 0)) {
                entries.add(new PointMembershipIndex.Entry(Membership.VALLEY, id, q,
                    new PointMembershipIndex.Band(x0, z0, x1, z1, r0, r1)));
            }
        }
    }

    private static double mix(double a, double b, double t) {
        return a + t * (b - a);
    }
}
