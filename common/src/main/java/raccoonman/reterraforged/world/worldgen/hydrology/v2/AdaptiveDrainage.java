package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.ref.Reference;
import java.util.List;
import java.util.Objects;
import java.util.function.LongConsumer;

/** A solve-local hierarchy over exact owned terrain and explicitly admitted terminals. */
public final class AdaptiveDrainage extends EvolutionEngine {
    public record Profile(int coarse, int middle, int thalweg) {
        public Profile {
            if ((coarse != 128 && coarse != 256) || (middle != 32 && middle != 64)
                    || (thalweg != 4 && thalweg != 8)) {
                throw new IllegalArgumentException("unsupported adaptive sampling profile");
            }
        }

        /** Edge in blocks of the squares of this profile that a regular grid of the given spacing moves its material between. */
        public int square(int spacing) { return spacing == 1 ? thalweg : spacing == thalweg ? middle : coarse; }

        /** Whether a node at block {@code at} has a neighbour on this axis in another square of the given edge. */
        public static boolean besideSquare(long at, int spacing, int square) {
            long own = Math.floorDiv(at, (long) square);
            return Math.floorDiv(at - spacing, (long) square) != own || Math.floorDiv(at + spacing, (long) square) != own;
        }
    }

    /** World block bounds, inclusive at the low edges and exclusive at the high edges. */
    public record Bounds(int x0, int z0, int x1, int z1) {
        public Bounds {
            if (x0 >= x1 || z0 >= z1) throw new IllegalArgumentException("empty adaptive sampling bounds");
        }

        public long area() {
            return Math.multiplyExact((long) x1 - x0, (long) z1 - z0);
        }

        public boolean contains(int x, int z) {
            return x >= x0 && x < x1 && z >= z0 && z < z1;
        }

        public int centerX() {
            return (int) (x0 + ((long) x1 - x0 - 1) / 2);
        }

        public int centerZ() {
            return (int) (z0 + ((long) z1 - z0 - 1) / 2);
        }
    }

    public enum Kind { OWNED, SEA, FOREIGN, GUARD }

    /** Counts block columns exactly once. FOREIGN includes inactive unowned land. */
    public record Coverage(long owned, long sea, long foreign, long guard) {
        public Coverage {
            if (owned < 0 || sea < 0 || foreign < 0 || guard < 0) {
                throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "negative support area");
            }
        }

        public long area(Kind kind) {
            return switch (kind) {
                case OWNED -> owned;
                case SEA -> sea;
                case FOREIGN -> foreign;
                case GUARD -> guard;
            };
        }

        public long area() {
            return Math.addExact(Math.addExact(owned, sea), Math.addExact(foreign, guard));
        }

