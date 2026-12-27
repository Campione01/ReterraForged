package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntToDoubleFunction;

/** Binds epoch planform to exact refined Flow supports and carries only geometry accepted by the owner. */
final class EpochPlanform {
    private static final double LOW_GRADE = 0.02;

    private EpochPlanform() {}

    record Prepared(AdaptiveDrainage.Snapshot flow, AdaptiveDrainage.Source source, ErosionState state,
                    List<Edge> edges, double activeArea, double eligibleBlocks) {}

    record Result(List<FineCorridor.Span> corridors, Map<Long, Route> routes,
                  List<EntrenchedPlanform.IncisedLineage> incision,
                  List<EntrenchedPlanform.IncisedLineage> endedIncision,
                  double eligibleBlocks, int movedStations, int rejectedMigrations,
                  double maxDisplacement, double maxFraction, int cutoffAttempts, int cutoffs) {}

    private record Edge(AdaptiveEpochInput.Candidate candidate, FineCorridor.Span span,
                        long basin, boolean migratable) {
        FineCorridor.Reach owner() { return candidate.reach(); }
        FineCorridor.Field support() { return candidate.support(); }
        int sectionLimit() { return candidate.sectionLimit(); }
        long id() { return owner().id(); }
        int from() { return owner().from(); }
        int to() { return owner().to(); }
    }

    private record Phase(EntrenchedPlanform.EarlierBend bend, double[] cutDepth, boolean incising) {}

    private record Route(Planform.EpochReach axis, FineCorridor.Span span, Phase phase,
                         EntrenchedPlanform.IncisedLineage incision) {}

    private record Bound(Edge edge, EpochPlanformCorridor corridor) {}

    static Prepared prepare(AdaptiveEpochInput input, AdaptiveDrainage.Snapshot flow, ErosionState state,
                            SolveControl control) {
        return prepare(input, flow, state, null, control);
    }

    static Prepared prepare(AdaptiveEpochInput input, AdaptiveDrainage.Snapshot flow, ErosionState state,
                            Result previous, SolveControl control) {
        if (input.corridors() == null) {
            return new Prepared(flow, input.domain().source(), state, List.of(), input.channelArea(), 0);
        }
        var candidates = new ArrayList<>(input.corridors().select(flow, state,
            previous == null ? java.util.Set.<Long>of() : previous.routes().keySet()));
        candidates.sort(Comparator.comparingLong(candidate -> candidate.reach().id()));
        var edges = new ArrayList<Edge>();
        var supports = new java.util.HashSet<Integer>();
        long lastId = -1;
        double eligible = 0;
        for (var candidate : candidates) {
            control.check();
            var owner = candidate.reach();
            if (owner.id() <= lastId) throw new IllegalArgumentException("duplicate fine-corridor reach " + owner.id());
            lastId = owner.id();
            var span = FineCorridor.refine(flow, owner, candidate.support(), input.channelArea(),
                candidate.sectionLimit(), control);
            var old = previous == null ? null : previous.routes().get(owner.id());
            if (span == null || span.spacing() == 0 && old == null) continue;
            if (!supports.add(owner.from())) throw new IllegalArgumentException("overlapping fine-corridor parent support");
            long basin = flow.basinKey(owner.from());
            boolean migratable = span.spacing() != 0 && span.size() >= 3 && owner.slope() <= LOW_GRADE;
            if (basin < 0) continue;
            edges.add(new Edge(candidate, span, basin, migratable));
            if (migratable) {
                for (int i = 1; i < span.size(); i++) {
                    eligible += Math.hypot(span.x(i) - span.x(i - 1), span.z(i) - span.z(i - 1));
                }
            }
        }
        return new Prepared(flow, input.domain().source(), state, List.copyOf(edges), input.channelArea(), eligible);
    }

    static Result advance(Prepared prepared, Result previous, Planform.Parameters p, Round6Contracts.Settings settings,
                          Round6Contracts.ReliefHistory relief, EpochEventHistory history, SolveControl control,
                          EpochPlanformCorridor.Workspace workspace) {
        try {
            var lines = new EpochPlanformCorridor.Index(prepared.flow(), prepared.activeArea(), control, workspace);
            return advanceIndexed(prepared, previous, p, settings, relief, history, control, lines);
        } finally {
            control.liveIndex(null);
        }
    }

