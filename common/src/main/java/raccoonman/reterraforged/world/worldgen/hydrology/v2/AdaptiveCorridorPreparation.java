package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongPredicate;

/** Selects post-capture flow edges whose exact subgrid corridor can be refined. */
public final class AdaptiveCorridorPreparation implements AdaptiveEpochInput.CorridorCandidates {
    @FunctionalInterface
    public interface Support {
        /** Null when the exact owned, grade and water support for the edge is unavailable. */
        FineCorridor.Field forEdge(AdaptiveDrainage.Snapshot flow, ErosionState state, int from, int to);
    }

    private final ChannelNetwork.Parameters profile;
    private final Support support;
    private final int sectionLimit;
    private final SolveControl control;

    public AdaptiveCorridorPreparation(ChannelNetwork.Parameters profile, Support support, int sectionLimit,
                                       SolveControl control) {
        this.profile = Objects.requireNonNull(profile, "channel profile");
        this.support = Objects.requireNonNull(support, "exact corridor support");
        this.control = Objects.requireNonNull(control, "solve control");
        if (sectionLimit < 1) throw new IllegalArgumentException("missing admitted fine corridor section limit");
        this.sectionLimit = sectionLimit;
    }

    @Override
    public List<AdaptiveEpochInput.Candidate> select(AdaptiveDrainage.Snapshot flow, ErosionState state) {
        return select(flow, state, Set.of());
    }

    @Override
    public List<AdaptiveEpochInput.Candidate> select(AdaptiveDrainage.Snapshot flow, ErosionState state, Set<Long> inherited) {
        LongPredicate committed = inherited::contains;
        if (!(flow instanceof RegularFlow regular)) return select(flow, state, committed);
        if (state.epochDrivers == null || state.alluvium == null) return List.of();
        var candidates = new ArrayList<AdaptiveEpochInput.Candidate>();
        // Every other node fails the first tests of the survey.
        regular.corridorSources(profile.areaChannel, inherited, control,
            (from, to) -> survey(flow, state, from, committed, candidates));
        return List.copyOf(candidates);
    }

    @Override
    public List<AdaptiveEpochInput.Candidate> select(AdaptiveDrainage.Snapshot flow, ErosionState state,
                                                    LongPredicate inherited) {
        if (state.epochDrivers == null || state.alluvium == null) return List.of();
        var candidates = new ArrayList<AdaptiveEpochInput.Candidate>();
        for (int from = 0; from < flow.nodeCount(); from++) {
            if ((from & 1023) == 0) control.check();
            survey(flow, state, from, inherited, candidates);
        }
        return List.copyOf(candidates);
    }

    private void survey(AdaptiveDrainage.Snapshot flow, ErosionState state, int from, LongPredicate inherited,
                        List<AdaptiveEpochInput.Candidate> candidates) {
        int to = flow.receiver(from);
        if (to < 0 || !flow.owned(from) || !flow.owned(to)) return;
        // Below threshold, survey only a previously committed regular reach. FineCorridor.target
        // still prevents new migration and EpochPlanform.bind checks both anchors and the basin.
        boolean below = flow.weightedArea(from) < profile.areaChannel;
        if (below && (!(flow instanceof RegularFlow) || !inherited.test(flow.nodeKey(from)))) return;
        var head = materialAt(state, flow.x(from), flow.z(from));
        var tail = materialAt(state, flow.x(to), flow.z(to));
        if (head == null || tail == null) return;
        double drop = (double) flow.elevation(from) - flow.elevation(to);
        double length = Math.hypot(flow.x(to) - flow.x(from), flow.z(to) - flow.z(from));
        if (!(drop >= 0 && length > 0) || flow.elevation(to) - profile.freeboard < state.seaLevel) return;
        var reach = new FineCorridor.Reach(flow.nodeKey(from), from, to, profile.baseWidth(flow.weightedArea(from)),
            profile.baseWidth(flow.weightedArea(to)), flow.elevation(from) - profile.freeboard,
            flow.elevation(to) - profile.freeboard, drop / length, Math.min(head.cover(), tail.cover()),
            Math.max(head.resistance(), tail.resistance()));
        if (!below && FineCorridor.target(reach, flow.weightedArea(from), profile.areaChannel) == 0 &&
            !inherited.test(reach.id())) return;
        var field = support.forEdge(flow, state, from, to);
        if (field == null) return;
        if (flow instanceof RegularFlow) field = new RegularCorridors.MaterialField(state, field);
        double width = Math.max(reach.startWidth(), reach.endWidth());
        double depth = profile.baseDepth(Math.max(flow.weightedArea(from), flow.weightedArea(to)), width);
        candidates.add(new AdaptiveEpochInput.Candidate(reach, field, sectionLimit, depth,
            1 + Math.max(0, profile.widthVariation)));
    }

    private record Materials(double cover, double resistance) {}

    private static Materials materialAt(ErosionState state, double x, double z) {
        var lattice = state.lattice;
        double u = (x - state.epochOriginX) / lattice.spacing;
        double v = (z - state.epochOriginZ) / lattice.spacing;
        int left = (int) Math.floor(u), right = (int) Math.ceil(u);
        int top = (int) Math.floor(v), bottom = (int) Math.ceil(v);
        if (left < 0 || right >= lattice.width || top < 0 || bottom >= lattice.height) return null;
        double cover = Double.POSITIVE_INFINITY, resistance = 0.0;
        for (int row = top; row <= bottom; row++) {
            for (int col = left; col <= right; col++) {
                int node = row * lattice.width + col;
                if (!state.active(node) || (state.flags[node] & (NodeFlags.LAKE | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED)) != 0
                    || state.floorRecord != null && state.floorRecord.step(node) != 0) return null;
                cover = Math.min(cover, state.alluvium[node]);
                resistance = Math.max(resistance, state.epochDrivers.bankResistance(node));
            }
        }
        return new Materials(cover, resistance);
    }
}