        Coverage plus(Coverage other) {
            return new Coverage(Math.addExact(owned, other.owned), Math.addExact(sea, other.sea),
                Math.addExact(foreign, other.foreign), Math.addExact(guard, other.guard));
        }
    }

    public record Sample(float elevation, double runoff) {}

    /** An exact world sample. Only explicitly named terminals have nonnegative outlet IDs. */
    public record Site(int x, int z, Sample base, Kind kind, Round6Contracts.Terminal terminal, long outletId) {
        public Site {
            Objects.requireNonNull(kind, "sample kind");
            Objects.requireNonNull(base, "base sample");
            Objects.requireNonNull(terminal, "terminal");
            Kind terminalKind = switch (terminal) {
                case NONE -> kind;
                case SEA -> Kind.SEA;
                case AUTHORIZED_PARTITION -> Kind.GUARD;
                case FOREIGN_FIXED, UNOWNED_FIXED -> Kind.FOREIGN;
            };
            if (kind != terminalKind || (terminal == Round6Contracts.Terminal.NONE ? outletId != Round6Contracts.NO_KEY : outletId < 0)) {
                throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "invalid outlet at (" + x + ", " + z + ")");
            }
        }
    }

    public record Leaf(Bounds bounds, int spacing, Coverage coverage, Site site) {}

    /** A certified D8 crossing and its least pass elevation between the two representatives. */
    public record Crossing(int fromX, int fromZ, int toX, int toZ, float elevation, boolean fixed) {}

    public record MaterialGrid(int originX, int originZ, int width, int height, int spacing) {}

    /** Terminal IDs are distinct across leaves. The four terminal class counts describe active leaves. */
    public record GraphSize(Bounds frame, long owned, int visits, int leaves, int active, int edges,
                            int pageSize, long backedPages, long retainedBytes,
                            int terminalIds, int ownedLeaves, int terminalSources, int ownedPairs, int portSources,
                            int mutableEdges, int mutablePortEdges, int seaTerminals, int foreignTerminals,
                            int unownedTerminals, int partitionTerminals, int donorPairs,
                            long retainedPayload, long initialMaterial) {}

    public interface Source {
        Coverage coverage(Bounds support);
        Site exactSample(int x, int z);

        /** Optional lightweight adapter; the source owns its lifetime and releases it with the preparation. */
        default AdaptiveArcStorage arcStorage(int leafCount, int pageSize) { return null; }

        /** Without a material lattice every certified owned port pair remains a possible donor pair. */
        default MaterialGrid materialGrid() { return null; }

        /** Called only after all contacts, incidence columns and the active index are committed. */
        default void graphReady(GraphSize size) {}

        /** Digest of the exact admitted ownership, when the producer has one. */
        default String ownershipFingerprint() { return null; }

        /** Requests a finer level for competing outlets, narrow valleys or other sensitive terrain. */
        default boolean needsRefinement(Bounds support, int spacing, Coverage coverage) {
            return false;
        }

        /**
         * Returns an exact representative for a single routing component in this support.
         * A mixed support needs an explicit certificate from the source. The site must represent its
         * entire owned area if present and preserve any legal outlet and internal connectivity.
         * Return null for ambiguities that remain at the proposed spacing, even with uniform cover.
         */
        default Site leafSite(Bounds support, Coverage coverage) {
            Site center = exactSample(support.centerX(), support.centerZ());
            return center != null && coverage.area(center.kind()) == support.area() ? center : null;
        }

        /** Allows an unresolved finest support to use exact one-block leaves under the same node limit. */
        default boolean allowsBlockFallback(Bounds support, Coverage coverage) {
            return false;
        }

        /**
         * Returns the least permitted directed pass through the two supports and their shared contact.
         * Null certifies that the immutable domain has no admissible crossing in this direction.
         */
        Crossing crossing(Leaf from, Leaf to);
    }

    /** Absolute projected graph bytes and the primitive payload already resident at this allocation boundary. */
    @FunctionalInterface
    public interface GraphAdmission extends LongConsumer {
        void admit(long totalBytes, long residentBytes);

        @Override default void accept(long totalBytes) { admit(totalBytes, 0); }

        static void reserve(LongConsumer callback, long totalBytes, long residentBytes) {
            if (callback instanceof GraphAdmission known) known.admit(totalBytes, residentBytes);
            else callback.accept(totalBytes);
        }
    }

    /** A native solver can identify live material arrays already charged in its separate lattice reservation. */
    @FunctionalInterface
    public interface MaterialAdmission extends GraphAdmission {
        void admit(long graphBytes, long residentGraph, long residentMaterial, boolean resumeMaterial);

        @Override default void admit(long total, long resident) { admit(total, resident, 0, false); }
    }

    public enum Allocation { REQUIRED, OPTIONAL, RESUME }

    /** Preserve optional allocation sites through both the material and retained-flow adapters. */
    @FunctionalInterface
    public interface AllocationAdmission extends MaterialAdmission {
        void request(long total, long resident, long material, Allocation allocation);

        @Override default void admit(long total, long resident, long material, boolean resume) {
            request(total, resident, material, resume ? Allocation.RESUME : Allocation.REQUIRED);
        }

        static void forward(LongConsumer target, long total, long resident, long material, Allocation allocation) {
            if (target instanceof AllocationAdmission typed) typed.request(total, resident, material, allocation);
            else if (target instanceof MaterialAdmission budget) budget.admit(total, resident, material, allocation == Allocation.RESUME);
            else GraphAdmission.reserve(target, total, resident);
        }

        static void optional(LongConsumer target, long total, long resident) {
            forward(target, total, resident, 0L, Allocation.OPTIONAL);
        }
    }

    /** The full index grant stays reserved. Only a growth check can credit its already live fixed tail. */
    public record IndexCost(long reserved, long residentTail) {
        public static final IndexCost NONE = new IndexCost(0, 0);
    }

    /** Ordinary native graphs can renew the live projection at the next material boundary. */
    @FunctionalInterface
    public interface StagedAdmission extends AllocationAdmission {
        void admitStage(long total, long resident, long material, Allocation allocation, long increment, IndexCost index);

        default boolean stageCoarse() { return true; }

        @Override default void request(long total, long resident, long material, Allocation allocation) {
            admitStage(total, resident, material, allocation, Long.MAX_VALUE, IndexCost.NONE);
        }
    }

    private static LongConsumer materialScope(LongConsumer admission, long extraMaterial) {
        if (extraMaterial != 0 && admission instanceof MaterialAdmission nativeBudget) {
            return (AllocationAdmission) (total, resident, ignored, allocation) ->
                AllocationAdmission.forward(nativeBudget, total, resident, extraMaterial, allocation);
        }
        return admission;
    }

    /** Minimum sampling storage before refinements, terminal labels and graph connectivity are known. */
    public static long minimumSamplingBytes(Bounds bounds, Profile profile, int nodeLimit) {
        if (nodeLimit <= 0) throw new IllegalArgumentException("adaptive sampling-node limit must be positive");
        return AdaptiveSurfaceSampling.minimumBytes(bounds, profile, nodeLimit);
    }

    /** Prepared domain with a hard sampling-node limit, including internal tree nodes. */
    public record Domain(Bounds bounds, Profile profile, Source source, int nodeLimit, LongConsumer graphAdmission) {
        public Domain(Bounds bounds, Profile profile, Source source, int nodeLimit) {
            this(bounds, profile, source, nodeLimit, bytes -> {});
        }

        public Domain {
            Objects.requireNonNull(bounds, "adaptive bounds");
            Objects.requireNonNull(profile, "adaptive profile");
            Objects.requireNonNull(source, "exact adaptive source");
            Objects.requireNonNull(graphAdmission, "adaptive graph workspace");
            if (nodeLimit <= 0) throw new IllegalArgumentException("adaptive sampling-node limit must be positive");
        }
    }

    @FunctionalInterface
    public interface Surface {
        Sample sample(Leaf leaf);

        default Sample terminal(Leaf leaf) { return leaf.site().base(); }

        /** Supplies the proposed pass elevation when the certified crossing columns stay the same. */
        default float passHeight(Leaf from, Leaf to, Crossing crossing) {
            if (!crossing.fixed()) {
                throw new Refusal(Reason.MISSING_SURFACE, "current pass elevation missing at " + crossing);
            }
            return crossing.elevation();
        }

        /** Supplies the proposed least pass, including its columns when it moves within the shared halo. */
        default Crossing crossing(Leaf from, Leaf to, Crossing base) {
            float value = passHeight(from, to, base);
            return new Crossing(base.fromX(), base.fromZ(), base.toX(), base.toZ(), value, false);
        }
    }

    public enum Reason {
        NODE_LIMIT, UNCERTIFIED_COVERAGE, UNCERTIFIED_LEAF, UNCERTIFIED_TERMINAL, UNCERTIFIED_CROSSING,
        MISSING_SURFACE, NO_LEGAL_ROUTE, INVALID_ACCOUNTING
    }

    public static final class Refusal extends IllegalStateException {
        private final Reason reason;

        public Refusal(Reason reason, String detail) {
            super(detail);
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }

    /** An ordered flux across a world-aligned level or parent-cell interface. */
    public record Port(int from, int to, Crossing crossing, float passHeight, long outletId,
                       long geometricArea, double weightedArea) {}

    private static final Surface BASE_SURFACE = new Surface() {
        @Override public Sample sample(Leaf leaf) { return leaf.site().base(); }

        @Override public Crossing crossing(Leaf from, Leaf to, Crossing base) { return base; }
    };

    static boolean isBaseSurface(Surface surface) { return surface == BASE_SURFACE; }

    private final AdaptiveSurfaceSampling.Hierarchy hierarchy;
    private final CompactAdaptiveGraph graph;
    private final AdaptiveFlowIndex active;
    private SolveControl control;
    private final LongConsumer graphAdmission;

    public AdaptiveDrainage(Domain domain, SolveControl control) {
        this(domain, control, 0);
    }

    AdaptiveDrainage(Domain domain, SolveControl control, long extraMaterial) {
        this.control = Objects.requireNonNull(control, "solve control");
        graphAdmission = domain.graphAdmission();
        var construction = materialScope(graphAdmission, extraMaterial);
        if (construction != graphAdmission) {
            domain = new Domain(domain.bounds(), domain.profile(), domain.source(), domain.nodeLimit(), construction);
        }
        hierarchy = AdaptiveSurfaceSampling.sample(domain, control);
        graph = AdaptiveLeafContacts.compile(hierarchy, domain.source(), construction, control);
        long graphBytes = hierarchy.leaves().retainedBytes() + graph.retainedBytes();
        long graphPayload = hierarchy.leaves().payloadBytes() + graph.payloadBytes();
        active = AdaptiveFlowIndex.build(hierarchy.leaves(), control,
            added -> GraphAdmission.reserve(construction, graphBytes + added, graphPayload));
        int leaves = hierarchy.leaves().size(), page = CompactAdaptiveGraph.pageSize(leaves);
        domain.source().graphReady(new GraphSize(hierarchy.bounds(), hierarchy.coverage().owned(), hierarchy.sampledNodes(),
            leaves, active.size, graph.edgeCount(), page, graph.spilledPayloadBytes() / (12L * page), retainedGeometryBytes(),
            hierarchy.terminalCount(), graph.ownedLeaves(), graph.terminalSources(), graph.ownedPairs(), graph.portSources(),
            graph.mutableEdges(), graph.mutablePortEdges(), graph.seaTerminals(), graph.foreignTerminals(),
            graph.unownedTerminals(), graph.partitionTerminals(), graph.donorPairs(), retainedGeometryPayload(), extraMaterial));
        resumeMaterial(retainedGeometryBytes(), retainedGeometryPayload(), extraMaterial);
    }

    private void resumeMaterial(long total, long resident, long material) {
        if (graphAdmission instanceof MaterialAdmission nativeBudget) {
            nativeBudget.admit(total, resident, material, true);
        }
    }

    boolean staged() { return graphAdmission instanceof StagedAdmission budget && budget.stageCoarse(); }

    /** One coordinator replaces the failed Q4 material attempt. The graph, active
     * ordinals and backing remain immutable, while flood hints belong to one attempt. */
    void restart(AdaptiveBootstrapProgress progress, long material) {
        control = progress;
        var routes = graph.routeWindow();
        if (routes != null) routes.resetRoutes();
        resumeCoarse(material, null, null);
    }

    EpochPlanformCorridor.Workspace corridor(boolean needed, int[] prefix) {
        return needed && graphAdmission instanceof StagedAdmission ? new EpochPlanformCorridor.Workspace(prefix) : null;
    }

    // Before a new proposal only the base flow can survive. Publication also owns the last flow.
    void resumeCoarse(long material, Snapshot base, Snapshot last) {
        long total = retainedGeometryBytes(), resident = retainedGeometryPayload();
        if (base != null) {
            total += base.flow.retainedBytes();
            resident += base.flow.retainedPayloadBytes();
        }
        if (last != null && last != base) {
            total += last.flow.retainedBytes();
            resident += last.flow.retainedPayloadBytes();
        }
        resumeMaterial(total, resident, material);
        Reference.reachabilityFence(base);
        Reference.reachabilityFence(last);
    }

    long retainedGeometryBytes() { return hierarchy.leaves().retainedBytes() + graph.retainedBytes() + active.retainedBytes(); }
    private long retainedGeometryPayload() { return hierarchy.leaves().payloadBytes() + graph.payloadBytes() + active.payloadBytes(); }

    public Snapshot solveBase(Round6Contracts.EpochKey key) {
        return solve(key, BASE_SURFACE);
    }

    Snapshot solveBase(Round6Contracts.EpochKey key, long extraMaterial) {
        return solve(key, BASE_SURFACE, extraMaterial);
    }

    Snapshot solveBase(Round6Contracts.EpochKey key, RowParallel rows, long extraMaterial) {
        return solve(key, BASE_SURFACE, rows, extraMaterial);
    }

    /** Runs a new minimax/rank/accumulation solve on this epoch's material state. */
    public Snapshot solve(Round6Contracts.EpochKey key, Surface surface) {
        return solve(key, surface, new Snapshot[0]);
    }

    /** Internal native epochs know which previous snapshots can coexist with this solve. */
    Snapshot solve(Round6Contracts.EpochKey key, Surface surface, Snapshot... retained) {
        return solve(key, surface, 0, retained);
    }

    Snapshot solve(Round6Contracts.EpochKey key, Surface surface, long extraMaterial, Snapshot... retained) {
        return solve(key, surface, null, extraMaterial, retained);
    }

    Snapshot solve(Round6Contracts.EpochKey key, Surface surface, RowParallel rows, long extraMaterial, Snapshot... retained) {
        return solveTransaction(key, surface, rows, extraMaterial, 0L, null, null, retained);
    }

    Snapshot solveTransaction(Round6Contracts.EpochKey key, Surface surface, RowParallel rows, long extraMaterial,
                              long atResume, java.util.function.IntToLongFunction untilCommit,
                              EpochPlanformCorridor.Workspace index, Snapshot... retained) {
        Objects.requireNonNull(key, "epoch key");
        Objects.requireNonNull(surface, "current adaptive surface");
        long fixed = retainedGeometryBytes();
        long resident = retainedGeometryPayload();
        for (int i = 0; i < retained.length; i++) {
            Snapshot snapshot = retained[i];
            if (snapshot == null) continue;
            if (snapshot.hierarchy != hierarchy) throw new IllegalArgumentException("retained adaptive geometry differs");
            boolean seen = false;
            for (int j = 0; j < i; j++) if (retained[j] == snapshot) seen = true;
            if (!seen) {
                fixed += snapshot.retainedFlowBytes();
                resident += snapshot.flow.retainedPayloadBytes();
            }
        }
        long priorBytes = fixed, priorPayload = resident;
        var scope = materialScope(graphAdmission, extraMaterial);
        AllocationAdmission admission = (bytes, payload, ignored, allocation) ->
            AllocationAdmission.forward(scope, priorBytes + bytes, priorPayload + payload, 0L, allocation);
        try {
            var flow = AdaptiveLeafFlow.solve(hierarchy, graph, active, surface, rows, control, admission);
            var snapshot = new Snapshot(key, hierarchy, flow);
            long total = priorBytes + flow.retainedBytes(), payload = priorPayload + flow.retainedPayloadBytes();
            if ((untilCommit != null || index != null) && graphAdmission instanceof StagedAdmission staged) {
                long increment = untilCommit == null ? Long.MAX_VALUE : untilCommit.applyAsLong(flow.ports().size());
                // Charge the index against graph storage, outside the capped coarse deferral.
                // A second solve after historical deposition starts with its own new grant.
                java.util.function.Consumer<IndexCost> handback = cost -> staged.admitStage(Math.addExact(total, cost.reserved()),
                    payload, extraMaterial + atResume, Allocation.RESUME, increment, cost);
                if (index == null) handback.accept(IndexCost.NONE);
                else index.start(snapshot.orderedCount(), handback);
            } else {
                resumeMaterial(total, payload, extraMaterial);
            }
            return snapshot;
        } finally {
            Reference.reachabilityFence(retained);
        }
    }

    /** Immutable sampled Flow. Only geometry and certified contacts are shared between epochs. */
    public static sealed class Snapshot implements Round6Contracts.Topology permits RegularFlow {
        private final Round6Contracts.EpochKey key;
        private final AdaptiveSurfaceSampling.Hierarchy hierarchy;
        private final AdaptiveLeafFlow.Result flow;

        // The only other implementation supplies all geometry and flow columns itself.
        Snapshot(Round6Contracts.EpochKey key) { this(key, null, null); }

        private Snapshot(Round6Contracts.EpochKey key, AdaptiveSurfaceSampling.Hierarchy hierarchy, AdaptiveLeafFlow.Result flow) {
            this.key = key;
            this.hierarchy = hierarchy;
            this.flow = flow;
        }

        public Profile profile() { return hierarchy.profile(); }
        public Bounds bounds() { return hierarchy.bounds(); }
        public Coverage coverage() { return hierarchy.coverage(); }
        public int sampledNodeCount() { return hierarchy.sampledNodes(); }
        int activeSlot(int node) { return flow.fields().active.slot(node); }

        @FunctionalInterface
        interface CorridorSource { void add(int from, int to); }

        /** Slot order is logical leaf order with only inactive nodes removed.
         * Reject on the compact columns before looking up the original site. */
        void corridorSources(double threshold, SolveControl control, CorridorSource sink) {
            var fields = flow.fields();
            int nodes = nodeCount();
            for (int first = 0, slot = 0; first < nodes; ) {
                // Keep the old logical checkpoints, including entirely inactive blocks.
                control.check();
                int end = first + Math.min(1024, nodes - first);
                int limit = end == nodes ? fields.active.size : fields.active.slot(end);
                if (limit < 0) {
                    // The boundary itself is inactive. Find its insertion rank in at
                    // most one block of compact slots, without scanning inactive leaves.
                    limit = slot;
                    int high = slot + Math.min(end - first, fields.active.size - slot);
                    if (slot < high && fields.active.node(slot) < end) {
                        limit++;
                        while (limit < high) {
                            int mid = (limit + high) >>> 1;
                            if (fields.active.node(mid) < end) limit = mid + 1;
                            else high = mid;
                        }
                    }
                }
                for (; slot < limit; slot++) {
                    int to = fields.receiver[slot];
                    if (to < 0 || fields.weighted[slot] < threshold) continue;
                    int from = fields.active.node(slot);
                    if (fields.leaves.owned(from) != 0) sink.add(from, to);
                }
                first = end;
            }
        }
        AdaptiveLeaves.FrozenView frozenLeaves() { return hierarchy.leaves().frozenView(); }
        public Leaf leaf(int node) { return hierarchy.leaves().get(node); }
        public List<Port> ports() { return flow.ports(); }
        public long outletId(int node) { return flow.basin(node); }
        public float elevation(int node) { return flow.height(node); }
        public long exactGeometricArea(int node) { return flow.area(node); }
        long retainedFlowBytes() { return flow.retainedBytes(); }

        @Override public Round6Contracts.EpochKey key() { return key; }
        @Override public int nodeCount() { return hierarchy.leaves().size(); }
        @Override public long nodeKey(int node) { return node; }
        @Override public double x(int node) { return hierarchy.leaves().siteX(node); }
        @Override public double z(int node) { return hierarchy.leaves().siteZ(node); }
        @Override public double ownedArea(int node) { return hierarchy.leaves().owned(node); }
        @Override public boolean owned(int node) { return hierarchy.leaves().owned(node) != 0; }
        @Override public int receiver(int node) { return flow.fields().receiver(node); }
        @Override public Round6Contracts.Terminal terminal(int node) { return hierarchy.leaves().terminal(node); }
        @Override public long basinKey(int node) { return outletId(node); }
        @Override public float spill(int node) { return flow.fields().spill(node); }
        @Override public int flatRank(int node) { return flow.fields().rank(node); }
        @Override public double geometricArea(int node) { return flow.area(node); }
        @Override public double weightedArea(int node) { return flow.fields().weighted(node); }
        @Override public int orderedCount() { return flow.orderedCount(); }
        @Override public int downstreamFirst(int at) {
            return flow.downstream()[Objects.checkIndex(at, orderedCount())];
        }
        @Override public int saddleCount() { return flow.saddles().size(); }
        @Override public Round6Contracts.Saddle saddle(int at) { return flow.saddles().get(at); }

        /** Immutable bootstrap Flow, in signed world order and independent of presentation or age. */
        String fingerprint(SolveControl control) {
            return PreparationFingerprints.digest("adaptive-flow/v1", output -> {
                output.writeInt(profile().coarse());
                output.writeInt(profile().middle());
                output.writeInt(profile().thalweg());
                output.writeInt(nodeCount());
                AdaptiveLeaves leaves = hierarchy.leaves();
                for (int i = 0; i < nodeCount(); i++) {
                    if ((i & 1023) == 0) control.check();
                    output.writeInt(leaves.x0(i));
                    output.writeInt(leaves.z0(i));
                    output.writeInt(leaves.x1(i));
                    output.writeInt(leaves.z1(i));
                    output.writeInt(leaves.spacing(i));
                    output.writeInt(leaves.siteX(i));
                    output.writeInt(leaves.siteZ(i));
                    output.writeLong(leaves.owned(i));
                    output.writeLong(leaves.sea(i));
                    output.writeLong(leaves.foreign(i));
                    output.writeLong(leaves.guard(i));
                    output.writeByte(terminal(i).ordinal());
                    output.writeLong(outletId(i));
                    output.writeFloat(elevation(i));
                    output.writeFloat(spill(i));
                    output.writeInt(receiver(i));
                    output.writeInt(flatRank(i));
                    output.writeLong(exactGeometricArea(i));
                    output.writeDouble(weightedArea(i));
                }
                output.writeInt(ports().size());
                for (var port : ports()) {
                    output.writeInt(port.from());
                    output.writeInt(port.to());
                    var crossing = port.crossing();
                    output.writeInt(crossing.fromX());
                    output.writeInt(crossing.fromZ());
                    output.writeInt(crossing.toX());
                    output.writeInt(crossing.toZ());
                    output.writeFloat(port.passHeight());
                }
                output.writeInt(saddleCount());
                for (int i = 0; i < saddleCount(); i++) {
                    var saddle = saddle(i);
                    output.writeLong(saddle.firstBasin());
                    output.writeLong(saddle.secondBasin());
                    output.writeLong(saddle.firstNode());
                    output.writeLong(saddle.secondNode());
                    output.writeFloat(saddle.passHeight());
                }
            });
        }
    }
}