    private static Result advanceIndexed(Prepared prepared, Result previous, Planform.Parameters p, Round6Contracts.Settings settings,
                                         Round6Contracts.ReliefHistory relief, EpochEventHistory history, SolveControl control,
                                         EpochPlanformCorridor.Index lines) {
        var key = prepared.flow().key();
        var bindings = new LinkedHashMap<Long, Bound>();
        var next = bind(prepared, previous, lines, bindings, control);
        var eligible = new ArrayList<Planform.EpochReach>();
        int moved = 0, rejected = 0;
        double maxStep = 0, maxFraction = 0;
        for (var bound : bindings.values()) {
            control.check();
            var edge = bound.edge();
            var current = next.get(edge.id());
            var phase = measurePhase(current, prepared, relief);
            var incision = measureIncision(current, phase, prepared, relief);
            if (edge.migratable() && (phase == null || !phase.incising())) {
                var move = Planform.migrateEpoch(key, current.axis(), p, settings, bound.corridor());
                var changed = move.movedStations() == 0 ? null
                    : survey(prepared, edge, move.reach(), move.reach()::along);
                if (changed != null) {
                    var accepted = new Planform.EpochMigration(key, move.entry(), changed, move.movedStations(),
                        move.maximumStep(), move.maximumFraction(), false);
                    var bend = EntrenchedPlanform.earlierBend(accepted, LOW_GRADE);
                    phase = bend == null ? null : new Phase(bend, new double[changed.size()], false);
                    incision = null;
                    current = new Route(changed, pack(edge, changed, current.span().spacing()), phase, null);
                    lines.put(edge.from(), changed);
                    moved += move.movedStations();
                    maxStep = Math.max(maxStep, move.maximumStep());
                    maxFraction = Math.max(maxFraction, move.maximumFraction());
                } else if (move.rejected() || move.movedStations() != 0) {
                    rejected++;
                }
                eligible.add(current.axis());
            }
            next.put(edge.id(), new Route(current.axis(), current.span(), phase, incision));
        }

        history.eligibleLength(Planform.eligibleLength(eligible));
        var cutoffs = EpochPlanformMotion.cutoffEpoch(eligible, p, cutoffCorridors(bindings), history,
            (shortened, former, first, last) -> {
                var current = next.get(shortened.reach);
                var edge = bindings.get(shortened.reach).edge();
                var packed = pack(edge, shortened, current.span().spacing());
                if (!history.stageCutoff(key, shortened.reach, shortened.basin, former, shortened)) return false;
                next.put(shortened.reach, new Route(shortened, packed, null, null));
                lines.put(edge.from(), shortened);
                return true;
            });
        return result(previous, next, cutoffs.eligibleBlocks(), moved, rejected, maxStep, maxFraction,
            cutoffs.attempted(), cutoffs.committed());
    }

    /** Recheck the committed path on finishing Flow without spending a migration or cutoff. */
    static Result rebind(Prepared prepared, Result previous, SolveControl control, EpochPlanformCorridor.Workspace workspace) {
        Map<Long, Route> next;
        try {
            var lines = new EpochPlanformCorridor.Index(prepared.flow(), prepared.activeArea(), control, workspace);
            next = bind(prepared, previous, lines, new LinkedHashMap<>(), control);
        } finally {
            control.liveIndex(null);
        }
        return result(previous, next, previous.eligibleBlocks(), previous.movedStations(),
            previous.rejectedMigrations(), previous.maxDisplacement(), previous.maxFraction(),
            previous.cutoffAttempts(), previous.cutoffs());
    }

