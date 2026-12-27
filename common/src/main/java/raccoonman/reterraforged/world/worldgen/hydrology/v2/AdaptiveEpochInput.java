package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Supplies exact preparation data to the optional Delta 8 epoch flow and corridor planner. Null coverage probes keep the
 * coverage publication on the solving thread. */
public record AdaptiveEpochInput(String domainKey, AdaptiveDrainage.Domain domain, EpochSurface surface,
                                 CorridorCandidates corridors, double channelArea, ShoreFacts shore, ExactFinish exactFinish,
                                 NativeStrata.Input strata, CoverageProbes coverage) {
    public AdaptiveEpochInput(String domainKey, AdaptiveDrainage.Domain domain, EpochSurface surface,
                              CorridorCandidates corridors, double channelArea, ShoreFacts shore, ExactFinish exactFinish) {
        this(domainKey, domain, surface, corridors, channelArea, shore, exactFinish, null, null);
    }

    public AdaptiveEpochInput(String domainKey, AdaptiveDrainage.Domain domain, EpochSurface surface,
                              CorridorCandidates corridors, double channelArea, ShoreFacts shore, ExactFinish exactFinish,
                              NativeStrata.Input strata) {
        this(domainKey, domain, surface, corridors, channelArea, shore, exactFinish, strata, null);
    }

    public AdaptiveEpochInput withStrata(NativeStrata.Input value) {
        return new AdaptiveEpochInput(domainKey, domain, surface, corridors, channelArea, shore, exactFinish,
            Objects.requireNonNull(value), coverage);
    }

    /** The probes must belong to the source of {@link #domain}. */
    public AdaptiveEpochInput withCoverage(CoverageProbes value) {
        return new AdaptiveEpochInput(domainKey, domain, surface, corridors, channelArea, shore, exactFinish, strata, value);
    }

    public AdaptiveEpochInput(String domainKey, AdaptiveDrainage.Domain domain, EpochSurface surface,
                              CorridorCandidates corridors, double channelArea) {
        this(domainKey, domain, surface, corridors, channelArea, null, null);
    }

    public AdaptiveEpochInput(String domainKey, AdaptiveDrainage.Domain domain, EpochSurface surface,
                              CorridorCandidates corridors, double channelArea, ShoreFacts shore) {
        this(domainKey, domain, surface, corridors, channelArea, shore, null);
    }

    /** Synchronous read-only view of the proposed working surface on exact subgrid support. */
    @FunctionalInterface
    public interface EpochSurface {
        AdaptiveDrainage.Surface bind(ErosionState state, Round6Contracts.Topology topology);

        /** The last reroute and its corridor reads have drained. Publication still needs the coverage input. */
        default void endRouting() {}
    }

    @FunctionalInterface
    public interface CorridorCandidates {
        List<Candidate> select(AdaptiveDrainage.Snapshot flow, ErosionState state);

        /** Allows the native producer to recheck committed geometry after its initial meander phase. */
        default List<Candidate> select(AdaptiveDrainage.Snapshot flow, ErosionState state,
                                       java.util.function.LongPredicate inherited) {
            return select(flow, state);
        }

        /** The same candidates in the same order, for a caller that can name the committed reaches. */
        default List<Candidate> select(AdaptiveDrainage.Snapshot flow, ErosionState state, java.util.Set<Long> inherited) {
            return select(flow, state, (java.util.function.LongPredicate) inherited::contains);
        }
    }

    @FunctionalInterface
    public interface ShoreFacts {
        LakeShoreRefinement refine(FluvialReader baseline, ErosionState state, SolveControl control);
    }

    /** Native contact, material and water are finalized with the same block quantizer as placement. */
    @FunctionalInterface
    public interface ExactFinish {
        BlockFacts compile(StoredForm form, ErosionState state, SolveControl control);
    }

    public record Candidate(FineCorridor.Reach reach, FineCorridor.Field support, int sectionLimit,
                            double cutoffDepth, double cutoffWidthScale) {
        public Candidate(FineCorridor.Reach reach, FineCorridor.Field support, int sectionLimit) {
            this(reach, support, sectionLimit, Double.POSITIVE_INFINITY, 1);
        }

        public Candidate {
            Objects.requireNonNull(reach, "reach");
            Objects.requireNonNull(support, "support");
            if (sectionLimit < 1) throw new IllegalArgumentException("positive corridor section limit required");
            if (!(cutoffDepth > 0) || !(cutoffWidthScale >= 1 && Double.isFinite(cutoffWidthScale))) {
                throw new IllegalArgumentException("invalid cutoff cross section");
            }
        }
    }

    public AdaptiveEpochInput {
        if (domainKey == null || domainKey.isBlank()) throw new IllegalArgumentException("adaptive domain identity required");
        Objects.requireNonNull(domain, "domain");
        Objects.requireNonNull(surface, "surface");
        if (!(channelArea > 0.0) || !Double.isFinite(channelArea)) throw new IllegalArgumentException("channel area");
    }

    List<FineCorridor.Span> refine(AdaptiveDrainage.Snapshot flow, ErosionState state, SolveControl control) {
        if (corridors == null) return List.of();
        var candidates = new ArrayList<>(corridors.select(flow, state));
        candidates.sort(Comparator.comparingLong(candidate -> candidate.reach.id()));
        var seenReach = new HashSet<Long>();
        var usedSupport = new HashSet<Integer>();
        var spans = new ArrayList<FineCorridor.Span>();
        for (var candidate : candidates) {
            var reach = candidate.reach;
            if (!seenReach.add(reach.id())) throw new IllegalArgumentException("duplicate fine-corridor reach " + reach.id());
            var span = FineCorridor.refine(flow, reach, candidate.support, channelArea, candidate.sectionLimit, control);
            if (span == null || span.spacing() == 0) continue;
            if (!usedSupport.add(reach.from())) throw new IllegalArgumentException("overlapping fine-corridor parent support");
            spans.add(span);
        }
        return List.copyOf(spans);
    }
}
