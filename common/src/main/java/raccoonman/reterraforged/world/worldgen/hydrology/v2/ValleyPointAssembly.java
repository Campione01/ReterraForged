package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.TreeSet;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Valley;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ValleyStations.Section;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ValleyStations.Walk;

/** Projects the final active lines and classified floor windows into immutable point geometry. */
final class ValleyPointAssembly {
    private static final Valley[] CLASSES = Valley.values();
    /** Stations measured together. A stream is never split, so a window can hold more. */
    private static final int WINDOW = 8192;

    /** What one stream adds, in the order of the facts. The walks of a part are measured before it is committed. */
    private record Line(int stream, double[] arc, int basin, List<Part> parts) {}
    private record Part(int reach, int outlet, double from, double to, List<Walk> walks) {}

    private ValleyPointAssembly() {}

    static LandformFacts compile(HydrologyInput input, ErosionState state, FlowRouting flow, ChannelNetwork network,
                                 StoredForm finalForm, SolveControl control) {
        return compile(input, state, flow, network, finalForm, WINDOW, control);
    }

    /** The number of stations measured together does not show in the facts. */
    static LandformFacts compile(HydrologyInput input, ErosionState state, FlowRouting flow, ChannelNetwork network,
                                 StoredForm finalForm, int stationsTogether, SolveControl control) {
        var active = new ArrayList<LandformFacts.ActivePiece>();
        var valleys = new ArrayList<LandformFacts.ValleyRun>();
        var entries = new ArrayList<PointMembershipIndex.Entry>();
        var outlets = new HashMap<Integer, Integer>();
        var vectors = finalForm.vectors;
        var reader = new FluvialReader(finalForm);
        var history = finalForm.epochHistory();
        var events = new java.util.HashSet<Long>();
        for (var event : history.events()) {
            if (event.receipt().kind() == Round6Contracts.EventKind.CAPTURE) events.add(event.receipt().reachKey());
        }
        try (var stations = new ValleyStations(input, state, reader, control)) {
            for (int next = 0; next < network.streams.size(); ) {
                var window = new ArrayList<Line>();
                var walks = new ArrayList<Walk>();
                for (int count = 0; next < network.streams.size() && count < stationsTogether; next++) {
                    control.check();
                    var line = plan(input, state, flow, network, next, outlets, history.phases(), events);
                    window.add(line);
                    for (var part : line.parts()) {
                        for (var walk : part.walks()) {
                            walks.add(walk);
                            count += walk.stations();
                        }
                    }
                }
                stations.measure(walks);
                for (var line : window) {
                    control.check();
                    commit(input, network, vectors, line, active, valleys, entries, control);
                }
            }
        }
        return LandformFacts.of(List.of(), valleys, entries, active);
    }

    private static Line plan(HydrologyInput input, ErosionState state, FlowRouting flow, ChannelNetwork network, int s,
                             HashMap<Integer, Integer> outlets, List<EpochHistoryFacts.Phase> phases, java.util.Set<Long> events) {
        var stream = network.streams.get(s);
        double[] arc = arc(stream.x, stream.z);
        int basin = outlet(flow, stream.endNode, outlets);
        var parts = new ArrayList<Part>();
        int first = 0;
        for (int index = 0; index < stream.reaches.length; index++) {
            var reach = network.reaches.get(stream.reaches[index]);
            int end = first + reach.nodes.length;
            int outlet = outlet(flow, reach.endNode, outlets);
            double a = atParam(stream, arc, first);
            double b = atParam(stream, arc, end);
            if (outlet >= 0 && ActiveChannelSelection.legalMouth(state, outlet)) {
                // All visible vectors have an active parent, including the explicit mouth and lake extensions.
                double visibleA = index == 0 ? 0.0 : a;
                double visibleB = index == stream.reaches.length - 1 ? arc[arc.length - 1] : b;
                var valley = stream.forkStation < 0 ? reach : network.reaches.get(reach.downstreamReach);
                parts.add(new Part(valley.nodes[0], outlet, visibleA, visibleB,
                    input.blockBase != null && state.epochDrivers != null && b - a >= 2 * input.spacing
                        ? walks(input, stream, s, reach, first, outlet, arc, a, b, phases, events) : List.of()));
            }
            first = end;
        }
        return new Line(s, arc, basin >= 0 && ActiveChannelSelection.legalMouth(state, basin) ? basin : -1, parts);
    }

    private static void commit(HydrologyInput input, ChannelNetwork network, ChannelVectors vectors, Line line,
                               List<LandformFacts.ActivePiece> active, List<LandformFacts.ValleyRun> valleys,
                               List<PointMembershipIndex.Entry> entries, SolveControl control) {
        int s = line.stream();
        double[] storedArc = retainedArc(vectors, s, network.streams.get(s), line.arc());
        if (line.basin() >= 0) addBasin(vectors, s, line.basin(), entries);
        for (var part : line.parts()) {
            addActive(vectors, s, part.reach(), part.outlet(), part.from(), part.to(), storedArc, active, entries);
            for (var walk : part.walks()) {
                evaluate(input, walk, valleys, entries, control);
                walk.sections = null;
            }
        }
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

    private static List<Walk> walks(HydrologyInput in, ChannelNetwork.Stream stream, int streamId, ChannelNetwork.Reach reach,
                                    int firstNode, int outlet, double[] arc, double start, double end,
                                    List<EpochHistoryFacts.Phase> phases, java.util.Set<Long> events) {
        var cuts = new TreeSet<Double>();
        cuts.add(start);
        cuts.add(end);
        for (int i = 1; i < reach.nodes.length; i++) {
            if (events.contains((long) reach.nodes[i])) cuts.add(atParam(stream, arc, firstNode + i));
        }
        var lineage = lineage(reach.nodes[0], outlet, stream, arc, start, end, phases);
        var walks = new ArrayList<Walk>();
        double a = start;
        for (double b : cuts.tailSet(start, false)) {
            if (b - a >= 2 * in.spacing) {
                walks.add(new Walk(stream, streamId, reach.nodes[0], outlet, arc, a, b, lineage, in.spacing));
            }
            a = b;
        }
        return walks;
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

    private static void evaluate(HydrologyInput in, Walk walk, List<LandformFacts.ValleyRun> runs,
                                 List<PointMembershipIndex.Entry> entries, SolveControl control) {
        var sections = new ArrayList<Section>(walk.stations());
        for (Section section : walk.sections) {
            if (section == null) {
                appendRuns(in, walk.reach, walk.outlet, sections, walk.lineage, runs, entries, control);
                sections.clear();
            } else sections.add(section);
        }
        appendRuns(in, walk.reach, walk.outlet, sections, walk.lineage, runs, entries, control);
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