    private static Map<Long, Route> bind(Prepared prepared, Result previous, EpochPlanformCorridor.Index lines,
                                         Map<Long, Bound> bindings, SolveControl control) {
        var next = new LinkedHashMap<Long, Route>();
        for (var edge : prepared.edges()) {
            control.check();
            var corridor = new EpochPlanformCorridor(edge.candidate(), lines, control);
            var old = previous == null ? null : previous.routes().get(edge.id());
            var span = edge.span();
            Route route = null;
            if (old != null && old.axis().basin == edge.basin() && old.span().from() == span.from() &&
                old.span().to() == span.to() && old.axis().size() - 1 <= edge.sectionLimit()) {
                var live = survey(prepared, edge, old.axis(), old.axis()::along);
                if (live != null && EpochPlanformMotion.legalEpochLine(live, corridor)) {
                    route = new Route(live, pack(edge, live, old.span().spacing()), old.phase(), old.incision());
                }
            }
            if (route == null && span.spacing() != 0) {
                var live = survey(prepared, edge, span, span::along);
                if (live != null && EpochPlanformMotion.legalEpochLine(live, corridor)) {
                    route = new Route(live, span, null, null);
                }
            }
            if (route == null) continue;
            lines.put(edge.from(), route.axis());
            next.put(edge.id(), route);
            bindings.put(edge.id(), new Bound(edge, corridor));
        }
        return next;
    }

    private static Planform.EpochCorridor cutoffCorridors(Map<Long, Bound> bindings) {
        return new Planform.EpochCorridor() {
            @Override public double permittedMove(long reach, int i, double x, double z, double dx, double dz) {
                throw new IllegalStateException("cutoff pass does not relocate stations");
            }

            @Override public boolean permitsSegment(Planform.EpochReach reach, int first, int last,
                                                     double ax, double az, double bx, double bz) {
                return bindings.get(reach.reach).corridor().permitsSegment(reach, first, last, ax, az, bx, bz);
            }
        };
    }

    private static Result result(Result previous, Map<Long, Route> routes, double eligible, int moved, int rejected,
                                 double maxStep, double maxFraction, int attempts, int cutoffs) {
        var corridors = new ArrayList<FineCorridor.Span>();
        var incision = new ArrayList<EntrenchedPlanform.IncisedLineage>();
        var ended = new ArrayList<EntrenchedPlanform.IncisedLineage>();
        if (previous != null) {
            ended.addAll(previous.endedIncision());
            for (var old : previous.incision()) {
                var current = routes.get(old.later().reach);
                if (current == null || current.incision() == null || current.incision().earlier() != old.earlier()) ended.add(old);
            }
        }
        for (var route : routes.values()) {
            corridors.add(route.span());
            if (route.incision() != null) {
                var live = route.incision();
                ended.removeIf(old -> old.earlier() == live.earlier());
                incision.add(live);
            }
        }
        return new Result(List.copyOf(corridors), Map.copyOf(routes), List.copyOf(incision), List.copyOf(ended),
            eligible, moved, rejected, maxStep, maxFraction, attempts, cutoffs);
    }

    /** Re-samples the current material and grade on the saved longitudinal section partition. */
    private static Planform.EpochReach survey(Prepared prepared, Edge edge, Round6Contracts.Span path,
                                              IntToDoubleFunction station) {
        int n = path.size();
        var owner = edge.owner();
        var flow = prepared.flow();
        var values = new double[8][n];
        var anchors = new long[n];
        java.util.Arrays.fill(anchors, Round6Contracts.NO_KEY);
        anchors[0] = flow.nodeKey(owner.from());
        anchors[n - 1] = flow.nodeKey(owner.to());
        for (int i = 0; i < n; i++) {
            int anchor = i == 0 ? owner.from() : i == n - 1 ? owner.to() : -1;
            double x = anchor < 0 ? path.x(i) : flow.x(anchor);
            double z = anchor < 0 ? path.z(i) : flow.z(anchor);
            double along = station.applyAsDouble(i);
            if (i > 0 && x == values[0][i - 1] && z == values[1][i - 1]) return null;
            double ground = edge.support().ground(x, z);
            var section = EpochPlanformCorridor.material(prepared.state(), x, z);
            if (!Double.isFinite(ground) || section == null) return null;
            values[0][i] = x;
            values[1][i] = z;
            values[2][i] = ground;
            values[3][i] = EpochPlanformCorridor.lerp(owner.startWater(), owner.endWater(), along);
            values[4][i] = EpochPlanformCorridor.lerp(owner.startWidth(), owner.endWidth(), along);
            values[5][i] = section.cover();
            values[6][i] = section.resistance();
            values[7][i] = along;
        }
        return new Planform.EpochReach(owner.id(), edge.basin(), values[0], values[1], values[2], values[3],
            values[4], values[5], values[6], anchors, values[7]);
    }

    private static FineCorridor.Span pack(Edge edge, Planform.EpochReach axis, int inheritedSpacing) {
        int n = axis.size(), stride = FineCorridor.Span.STRIDE;
        double[] data = new double[n * stride], area = new double[n - 1];
        var source = edge.span();
        int original = 0;
        for (int i = 0; i < n; i++) {
            int at = i * stride;
            data[at] = axis.x(i);
            data[at + 1] = axis.z(i);
            data[at + 2] = axis.ground(i);
            data[at + 3] = axis.water(i);
            data[at + 4] = axis.fullWidth(i);
            data[at + 5] = axis.along(i);
            if (i == 0 || original < 0) continue;
            while (original + 1 < source.size() && source.along(original + 1) <= axis.along(i)) {
                area[i - 1] += source.area(original++);
            }
            if (source.along(original) != axis.along(i)) original = -1;
        }
        if (original < 0) {
            double sum = 0, parent = 0;
            for (int i = 0; i < area.length; i++) {
                area[i] = edge.support().ownedArea(edge.from(), axis.along(i), axis.along(i + 1));
                sum += area[i];
            }
            for (int i = 0; i + 1 < source.size(); i++) parent += source.area(i);
            if (Math.abs(sum - parent) > 4 * Math.ulp(parent)) {
                throw new IllegalStateException("planform does not conserve owning area at " + source.from());
            }
        }
        int spacing = inheritedSpacing == 0 ? source.spacing() : inheritedSpacing;
        return FineCorridor.Span.restore(axis.reach, source.from(), source.to(), spacing, data, area);
    }

    private static Phase measurePhase(Route current, Prepared prepared, Round6Contracts.ReliefHistory relief) {
        var phase = current.phase();
        var reach = current.axis();
        if (phase == null || EntrenchedPlanform.inheritedRoute(phase.bend(), reach) == null) return null;
        double[] cut = phase.cutDepth().clone();
        double[] raw = datum(prepared, reach);
        if (raw == null) return null;
        boolean lowering = false;
        double rise = relief.scaleAt(prepared.flow().key().epoch()) - relief.scaleAt(phase.bend().key().epoch());
        for (int i = 0; i < cut.length; i++) {
            var section = EpochPlanformCorridor.material(prepared.state(), reach.x(i), reach.z(i));
            if (section == null) return null;
            cut[i] += section.incised();
            lowering |= section.incised() > 0 && phase.bend().geometry().ground(i)
                + rise * Math.max(0, raw[i] - prepared.state().seaLevel) > reach.ground(i);
        }
        boolean incising = phase.incising() || lowering && (rise > 0 || EntrenchedPlanform.grade(reach) > LOW_GRADE
            || EntrenchedPlanform.grade(reach) > phase.bend().grade() + 0.002);
        return new Phase(phase.bend(), cut, incising);
    }

    private static EntrenchedPlanform.IncisedLineage measureIncision(Route current, Phase phase, Prepared prepared,
                                                                   Round6Contracts.ReliefHistory relief) {
        if (phase == null || !phase.incising()) return null;
        var reach = current.axis();
        double[] area = new double[reach.size()], cut = new double[reach.size()];
        double[] raw = datum(prepared, reach);
        if (raw == null) return null;
        for (int i = 0; i + 1 < area.length; i++) {
            double section = Math.min(current.span().area(i), reach.segmentLength(i)
                * 0.5 * (reach.fullWidth(i) + reach.fullWidth(i + 1)));
            area[i] += 0.5 * section;
            area[i + 1] += 0.5 * section;
        }
        for (int i = 0; i < area.length; i++) cut[i] = area[i] * phase.cutDepth()[i];
        return EntrenchedPlanform.incised(phase.bend(), prepared.flow().key(), reach, relief,
            prepared.state().seaLevel, raw, area, cut);
    }

    private static double[] datum(Prepared prepared, Planform.EpochReach reach) {
        var raw = new double[reach.size()];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = EpochPlanformCorridor.raw(prepared.source(), reach.x(i), reach.z(i));
            if (!Double.isFinite(raw[i])) return null;
        }
        return raw;
    }
}
