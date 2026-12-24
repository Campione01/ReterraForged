package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

/** Composes the increment on the same exact filtered columns used by the native block reader. */
public final class BlockCompositionAssembly {
    private BlockCompositionAssembly() {}

    /** Coordinator-owned account. Reservations precede allocation; lifetime events follow the
     * physical arrays, including overlap during growth. Scalar callers need no lease. */
    public interface Lease {
        static Lease none() { return NoLease.INSTANCE; }
        static Lease of(Object owner) { return owner instanceof Lease lease ? lease : none(); }
        static long array(long payload) {
            return Math.addExact(32L, Math.addExact(payload, 15L) & ~15L);
        }
        /** Signed capacity delta. A negative delta returns unallocated bytes only.
         * IslandParts checks that the remaining capacity still covers all live data. */
        default void reserveRequired(String part, long bytes) {}
        default void releaseReserved(String part, long bytes) { reserveRequired(part, Math.negateExact(bytes)); }
        default void allocated(String part, long bytes) {}
        default void retire(String part, long bytes) {}
        default void transfer(String from, String to, long bytes) {}
        default void settled() {}
        default void outputCounts(OutputCounts counts) {}
    }

    /** Native coordinator snapshots. Cumulative counts are for this attempt only, including
     * a fresh sequence of events when the solver retries final placement. */
    public sealed interface OutputCounts {}
    public record Geometry(int vertices, int streams, int stations) implements OutputCounts {}
    public record Planned(Geometry geometry, long candidates) implements OutputCounts {}
    public record Measured(Geometry geometry, int occupied, int largestTree, int wet) implements OutputCounts {}
    public record Joint(int vertices, long activeBytes, int sections, int cuts, int safety, int treadColumns,
                        int proposals, int parcels, int treadGroups, int optionalGroups) implements OutputCounts {}
    public record Assembled(int columns, int sections, long rowBytes, int parcels, boolean external) implements OutputCounts {}
    public record Finished(Assembled input, long retainedBytes) implements OutputCounts {}

    private enum NoLease implements Lease { INSTANCE }

    /** Optional extensions for surveys that can account for an attached replay array. */
    public interface Replay extends PublicationSurvey {
        default boolean reserveReplay(long bytes) { return reserve(bytes); }
        default void replayAllocated(long payload) {}
    }

    /** The final material pass reads placement edits in this immutable order, with cardinal contacts. */
    public interface MaterialPlan {
        void materialColumns(List<BlockFacts.Column> columns);
    }

    /** Conditional profile peak excluding replay, emitted columns and borrowed reader indexes.
     * Call only with proven bounds, never a historical density per lattice node. */
    public static long stationBytes(int vertices, int streams, int stations, int occupied, int largestTree, long deferredContacts) {
        return ExactProfileAssembly.stationBytes(vertices, streams, stations, occupied, largestTree, deferredContacts);
    }

    /** Only data available when the native graph becomes immutable. The leaf payload
     * on the wire is still eleven ints per leaf even when its in-memory pages are shared. */
    public record OutputDomain(int leaves, int runs, long owned, int nodes, int coarse) {}

    /** All values exclude B, Q and producer/reader objects accounted by the lease owner.
     * Assembly includes the short interval when the input table and the read cache overlap.
     * A format envelope describes one encodable attempt; a possible Q4 retry needs its own
     * coverage. No result from this class updates the owner's guarantee state. */
    public record OutputBytes(long profileBytes, long assemblyBytes, long outputBytes, long otherBytes,
                              long segmentBytes, boolean singleTable, boolean representable) {
        public long materialBytes() { return Math.addExact(outputBytes, otherBytes); }
        public long peakBytes() { return Math.max(assemblyBytes, materialBytes()); }

        /** Only a necessary capacity test for this lane. Negative extras denote missing proofs. */
        public boolean covered(long availableAboveQ, long dedicated, long assemblyExtra, long materialExtra) {
            return representable && singleTable && dedicated >= segmentBytes
                && assemblyExtra >= 0 && materialExtra >= 0
                && materialExtra <= (256L << 20) - otherBytes
                && availableAboveQ >= Math.max(assemblyBytes, materialBytes())
                && assemblyExtra <= availableAboveQ - assemblyBytes
                && materialExtra <= availableAboveQ - materialBytes();
        }
    }

    public static OutputBytes aprioriOutputBytes(OutputDomain domain) {
        return project(domain, null);
    }

    public static OutputBytes actualOutputBytes(OutputDomain domain, OutputCounts counts) {
        return project(domain, java.util.Objects.requireNonNull(counts));
    }

    private static OutputBytes project(OutputDomain d, OutputCounts counts) {
        long runBody = d.runs == 0 ? 0 : 4L + 12L * d.runs;
        long room = Integer.MAX_VALUE - 44L * d.leaves - 60 - runBody;
        if (d.leaves <= 0 || d.runs < 0 || d.runs > 1 << 24 || d.owned < 0 || d.nodes < 1
                || d.coarse != 128 && d.coarse != 256 || room < 0) return noProof();
        long runs = BlockFacts.runBound(d.runs);
        int maxColumns = (int) Math.min(d.owned, room / 47);
        if (counts instanceof Finished done) {
            return material(d, done.input, room, runs, maxColumns, done.retainedBytes);
        }
        if (counts instanceof Assembled actual) return material(d, actual, room, runs, maxColumns, -1);

        long owned = Math.min(Integer.MAX_VALUE, d.owned);
        Geometry geometry = new Geometry(Integer.MAX_VALUE - 1, d.nodes, Integer.MAX_VALUE);
        long wet = owned;
        if (counts instanceof Geometry g) geometry = g;
        if (counts instanceof Planned plan) {
            geometry = plan.geometry;
            wet = Math.min(wet, plan.candidates);
        }
        if (counts instanceof Measured measured) {
            geometry = measured.geometry;
            wet = measured.wet;
        }
        if (wet < 0 || wet > owned || geometry.vertices < 0 || geometry.streams < 0 || geometry.stations < 0) return noProof();

        long profile;
        int parcels, sections, vertices;
        long work;
        if (counts instanceof Joint joint) {
            // Station solve, replay and sorting have drained. The original ordered rows
            // remain live and mouth reconciliation can still request a link per row.
            profile = Math.addExact(joint.activeBytes, Lease.array(4L * joint.sections));
            parcels = joint.parcels;
            vertices = joint.vertices;
            sections = joint.sections;
            long lifts = (long) joint.safety + joint.proposals;
            long edits = joint.cuts + lifts;
            if (joint.vertices < 0 || joint.activeBytes < 0 || joint.cuts < 0 || joint.safety < 0 || joint.treadColumns < 0
                    || joint.proposals < 0 || joint.proposals > joint.treadColumns || joint.optionalGroups < 0
                    || joint.optionalGroups > joint.treadGroups || joint.optionalGroups > joint.proposals || edits > owned) return noProof();
            work = assembly(d, vertices, (int) edits, joint.cuts, parcels, joint.treadGroups,
                joint.optionalGroups, (int) Math.max(joint.safety, joint.proposals), owned);
        } else {
            int occupied = (int) Math.min(wet, geometry.stations);
            int tree = occupied;
            if (counts instanceof Measured measured) {
                if (measured.occupied > occupied || measured.occupied < 0 || measured.largestTree < 0
                        || measured.largestTree > measured.occupied) return noProof();
                occupied = measured.occupied;
                tree = measured.largestTree;
            }
            vertices = geometry.vertices;
            // C4 creates downstream streams first. Deferred contacts are only needed for
            // general, unordered public inputs, outside this native bound.
            long stations = stationBytes(vertices, geometry.streams, geometry.stations, occupied, tree, 0);
            long active = 144 + wide(wet) + 6 * Lease.array(4L * wet) + Lease.array(4L * wet) + Lease.array(8192);
            profile = Math.addExact(stations, active);
            parcels = (int) Math.min(owned, (long) d.nodes + 1);
            int groups = (int) Math.min(owned, d.nodes / 3);
            sections = 0; // No lower bound on the surviving sections yet.
            work = assembly(d, vertices, (int) owned, (int) wet, parcels, groups, groups, (int) owned, owned);
        }
        if (sections < 0 || sections > maxColumns || parcels < 0) return noProof();
        int columns = (int) Math.min(maxColumns, (room - 24L * sections) / 47);
        if (columns < sections) return noProof();
        // Every section costs 71 bytes. Other interim rows cost at most 225. Only
        // approved relicts reach the log. A deferred dry row and a later wet header
        // together use 94 bytes, less than a single dry material record.
        long segment = Math.min(room, 71L * sections + 225L * (columns - sections));
        long log = BlockFacts.editLogBound(225L * (columns - sections));
        long bank = Settlement.bytes(parcels);
        long cache = BlockFacts.materialCacheBytes(columns);
        long old = BlockFacts.packedBound(columns, segment);
        long output = BlockFacts.packedBound(columns, room);
        long assembly = Math.addExact(profile, work + bank + runs + log + old + cache);
        long other = runs + bank + cache + SurfaceMaterial.nativeScratchBytes();
        return new OutputBytes(profile, assembly, output, other, segment, true, d.owned <= Integer.MAX_VALUE);
    }

    private static OutputBytes material(OutputDomain domain, Assembled rows, long room, long runs,
                                         int maxColumns, long retained) {
        int c = rows.columns;
        if (c < 0 || c > maxColumns || rows.sections < 0 || rows.sections > c || rows.parcels < 0
                || rows.parcels > 1L + domain.nodes || rows.rowBytes < 47L * c + 24L * rows.sections
                || rows.rowBytes > room || rows.rowBytes > 71L * rows.sections + 225L * (c - rows.sections)) return noProof();
        boolean finished = retained >= 0;
        long input = rows.external ? (finished ? 0 : BlockFacts.materialCacheBytes(c))
            : BlockFacts.packedBound(c, rows.rowBytes);
        long output = finished ? retained : BlockFacts.packedBound(c, room);
        long other = runs + Settlement.bytes(rows.parcels) + input + (finished ? 0 : SurfaceMaterial.nativeScratchBytes());
        return new OutputBytes(0, 0, output, other, rows.rowBytes, rows.external || c == 0, true);
    }

    private static OutputBytes noProof() { return new OutputBytes(0, 0, Long.MAX_VALUE, 0, 0, false, false); }

    private static long wide(long count) { return Lease.array(Math.multiplyExact(8L, count)); }

    private static long assembly(OutputDomain d, int vertices, int edits, int cuts, int parcels,
                                 int groups, int optional, int widest, long owned) {
        // Include transient directories at growth. The segment-basin table uses a vertex
        // key, and the tread profile table can be larger than the accepted set.
        long slots = Math.max(Math.max(owned, vertices), d.nodes);
        long pages = Math.ceilDiv(slots, 1024L) + 7;
        long ordered = 96 + 2 * wide(2 * pages) + 272 * pages + 29 * (slots + 1024);
        long queue = Math.min(Integer.MAX_VALUE, 2 * owned + 1);
        long pairs = 96 + 4 * wide(Math.min(Integer.MAX_VALUE, 2 * queue + 16));
        long directory = 80 + wide(groups + 1L) + 112L * (groups + 1L);
        long lookupPages = Math.ceilDiv(owned, 8192L);
        long lookup = 80 + lookupPages * SurveyCache.Page.bytes() + 2 * wide(2 * lookupPages)
            + 2 * Lease.array(4L * Math.min(1L << 30, 2 * lookupPages * 8192));
        long side = 2L * d.coarse + 100;
        long across = Math.ceilDiv(side + 9, 8);
        long wetland = WetlandSheets.Paged.bytes(across * across, Math.ceilDiv(Math.min(side * side, owned), 256));
        int transactionGroups = (int) Math.min(edits, 1L + optional);
        long joint = JointBlockComposition.nativeBytes(cuts, edits, parcels, transactionGroups, optional, widest);
        return 18 * ordered + 6 * pairs + 2 * directory + lookup + wetland + joint + 80;
    }

    public static long dryBufferBytes() { return 16L + 2L * DryBatch.COLUMNS * Integer.BYTES; }

    public record Result(BlockFacts facts, List<Reservation> reservations, SafetyFailure safetyShortfall,
                         int safetyShortfalls, int safetyFallbackGroups, int safetyFallbackColumns,
                         int withdrawnTreads, int wetlandSheets, int wetlandWetColumns, int wetlandDryColumns) {
        public Result {
            if (!(reservations instanceof Settlement)) reservations = List.copyOf(reservations);
        }

        public void reportSafety(ErosionState state, SolveControl control) {
            state.safetyShortfalls = safetyShortfalls;
            state.safetyFallbackGroups = safetyFallbackGroups;
            state.safetyFallbackColumns = safetyFallbackColumns;
            if (safetyShortfall != null) {
                control.violation("exact safety shortfalls=" + safetyShortfalls + ", retained certified joins in "
                    + safetyFallbackGroups + " groups (" + safetyFallbackColumns + " columns), exactBlockColumns="
                    + facts.columns().size() + ", first " + safetyShortfall);
            }
        }

        public double spentCubicBlocks() { return reservations.stream().mapToDouble(Reservation::spent).sum(); }
        public double returnedCubicBlocks() { return reservations.stream().mapToDouble(Reservation::returned).sum(); }
    }

    /** Optional synchronous evidence, scoped by the caller to one composition attempt.
     * Calls follow the existing traversal. No survey, column directory or replay is
     * created by the observer. A group is provisional until its pass is selected.
     * NO_Y and NaN denote an input skipped by an earlier eligibility check. */
    public interface MaterialWitness {
        default void tread(long surface, int piece, int x, int z, double ground, int solid, int target, String decision) {}
        default void source(int x, int z, long parcel, double available) {}
        default void plan(boolean guarded, int cuts, int parcels, int groups) {}
        default void cut(int x, int z, double base, double target, boolean active) {}
        default void reserve(long parcel, double available) {}
        default void lift(String phase, long group, int order, int input, int x, int z, long parcel,
                          double current, double before, double target, double required, double room) {}
        default void group(String phase, long group, int count, boolean accepted, double missing) {}
        default void debit(long parcel, double spent, double returned) {}
        default void drainage(long group, int x, int z, boolean allowed) {}
        default void selected() {}
        default void material(BlockFacts.Column authorized, double base, int sampledSolid, int sampledWater) {}
        default void settled(Reservation debit, double area, float after) {}
        default void closed(double rounding) {}
    }

    /** Borrow only during the caller's final checks. In particular, do not retain
     * the early, possibly external, material input after the final merge. */
    public static final class FinalSurface {
        private final StoredForm form;
        private final BlockFacts facts;
        private final List<Reservation> reservations;

        private FinalSurface(Result proposal, StoredForm form, BlockFacts facts) {
            this.form = form;
            this.facts = facts;
            this.reservations = proposal.reservations();
        }

        public StoredForm form() { return form; }
        public BlockFacts facts() { return facts; }
        public BlockFacts.Column column(int x, int z) { return facts.column(x, z); }
        public List<Reservation> reservations() { return reservations; }
    }

    /** checked is the existing form.withBlockFacts(facts) result, before settle.
     * Empty facts may have been interned by the compatibility check. */
    public static FinalSurface finalSurface(Result composed, StoredForm checked, BlockFacts facts) {
        if (checked.blockFacts() != facts && !(checked.blockFacts().isEmpty() && facts.isEmpty())) {
            throw new IllegalArgumentException("Final material is not attached to the checked form");
        }
        return new FinalSurface(composed, checked, facts);
    }

    public record Reservation(int node, float originalThickness, double spent, double returned) {}
    public record SafetyFailure(int x, int z, double required, double available, double missing, String reason) {}

    private record Surveyed(double dryGround, int solid, int water, WetKind wet, int segment, int lake, boolean legacyTread) {}
    private record Underlay(int solid, boolean dry) {}
    private record Resolved(int solid, int water, WetKind wet) {}
    private static final int[] X4 = {0, -1, 1, 0}, Z4 = {-1, 0, 0, 1};
    private static final int[] RING_X = {-1, 0, 1, 1, 1, 0, -1, -1};
    private static final int[] RING_Z = {-1, -1, -1, 0, 1, 1, 1, 0};
    private static final int CARDINAL = 0b10101010;

    public static Result compile(StoredForm form, ErosionState state, AdaptiveLakeShore.OwnedBase base,
                                 Round6Contracts.Quantizer quantizer, SolveControl control) {
        return compile(form, state, base, quantizer, control, null);
    }

    public static Result compile(StoredForm form, ErosionState state, AdaptiveLakeShore.OwnedBase base,
            Round6Contracts.Quantizer quantizer, SolveControl control, MaterialWitness witness) {
        Lease owner = Lease.of(base);
        Result result;
        int sections;
        try (var scratch = new Scratch(owner); var reader = FluvialReader.open(form, owner)) {
            var input = new ExactBase(form, state, base, quantizer, scratch, reader);
            try (var active = ExactProfileAssembly.compile(form, base, quantizer, control).columns();
                 var rows = new Rows(active, scratch)) {
                sections = active.size();
                result = compose(form, state, base, control, input, active, rows, witness);
            }
        }
        var facts = result.facts();
        owner.outputCounts(new Assembled(facts.columns().size(), sections, facts.encodedBytes() - Integer.BYTES,
            ((Settlement) result.reservations()).nodes.length, facts.columns() instanceof BlockFacts.MaterialView));
        return result;
    }

    private static Result compose(StoredForm form, ErosionState state, AdaptiveLakeShore.OwnedBase base, SolveControl control,
                                  ExactBase input, ExactProfileAssembly.Active active, Rows rows, MaterialWitness witness) {
        boolean typed = form.header.read.c4Hydraulics;
        var cuts = new JointBlockComposition.Cuts(input.lease);
        boolean reuse = base instanceof PublicationSurvey source && source.batchProfiles() && form.blockFacts().columns().isEmpty();
        for (int i = 0; i < active.size(); i++) {
            long key = active.key(i);
            if (i > 0 && active.key(i - 1) == key) {
                throw new IllegalStateException("exact profile is inconsistent with its native placement column");
            }
            if (active.overridesPlacement(i)) {
                var column = active.get(i);
                // With no prior block edits, the immutable measured channel is exactly what survey()
                // would read. Seed the same cache for joint cuts. Only dry treads use fractional ground.
                Surveyed measured;
                if (reuse) {
                    control.check();
                    measured = new Surveyed(Double.NaN, column.baselineSolidTopY(), column.baselineWaterTopY(),
                        column.wet(), column.geometrySource(), -1, false);
                    input.surveyed.put(key, measured);
                } else measured = input.survey(key);
                if (measured == null || measured.solid() != column.baselineSolidTopY() || column.solidTopY() > measured.solid()) {
                    throw new IllegalStateException("exact cut is inconsistent with its native placement column");
                }
                cuts.add(new JointBlockComposition.Cut(key, column.solidTopY(), true));
            }
        }

        if (base instanceof PublicationSurvey source) source.stage("SAFETY");
        var safety = safety(form, input, active, control, witness);
        if (base instanceof PublicationSurvey source) source.stage("TREADS");
        var treads = treads(form, input, active, control, witness);
        if (base instanceof PublicationSurvey source) source.stage("JOINT");
        var optional = new Groups(input.lease, treads.groups.size());
        var proposals = new Lifts(input.lease);
        for (int group = treads.groups.first(); group >= 0; group = treads.groups.next(group)) {
            int start = proposals.used;
            for (int i = treads.first(group); i >= 0; i = treads.next(i)) {
                long key = treads.keys[i];
                int top = treads.top(i);
                if (top > input.at(key)) proposals.add(key, pair(input.allowance(key, witness), top));
            }
            if (start < proposals.used) optional.add(new JointBlockComposition.Group(JointBlockComposition.Phase.TERRACE,
                treads.groups.key(group), proposals.range(start)));
        }
        optional.creditBuiltGroups();
        var parcels = new Parcels(input.lease, input.allowances);
        var allowances = parcels.view();
        Lease.of(base).outputCounts(new Joint(form.vectors.x.length, active.retainedBytes(), active.size(), cuts.size(),
            safety.size(), treads.used, proposals.used, parcels.used, treads.groups.size(), optional.size()));
        var lifts = new Lifts(input.lease);
        SafetyFailure firstFailure = null;
        int shortfalls = 0, fallbackGroups = 0;
        for (var lift : lifts.snapshot(safety)) {
            if (!safety.contains(lift.column())) continue;
            double rise = lift.target() - input.at(lift.column());
            if (rise <= 4) continue;
            shortfalls++;
            if (firstFailure == null) firstFailure = new SafetyFailure(BlockWindow.x(lift.column()),
                BlockWindow.z(lift.column()), rise, 4, rise - 4, "four-block limit");
            if (!typed || !withdrawSafety(input, active, rows, safety, lift.column(), control)) {
                retainJoinedGroup(input, safety, lift.column(), control);
                fallbackGroups++;
            }
        }
        JointBlockComposition.Plan plan;
        JointBlockComposition.Group required;
        while (true) {
            control.check();
            required = new JointBlockComposition.Group(JointBlockComposition.Phase.SAFETY, 0, lifts.snapshot(safety));
            optional.removeSafety();
            if (safety.size() != 0) optional.add(required);
            try {
                plan = plan(input, cuts, allowances, optional, control, witness, false);
                optional.removeSafety();
                break;
            } catch (JointBlockComposition.Underfunded refused) {
                var lack = refused.shortfall;
                shortfalls++;
                if (firstFailure == null) firstFailure = new SafetyFailure(BlockWindow.x(lack.column()),
                    BlockWindow.z(lack.column()), lack.required(), lack.remaining(), lack.required() - lack.remaining(), "parcel credit");
                if (typed && withdrawSafety(input, active, rows, safety, lack.column(), control)) continue;
                boolean released = false;
                if (typed && Double.longBitsToDouble(input.allowances.get(lack.allowance(), 0)) > 0) {
                    for (var lift : lifts.snapshot(safety)) {
                        if (lift.allowance() != lack.allowance() || lift.column() == lack.column()) continue;
                        if (withdrawSafety(input, active, rows, safety, lift.column(), control)) {
                            released = true;
                            break;
                        }
                    }
                }
                if (!released) {
                    retainJoinedGroup(input, safety, lack.column(), control);
                    fallbackGroups++;
                }
            }
        }
        for (var lift : required.lifts()) {
            rows.put(lift.column(), row(lift.column(), (int) plan.at(lift.column(), input), NO_Y, WetKind.DRY, NO_KEY, null));
        }
        var withdrawals = new Ordered(input.lease, "withdrawals");
        for (var shortfall : plan.withdrawals()) withdrawals.put(shortfall.group(), 1);
        var heights = new Ordered(input.lease, "tread-tops");
        var guarded = new Groups(input.lease, treads.groups.size());
        var accepted = new Lifts(input.lease);
        if (safety.size() != 0) guarded.add(required);
        boolean replay = false;
        for (var group : typed ? optional : List.<JointBlockComposition.Group>of()) {
            if (withdrawals.contains(group.id())) continue;
            int start = accepted.used;
            for (var lift : group.lifts()) {
                control.check();
                boolean allowed = canRaiseTread(input, rows, heights, lift.column(), (int) lift.target());
                if (witness != null) witness.drainage(group.id(), BlockWindow.x(lift.column()), BlockWindow.z(lift.column()), allowed);
                if (allowed) {
                    accepted.add(lift.column(), pair(lift.allowance(), (int) lift.target()));
                    heights.put(lift.column(), (int) lift.target());
                } else {
                    replay = true;
                    withdrawals.put(group.id(), 1);
                }
            }
            if (accepted.used > start) guarded.add(new JointBlockComposition.Group(group.phase(), group.id(), accepted.range(start)));
        }
        guarded.creditBuiltGroups();
        if (replay) {
            plan.close();
            plan = plan(input, cuts, allowances, guarded, control, witness, true);
        }
        if (witness != null) witness.selected();
        optional.close();
        guarded.close();
        cuts.close();
        lifts.close();
        proposals.close();
        accepted.close();
        safety.close();
        parcels.close();
        input.allowances.close();
        var removed = input.removed;
        removed.clear();
        for (int group = treads.groups.first(); group >= 0; group = treads.groups.next(group)) {
            long id = treads.groups.key(group);
            for (int i = treads.first(group); i >= 0; i = treads.next(i)) {
                long key = treads.keys[i];
                if (!typed) {
                    int top = (int) plan.at(key, input);
                    if (withdrawals.contains(id)) {
                        if (top < input.survey(key).solid()) removed.put(key, top);
                    } else if (top >= treads.top(i)) {
                        rows.putIfAbsent(key, row(key, top, NO_Y, WetKind.DRY, id, null));
                    }
                } else if (treads.top(i) == input.survey(key).solid() || heights.contains(key)) {
                    rows.putIfAbsent(key, surface(key, treads.top(i), NO_Y, WetKind.DRY, Material.TERRACE_GRAVEL, id));
                }
            }
        }
        treads.close();
        var reservations = new Settlement(Lease.of(base), plan.debits(), state);
        plan.close();
        if (hasDryEscapes(input, rows, removed, false)) {
            for (int i = removed.first(); i >= 0; i = removed.next(i)) {
                long key = removed.key(i);
                rows.putIfAbsent(key, row(key, (int) removed.value(i), NO_Y, WetKind.DRY, NO_KEY, null));
            }
        }
        int withdrawn = withdrawals.size();
        withdrawals.close();
        heights.close();
        input.pending.close();
        input.underlay.close();
        input.dryUnderlay.close();
        if (base instanceof PublicationSurvey source) source.stage("RELICTS");
        var wetland = relicts(form, input, active, rows, typed, control);
        removed.close();
        if (base instanceof PublicationSurvey source) source.stage("DRY_MATERIAL");
        dryMaterials(form, input, rows, control);
        input.surveyed.close();
        var facts = CompositionRows.pack(rows, Lease.of(base));
        if (base instanceof MaterialPlan planSource) planSource.materialColumns(facts.columns());
        return new Result(facts, reservations, firstFailure,
            shortfalls, fallbackGroups, input.retainedJoins.size(), withdrawn,
            wetland[0], wetland[1], wetland[2]);
    }

    private static void dryMaterials(StoredForm form, ExactBase input, Rows rows, SolveControl control) {
        var batch = new DryBatch(input, rows, control);
        dryCandidates(form, input, batch, control);
        if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) System.err.println("RTF_DRY_AHEAD taken=" + batch.taken);
    }

    private static void dryCandidates(StoredForm form, ExactBase input, DryBatch batch, SolveControl control) {
        var state = input.state;
        var reader = input.reader;
        var scratch = new BlockSample();
        var h = form.header;
        for (var tile : form.tiles) {
            if (tile == null || tile.landLaid == null) continue;
            int x0 = tile.tx * StoredForm.TILE, z0 = tile.tz * StoredForm.TILE;
            for (int j = 0; j < StoredForm.TILE && z0 + j < h.height; j++) {
                control.check();
                for (int i = 0; i < StoredForm.TILE && x0 + i < h.width; i++) {
                    int node = (j + StoredForm.APRON_LO) * StoredForm.EDGE + i + StoredForm.APRON_LO;
                    if ((tile.flags[node] & StoredForm.OWNED) == 0) continue;
                    if ((tile.flags[node] & StoredForm.FLOODPLAIN) == 0
                            && (tile.flags2 == null || (tile.flags2[node] & StoredForm.DEPOSIT) == 0)) continue;
                    if (!hasDepositSupport(tile, node)) continue;
                    // The reader selects the nearest node, with half-way ties toward positive coordinates.
                    int left = (int) Math.ceil(h.originX + (x0 + i - 0.5) * h.spacing);
                    int right = (int) Math.ceil(h.originX + (x0 + i + 0.5) * h.spacing);
                    int top = (int) Math.ceil(h.originZ + (z0 + j - 0.5) * h.spacing);
                    int bottom = (int) Math.ceil(h.originZ + (z0 + j + 0.5) * h.spacing);
                    for (int z = top; z < bottom; z++) {
                        for (int x = left; x < right; x++) {
                            if (reader.supportsDeposit(x, z, scratch)) batch.add(x, z);
                        }
                    }
                }
            }
        }
        batch.flush();
        if (state.finalSlopeCover.isEmpty() || state.alluvium == null) return;
        // Visit sparse credits in lattice order without retaining a second set of sorted keys.
        for (int node = 0; node < state.lattice.size; node++) {
            if ((node & 4095) == 0) control.check();
            if (state.alluvium[node] < 1 || !state.finalSlopeCover.containsKey(node)) continue;
            int x = (int) (state.epochOriginX + node % state.lattice.width * state.lattice.spacing);
            int z = (int) (state.epochOriginZ + node / state.lattice.width * state.lattice.spacing);
            if (state.retainedSlopeMaterial(x, z) != null) batch.add(x, z);
        }
        batch.flush();
    }

    static final class DryBatch {
        private static final int COLUMNS = 1024;
        private final ExactBase input;
        private final Rows rows;
        private final SolveControl control;
        private final Round6Contracts.PointFacts point;
        private final FluvialReader.PointDetail detail;
        private final BlockSample adjacent = new BlockSample();
        private final int[] cardinal = new int[4];
        private PublicationSurvey survey;
        private int[] coordinates;
        private int used;
        /** Candidates whose own sample came from a worker. */
        private long taken;

        DryBatch(ExactBase input, Rows rows, SolveControl control) {
            this.input = input;
            // Assembly scratch retires this batch's final detail and paired output together.
            this.detail = FluvialReader.PointDetail.open(input.lease);
            this.point = this.detail.point();
            this.rows = rows;
            this.control = control;
            this.survey = input.base instanceof PublicationSurvey source ? source : null;
        }

        void add(int x, int z) {
            control.check();
            long key = BlockWindow.key(x, z);
            if (rows.containsKey(key) || input.retainedJoins.contains(key)) return;
            if (survey != null && coordinates == null) {
                if (survey.reserveMaterial(dryBufferBytes())) coordinates = new int[2 * COLUMNS];
                else survey = null;
            }
            if (survey == null) {
                apply(x, z, null, 0);
                return;
            }
            coordinates[used++] = x;
            coordinates[used++] = z;
            if (used == coordinates.length) flush();
        }

        void flush() {
            if (used == 0) return;
            survey.materialBatch(coordinates, used, () -> {
                // The batch has rendered, so no renderer needs the credit that the samples borrow until it ends.
                try (var ahead = DryAhead.open(survey, used / 2, input.reader, input.state, input.quantizer)) {
                    if (ahead != null) ahead.fill(coordinates);
                    for (int i = 0; i < used; i += 2) {
                        control.check();
                        apply(coordinates[i], coordinates[i + 1], ahead, i / 2);
                    }
                }
            });
            used = 0;
        }

        /** Without samples ahead (null) the candidate number has no meaning. */
        private void apply(int x, int z, DryAhead ahead, int candidate) {
            long key = BlockWindow.key(x, z);
            if (rows.containsKey(key)) return;
            double raw = input.base.height(x, z);
            if (!Double.isFinite(raw)) return;
            int top;
            List<SurfaceMaterial.Layer> layers;
            if (ahead != null && ahead.holds(candidate, DryAhead.CENTRE, raw)) {
                taken++;
                if (!ahead.present(candidate, DryAhead.CENTRE)) return;
                top = ahead.solidTop(candidate, DryAhead.CENTRE);
                layers = ahead.layers(candidate);
            } else {
                input.reader.sampleCover(x, z, raw, detail, input.quantizer);
                if (!dry(point)) return;
                top = point.solidTopY;
                layers = SurfaceMaterial.dryLayers(input.state, x, z, point, detail);
            }
            SurfaceMaterial.contacts(rows, input.reader, input.base, input.quantizer, adjacent, x, z, cardinal, ahead, candidate);
            var material = SurfaceMaterial.dryColumn(x, z, top, layers, cardinal);
            if (material != null) rows.put(key, material);
        }

        /** Whether a point can carry dry material. */
        static boolean dry(Round6Contracts.PointFacts point) {
            return point.owned && point.wet == WetKind.DRY && Double.isFinite(point.ground);
        }
    }

    // The two possible cubic stencils along each axis span five nodes in total.
    private static boolean hasDepositSupport(StoredForm.Tile tile, int node) {
        for (int z = -2; z <= 2; z++) {
            for (int x = -2; x <= 2; x++) if (tile.landLaid[node + z * StoredForm.EDGE + x] >= 1) return true;
        }
        return false;
    }

    private static JointBlockComposition.Plan plan(ExactBase input, List<JointBlockComposition.Cut> cuts,
            List<JointBlockComposition.Allowance> allowances, List<JointBlockComposition.Group> groups, SolveControl control,
            MaterialWitness witness, boolean guarded) {
        if (witness != null) witness.plan(guarded, cuts.size(), allowances.size(), groups.size());
        return JointBlockComposition.compile(input, cuts, allowances, groups, candidate -> {
            for (var edit : candidate.changes().entrySet()) {
                if (edit.getValue() != Math.rint(edit.getValue())) {
                    throw new IllegalStateException("joint block edit is outside the quantized placement");
                }
            }
        }, control, witness);
    }

    /** Reject the connected exact proposal. The certified dry joins already exist in the input form. */
    private static void retainJoinedGroup(ExactBase input, Ordered safety,
                                          long first, SolveControl control) {
        var pending = input.pending;
        pending.used = 0;
        pending.add(first, 0);
        for (int head = 0; head < pending.used; head++) {
            control.check();
            long key = pending.keys[head];
            long encoded = safety.remove(key);
            if (encoded < 0) continue;
            var lift = lift(key, encoded);
            var joined = input.survey(key);
            if (joined == null || joined.wet() != WetKind.DRY || joined.solid() != lift.target()) {
                throw new IllegalStateException("Cannot retain certified dry join at " + BlockWindow.x(key) + "," + BlockWindow.z(key));
            }
            input.retainedJoins.put(key, 1);
            input.underlay.remove(key);
            int x = BlockWindow.x(key), z = BlockWindow.z(key);
            for (int i = 0; i < 4; i++) {
                long near = BlockWindow.key(x + X4[i], z + Z4[i]);
                if (safety.contains(near)) pending.add(near, 0);
            }
        }
    }

    /** A post-commit receipt must never break the atomic validation and debit loops.
     * Observe only the original parcel list, after settlement and its ownership handoff. */
    public static double settle(Result result, ErosionState state, MaterialWitness witness) {
        double rounding = settle(result, state);
        if (witness != null) {
            double area = state.lattice.cellArea();
            for (var debit : result.reservations()) {
                witness.settled(debit, area, state.supply.get(debit.node()));
            }
            witness.closed(rounding);
        }
        return rounding;
    }

    /** Settle only after the whole enhanced block form has passed its caller's final checks. */
    public static double settle(Result result, ErosionState state) {
        var reservations = result.reservations();
        double area = state.lattice.cellArea();
        // Validate every original parcel before the first write. The immutable proposal
        // already stores precisely those float bits, including signed zero. Its second
        // traversal can therefore settle directly without a duplicate float[count].
        for (int i = 0; i < reservations.size(); i++) {
            var debit = reservations.get(i);
            float before = state.supply.get(debit.node());
            if (Float.floatToRawIntBits(before) != Float.floatToRawIntBits(debit.originalThickness()) ||
                debit.spent() > before * area) throw new IllegalStateException("block parcel changed before settlement");
        }
        double rounding = 0;
        for (int i = 0; i < reservations.size(); i++) {
            var debit = reservations.get(i);
            float before = debit.originalThickness(), after = before;
            if (debit.spent() != 0) {
                double target = (before * area - debit.spent()) / area;
                after = (float) target;
                if (after > target) after = Math.nextDown(after);
                rounding += ((double) before - after) * area - debit.spent();
            }
            state.supply.set(debit.node(), after);
        }
        if (reservations instanceof Settlement debits) debits.lease.settled();
        return rounding;
    }

    private static Ordered safety(StoredForm form, ExactBase input,
            ExactProfileAssembly.Active active, SolveControl control, MaterialWitness witness) {
        var lifts = new Ordered(input.lease, "safety");
        for (var tile : form.tiles) {
            if (tile == null || tile.joins == null) continue;
            control.check();
            for (int i = 0; i < tile.joins.columns.length; i++) {
                long prior = tile.joins.columns[i];
                long key = BlockWindow.key((int) prior, (int) (prior >> 32));
                var measured = input.survey(key);
                if (measured == null || measured.wet() != WetKind.DRY || active.containsKey(key)) continue;
                int target = input.quantizer.solidTopY(tile.joins.heights[i]);
                if (target != measured.solid()) continue;
                var underlay = input.surveyUnderlay(key);
                if (target <= underlay.solid()) continue;
                input.underlay.put(key, underlay.solid());
                if (underlay.dry()) input.dryUnderlay.put(key, 1);
                long allowance = input.allowance(key, witness);
                if (!lifts.contains(key)) lifts.put(key, pair(allowance, target));
            }
        }
        return lifts;
    }

    /** Removing a repaired column leaves its exact underlay only when it still drains on dry ground. */
    private static boolean withdrawSafety(ExactBase input, ExactProfileAssembly.Active active,
            Rows rows, Ordered safety, long first,
            SolveControl control) {
        if (touchesActive(active, first) || !input.dryUnderlay.contains(first)) return false;
        var removed = input.removed;
        removed.clear();
        removed.put(first, (int) input.underlay.get(first, NO_Y));
        if (!hasDryEscapes(input, rows, removed, true)) {
            var pending = input.pending;
            pending.used = 0;
            pending.add(first, 0);
            for (int head = 0; head < pending.used; head++) {
                control.check();
                long key = pending.keys[head];
                int x = BlockWindow.x(key), z = BlockWindow.z(key);
                for (int i = 0; i < 4; i++) {
                    long near = BlockWindow.key(x + X4[i], z + Z4[i]);
                    if (!safety.contains(near) || removed.contains(near) || touchesActive(active, near)
                        || !input.dryUnderlay.contains(near)) continue;
                    removed.put(near, (int) input.underlay.get(near, NO_Y));
                    pending.add(near, 0);
                }
            }
            if (!hasDryEscapes(input, rows, removed, true)) return false;
        }
        for (int i = removed.first(); i >= 0; i = removed.next(i)) {
            long key = removed.key(i);
            rows.put(key, row(key, (int) removed.value(i), NO_Y, WetKind.DRY, NO_KEY, null));
            safety.remove(key);
        }
        return true;
    }

    private static Treads treads(StoredForm form, ExactBase input,
            ExactProfileAssembly.Active active, SolveControl control, MaterialWitness witness) {
        boolean typed = form.header.read.c4Hydraulics;
        var profiles = new Ordered(input.lease, "tread-profiles");
        var source = form.landformFacts().treads();
        for (int i = 0; i < source.size(); i++) profiles.put(source.get(i).surface(), i);
        var treads = new Treads(input.lease);
        var claimed = new Ordered(input.lease, "tread-claims");
        for (var entry : form.landformFacts().entries()) {
            if (entry.kind() != Membership.TERRACE) continue;
            int at = (int) profiles.get(entry.id(), -1);
            var profile = at < 0 ? null : source.get(at);
            if (typed && profile == null) continue;
            var bounds = entry.coverage().bounds();
            for (int z = bounds.minZ(); z <= bounds.maxZ(); z++) {
                control.check();
                for (int x = bounds.minX(); x <= bounds.maxX(); x++) {
                    if (Double.isNaN(entry.coverage().station(x, z))) continue;
                    long key = BlockWindow.key(x, z);
                    if (active.containsKey(key)) {
                        if (witness != null) witness.tread(entry.id(), entry.piece(), x, z, Double.NaN, NO_Y, NO_Y, "ACTIVE");
                        continue;
                    }
                    if (input.underlay.contains(key) || claimed.contains(key)) {
                        if (witness != null) witness.tread(entry.id(), entry.piece(), x, z, Double.NaN, NO_Y, NO_Y, "CLAIMED");
                        continue;
                    }
                    var measured = input.survey(key);
                    if (measured == null || measured.wet() != WetKind.DRY) {
                        if (witness != null) witness.tread(entry.id(), entry.piece(), x, z,
                            measured == null ? Double.NaN : measured.dryGround(), measured == null ? NO_Y : measured.solid(),
                            NO_Y, measured == null ? "NO_SURVEY" : "WET");
                        continue;
                    }
                    int target = measured.solid();
                    if (typed) {
                        if (!input.protectedLandAllows(x, z)) {
                            if (witness != null) witness.tread(entry.id(), entry.piece(), x, z, measured.dryGround(),
                                measured.solid(), NO_Y, "PROTECTED");
                            continue;
                        }
                        target = input.treadTop(form.header.read.riserWidth, profile, x, z, measured, entry.piece(), witness);
                        if (target < measured.solid() || target > measured.solid() && touchesActive(active, key)) {
                            if (witness != null && target != NO_Y) witness.tread(entry.id(), entry.piece(), x, z,
                                measured.dryGround(), measured.solid(), target, target < measured.solid() ? "LOW" : "ADJACENT");
                            continue;
                        }
                    } else {
                        if (!measured.legacyTread()) continue;
                        int bottom = input.surveyUnderlay(key).solid();
                        if (target <= bottom) continue;
                        input.underlay.put(key, bottom);
                    }
                    if (witness != null) witness.tread(entry.id(), entry.piece(), x, z, measured.dryGround(),
                        measured.solid(), target, !typed ? "LEGACY" : target == measured.solid() ? "SAME" : "LIFT");
                    claimed.put(key, 1);
                    treads.append(entry.id(), key, target);
                }
            }
        }
        claimed.close();
        profiles.close();
        return treads;
    }

    /** Every old route through the raised column can bypass it at its former integer crest. */
    private static boolean canRaiseTread(ExactBase input, Rows rows,
            Ordered heights, long key, int target) {
        int before = input.survey(key).solid(), x = BlockWindow.x(key), z = BlockWindow.z(key);
        int[] ring = new int[8];
        boolean escape = false;
        for (int i = 0; i < ring.length; i++) {
            long near = BlockWindow.key(x + RING_X[i], z + RING_Z[i]);
            var value = resolved(input, rows, near);
            if (((1 << i) & CARDINAL) != 0 && (value == null || value.wet() != WetKind.DRY)) return false;
            ring[i] = value == null || value.wet() != WetKind.DRY ? NO_Y : (int) heights.get(near, value.solid());
            if (((1 << i) & CARDINAL) != 0 && ring[i] <= before) escape = true;
        }
        if (!escape || !connectedRing(ring, before)) return false;
        for (int side = 1; side < ring.length; side += 2) {
            if (ring[side] > before && ring[side] < target && !connectedRing(ring, ring[side])) return false;
        }
        return true;
    }

    private static boolean connectedRing(int[] ring, int level) {
        int passable = 0;
        for (int i = 0; i < ring.length; i++) if (ring[i] != NO_Y && ring[i] <= level) passable |= 1 << i;
        int cardinal = passable & CARDINAL;
        if (cardinal == 0) return true;
        int start = Integer.numberOfTrailingZeros(cardinal);
        int seen = 1 << start;
        for (int direction : new int[]{1, -1}) {
            for (int step = 1; step < ring.length; step++) {
                int bit = 1 << Math.floorMod(start + direction * step, ring.length);
                if ((passable & bit) == 0) break;
                seen |= bit;
            }
        }
        return (seen & cardinal) == cardinal;
    }

    private static boolean touchesActive(ExactProfileAssembly.Active active, long key) {
        int x = BlockWindow.x(key), z = BlockWindow.z(key);
        for (int i = 0; i < X4.length; i++) {
            if (active.containsKey(BlockWindow.key(x + X4[i], z + Z4[i]))) return true;
        }
        return false;
    }

    private static boolean hasDryEscapes(ExactBase input, Rows rows,
            Ordered removed, boolean requireOwnedFrontier) {
        for (int i = removed.first(); i >= 0; i = removed.next(i)) {
            int x = BlockWindow.x(removed.key(i)), z = BlockWindow.z(removed.key(i)), height = (int) removed.value(i);
            boolean descends = false;
            for (int d = 0; d < 4; d++) {
                long key = BlockWindow.key(x + X4[d], z + Z4[d]);
                var neighbor = resolved(input, rows, key);
                if (neighbor == null) {
                    if (requireOwnedFrontier) return false;
                    continue;
                }
                if (neighbor.wet() != WetKind.DRY && height <= neighbor.water()) return false;
                if (neighbor.wet() == WetKind.DRY && removed.get(key, neighbor.solid()) < height) descends = true;
            }
            if (!descends) return false;
        }
        return true;
    }

    private static int[] relicts(StoredForm form, ExactBase input, ExactProfileAssembly.Active active,
                                 Rows rows, boolean typed, SolveControl control) {
        if (form.landformFacts().relicts().isEmpty()) return new int[3];
        var entries = form.landformFacts().entries();
        var basins = new Ordered(input.lease, "segment-basins");
        for (var piece : form.landformFacts().activePieces()) {
            long previous = basins.get(piece.segment(), piece.basin());
            basins.put(piece.segment(), previous == piece.basin() ? previous : NO_KEY);
        }
        var registeredMouths = new Ordered(input.lease, "mouths");
        var dryRows = new Ordered(input.lease, "relict-dry");
        java.util.function.BooleanSupplier reconcile = () -> ExactProfileAssembly.reconcileMouthSections(
            form, active, rows, registeredMouths, key -> {
                var value = resolved(input, rows, key);
                return value == null ? null : new ExactProfileAssembly.FrontierColumn(value.solid(), value.water(), value.wet());
            }, control);
        int sheets = 0, wet = 0, dry = 0;
        var features = form.landformFacts().relicts();
        // Stable kind order without another feature list. A legacy pass selects only wetlands.
        for (var phase : RelictCompiler.Kind.values()) for (var relict : features) {
            if (relict.kind() != phase || !typed && phase != RelictCompiler.Kind.WETLAND) continue;
            var coverage = coverage(entries, relict.id());
            if (coverage == null) continue;
            var event = form.epochHistory().events().get((int) relict.event());
            if (typed && event.receipt().oldBasin() != relict.basin()) continue;
            var original = event.former();
            var kind = switch (relict.kind()) {
                case OPEN_BRANCH -> WetKind.OPEN_BRANCH;
                case OXBOW -> WetKind.OXBOW;
                case WETLAND -> WetKind.WETLAND;
                case DRY_PALEOCHANNEL -> WetKind.DRY;
            };
            double water = kind == WetKind.WETLAND ? Math.min(original.water(0), original.water(original.size() - 1))
                : relict.waterLevel();
            int level = Double.isFinite(water) ? input.quantizer.waterTopY(water) : NO_Y;
            if ((kind == WetKind.OPEN_BRANCH && relict.plugs() != 0 || kind == WetKind.OXBOW && relict.plugs() != 3)
                || kind != WetKind.DRY && level == NO_Y) continue;
            try (var placed = RelictJournal.open(input.lease, kind, level, relict.id(), dryRows);
                 var mouths = new Ordered(input.lease, "new-mouths")) {
                int checkedCount, checkedWet, checkedDry;
                try (var ground = WetlandSheets.open(input.lease, kind, level)) {
                    for (var part : coverage) ground.include(part, control);
                    var end = coverage.getLast();
                    for (ground.rewind(); ground.next(control); ) {
                        int x = ground.x(), z = ground.z();
                        long key = BlockWindow.key(x, z);
                        var value = resolved(input, rows, key);
                        if (value == null) continue;
                        ground.measure(value.solid(), value.wet());
                        if (kind == WetKind.OPEN_BRANCH && value.wet() == WetKind.RIVER && value.water() == level
                            && end instanceof PointMembershipIndex.Band band
                            && Math.hypot(x - band.x1(), z - band.z1()) <= band.r1() + 1.0) {
                            var sampled = input.survey(key);
                            if (sampled != null && basins.get(sampled.segment(), NO_KEY) == relict.basin()) {
                                ground.riverMouth();
                            }
                        }
                        if (!ground.member() || input.retainedJoins.contains(key) || typed && rows.containsKey(key)) continue;
                        if (kind == WetKind.OXBOW && value.wet() == WetKind.LAKE && value.water() == level
                            && input.oxbowLakeAllows(x, z, key)) {
                            ground.matchingLake(input.survey(key).lake());
                        } else if (value.wet() == WetKind.DRY && input.protectedLandAllows(x, z)) {
                            if (typed) {
                                boolean bank = touchesActive(active, key);
                                ground.land(kind == WetKind.OPEN_BRANCH || !bank, kind != WetKind.OPEN_BRANCH);
                            } else {
                                ground.land(!input.survey(key).legacyTread(), false);
                            }
                        }
                    }
                    var checked = ground.certify(control);
                    checkedCount = checked.count();
                    checkedWet = checked.wetColumns();
                    checkedDry = checked.dryMembers();
                    for (ground.rewind(); ground.next(control); ) {
                        if (!ground.member() || ground.solid() == NO_Y) continue;
                        int x = ground.x(), z = ground.z(), solid = ground.solid();
                        long key = BlockWindow.key(x, z);
                        if (input.retainedJoins.contains(key)) continue;
                        if (ground.water() != NO_Y) {
                            placed.wet(key, solid);
                            if (kind == WetKind.OPEN_BRANCH && touchesActive(active, key)) mouths.put(key, 1);
                        } else if (!typed && ground.dry() && !rows.containsKey(key)) {
                            // The legacy material pass keeps one dry relict surface layer when there is no water.
                            placed.legacyDry(key, solid);
                        } else if (ground.drySurface()) {
                            int top = kind == WetKind.DRY && ground.admitted()
                                ? grooveTop(input, rows, coverage, original, relict, key, solid) : solid;
                            placed.deferDry(key, top);
                        }
                    }
                }
                if (!placed.commit(rows, mouths, registeredMouths, reconcile)) continue;
                if (kind == WetKind.WETLAND) {
                    sheets += checkedCount;
                    wet += checkedWet;
                    if (!typed) dry += checkedDry;
                }
            }
        }
        dry += rows.installDry(dryRows);
        basins.close();
        registeredMouths.close();
        dryRows.close();
        return new int[]{sheets, wet, dry};
    }

    // LandformFacts orders entries by kind code, id and piece. Borrow its contiguous slice.
    private static List<PointMembershipIndex.Coverage> coverage(List<PointMembershipIndex.Entry> entries, long id) {
        int low = 0, high = entries.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            var e = entries.get(mid);
            if (e.kind().code < Membership.RELICT.code || e.kind() == Membership.RELICT && e.id() < id) low = mid + 1;
            else high = mid;
        }
        int first = low;
        while (low < entries.size() && entries.get(low).kind() == Membership.RELICT && entries.get(low).id() == id) low++;
        if (low == first) return null;
        int count = low - first;
        return new java.util.AbstractList<>() {
            @Override public int size() { return count; }
            @Override public PointMembershipIndex.Coverage get(int i) {
                return entries.get(first + java.util.Objects.checkIndex(i, count)).coverage();
            }
        };
    }

    /** Keep a lower, draining remnant of the archived bed without removing already accounted fill. */
    private static int grooveTop(ExactBase input, Rows rows,
            List<PointMembershipIndex.Coverage> coverage, Round6Contracts.Span former,
            LandformFacts.Relict relict, long key, int ground) {
        if (relict.retainedInfill() > 0 || ground <= input.seaFloor) return ground;
        int x = BlockWindow.x(key), z = BlockWindow.z(key), target = ground;
        for (int j = 0; j < coverage.size(); j++) {
            var piece = coverage.get(j);
            double station = piece.station(x, z);
            if (!(piece instanceof PointMembershipIndex.Band band) || Double.isNaN(station)) continue;
            double radius = band.r0() + station * (band.r1() - band.r0());
            int segment = relict.first() + j;
            if (segment >= relict.last() || piece.signedEdge(x, z, station) > -radius * 0.5) continue;
            double archived = former.ground(segment) + station * (former.ground(segment + 1) - former.ground(segment));
            if (input.quantizer.solidTopY(archived) < ground) target = ground - 1;
        }
        if (target >= ground) return ground;
        input.removed.clear();
        input.removed.put(key, target);
        return hasDryEscapes(input, rows, input.removed, true) ? target : ground;
    }

    private static Resolved resolved(ExactBase input, Rows rows, long key) {
        var row = rows.get(key);
        if (row != null) return new Resolved(row.solidTopY(), row.waterTopY(), row.wet());
        var value = input.survey(key);
        return value == null ? null : new Resolved(value.solid(), value.water(), value.wet());
    }

    private static BlockFacts.Column row(long key, int solid, int water, WetKind kind, long source, BlockFacts.Section section) {
        return new BlockFacts.Column(BlockWindow.x(key), BlockWindow.z(key), solid, water, kind, Material.BASE,
            0, NO_KEY, false, source, section, List.of());
    }

    private static BlockFacts.Column surface(long key, int solid, int water, WetKind kind, Material material, long source) {
        return new BlockFacts.Column(BlockWindow.x(key), BlockWindow.z(key), solid, water, kind, material,
            1, source, false, source, null, List.of());
    }

    static WetKind wetKind(BlockSample sample) {
        if (!Double.isFinite(sample.water)) return WetKind.DRY;
        return switch (sample.landform) {
            case BlockSample.CHANNEL -> WetKind.RIVER;
            case BlockSample.LAKE -> WetKind.LAKE;
            case BlockSample.SEA -> WetKind.SEA;
            case BlockSample.OPEN_BRANCH -> WetKind.OPEN_BRANCH;
            case BlockSample.OXBOW -> WetKind.OXBOW;
            case BlockSample.WETLAND -> WetKind.WETLAND;
            default -> throw new IllegalStateException("unknown wet placement kind");
        };
    }

    /** Aggregates only page-level changes. On exceptions the rest of this assembly
     * leaves scope together, including partially staged proposals. */
    private static final class Scratch implements Lease, AutoCloseable {
        private final Lease owner;
        private static final class Balance {
            long capacity, live;
        }

        private final Map<String, Balance> parts = new HashMap<>();

        Scratch(Lease owner) { this.owner = owner; }

        long bytes() {
            long bytes = 0;
            for (var part : parts.values()) bytes = Math.addExact(bytes, part.capacity);
            return bytes;
        }

        @Override public void reserveRequired(String part, long bytes) {
            owner.reserveRequired(part, bytes);
            parts.computeIfAbsent(part, key -> new Balance()).capacity += bytes;
        }

        @Override public void allocated(String part, long bytes) {
            owner.allocated(part, bytes);
            parts.get(part).live += bytes;
        }

        @Override public void releaseReserved(String part, long bytes) {
            owner.releaseReserved(part, bytes);
            parts.get(part).capacity -= bytes;
        }

        @Override public void retire(String part, long bytes) {
            owner.retire(part, bytes);
            var balance = parts.get(part);
            balance.capacity -= bytes;
            balance.live -= bytes;
        }

        @Override public void close() {
            parts.forEach((part, balance) -> {
                long pending = balance.capacity - balance.live;
                if (pending != 0) owner.releaseReserved(part, pending);
                if (balance.live != 0) owner.retire(part, balance.live);
            });
            parts.clear();
        }
    }

    /** One feature shares its source, kind and water plane. The ordered values hold the
     * signed solid top and two dry tags, so no edit-log bytes are needed before approval. */
    static final class RelictJournal implements AutoCloseable {
        private static final String PART = "relict-rows";
        private static final long BASE = 80, LEGACY = 1L << 32, DEFERRED = 2L << 32;
        private final Lease lease;
        private final Ordered values, dryRows;
        private final WetKind kind;
        private final int level;
        private final long source;

        static RelictJournal open(Lease lease, WetKind kind, int level, long source, Ordered dryRows) {
            var values = new Ordered(lease, PART);
            try {
                lease.reserveRequired(PART, BASE);
                var journal = new RelictJournal(lease, values, dryRows, kind, level, source);
                lease.allocated(PART, BASE);
                return journal;
            } catch (RuntimeException | Error failure) {
                values.close();
                throw failure;
            }
        }

        private RelictJournal(Lease lease, Ordered values, Ordered dryRows, WetKind kind, int level, long source) {
            this.lease = lease;
            this.values = values;
            this.dryRows = dryRows;
            this.kind = kind;
            this.level = level;
            this.source = source;
        }

        long bytes() { return values.bytes() == 0 ? 0 : Math.addExact(BASE, values.bytes()); }

        void wet(long key, int solid) { values.put(key, Integer.toUnsignedLong(solid)); }
        void legacyDry(long key, int solid) { values.put(key, LEGACY | Integer.toUnsignedLong(solid)); }
        void deferDry(long key, int solid) {
            if (!dryRows.contains(key)) values.put(key, DEFERRED | Integer.toUnsignedLong(solid));
        }

        private long visible(long key) {
            long value = values.get(key, -1);
            return value >= DEFERRED ? -1 : value;
        }

        private BlockFacts.Column column(long key, long value) {
            int solid = (int) value;
            if (value >= LEGACY) {
                var material = kind == WetKind.DRY ? Material.DRY_PALEOCHANNEL : Material.OXBOW_WETLAND;
                return surface(key, solid, NO_Y, WetKind.DRY, material, source);
            }
            if (kind == WetKind.OPEN_BRANCH) return row(key, solid, level, kind, source, null);
            var material = kind == WetKind.WETLAND ? Material.WETLAND_MUD : Material.OXBOW_WETLAND;
            return surface(key, solid, level, kind, material, source);
        }

        boolean commit(Rows rows, Ordered mouths, Ordered registered, java.util.function.BooleanSupplier reconcile) {
            if (mouths.size() != 0) {
                for (int i = mouths.first(); i >= 0; i = mouths.next(i)) registered.put(mouths.key(i), 1);
                rows.pending = this;
                boolean accepted = false;
                try {
                    accepted = reconcile.getAsBoolean();
                } finally {
                    rows.pending = null;
                    if (!accepted) {
                        for (int i = mouths.first(); i >= 0; i = mouths.next(i)) registered.remove(mouths.key(i));
                    }
                }
                if (!accepted) return false;
            }
            for (int i = values.first(); i >= 0; i = values.next(i)) {
                long key = values.key(i), value = values.value(i);
                long offset = rows.log.append(column(key, value));
                if (value >= DEFERRED) dryRows.put(key, kind == WetKind.WETLAND ? ~offset : offset);
                else rows.install(key, offset);
            }
            return true;
        }

        @Override public void close() {
            if (values.bytes() == 0) return;
            values.close();
            lease.retire(PART, BASE);
        }
    }

    /** Immutable active rows plus a mutable, signed-key overlay. Values are addresses, so
     * overwriting a row does not retain an expanded column, section or span list. */
    static final class Rows implements Iterable<BlockFacts.Column>, SurfaceMaterial.Lookup, AutoCloseable {
        final ExactProfileAssembly.Active active;
        final Ordered changes;
        final BlockFacts.EditLog log;
        private RelictJournal pending;
        int size;

        Rows(ExactProfileAssembly.Active active, Lease lease) {
            this.active = active;
            this.size = active.size();
            changes = new Ordered(lease, "row-addresses");
            log = new BlockFacts.EditLog(lease);
        }

        long bytes() { return Math.addExact(changes.bytes(), log.bytes()); }

        @Override public void close() {
            pending = null;
            changes.close();
            log.close();
        }

        BlockFacts.Column get(long key) {
            if (pending != null) {
                long value = pending.visible(key);
                if (value >= 0) return pending.column(key, value);
            }
            long at = changes.get(key, -1);
            if (at >= 0) return log.get(at);
            int index = active.search(key);
            return index < 0 ? null : active.block(index);
        }

        @Override public BlockFacts.Column at(int x, int z) { return get(BlockWindow.key(x, z)); }

        @Override public int solidTop(int x, int z) {
            if (pending != null) return SurfaceMaterial.Lookup.super.solidTop(x, z);
            long key = BlockWindow.key(x, z), at = changes.get(key, -1);
            if (at >= 0) return log.solidTop(at);
            int index = active.search(key);
            return index < 0 ? NO_Y : active.solidTop(index);
        }

        boolean containsKey(long key) {
            return pending != null && pending.visible(key) >= 0 || changes.contains(key) || active.containsKey(key);
        }

        private void install(long key, long offset) {
            if (changes.put(key, offset) < 0 && !active.containsKey(key)) size = Math.incrementExact(size);
        }

        void put(long key, BlockFacts.Column column) { install(key, log.append(column)); }

        void putIfAbsent(long key, BlockFacts.Column column) {
            if (!containsKey(key)) put(key, column);
        }

        int installDry(Ordered dryRows) {
            int dry = 0;
            for (int i = dryRows.first(); i >= 0; i = dryRows.next(i)) {
                long key = dryRows.key(i), offset = dryRows.value(i);
                if (!containsKey(key)) {
                    if (offset < 0) dry++;
                    install(key, offset < 0 ? ~offset : offset);
                }
            }
            return dry;
        }

        @Override public java.util.Iterator<BlockFacts.Column> iterator() { return from(0, changes.first()); }

        /** From an active row and the first edit at or behind it. Any thread, while the rows do not change. */
        java.util.Iterator<BlockFacts.Column> from(int activeRow, int firstEdit) {
            return new java.util.Iterator<>() {
                int base = activeRow, edit = firstEdit;
                @Override public boolean hasNext() { return base < active.size() || edit >= 0; }
                @Override public BlockFacts.Column next() {
                    if (!hasNext()) throw new java.util.NoSuchElementException();
                    if (edit < 0 || base < active.size() && active.key(base) < changes.key(edit)) return active.block(base++);
                    if (base < active.size() && active.key(base) == changes.key(edit)) base++;
                    long at = changes.value(edit);
                    edit = changes.next(edit);
                    return log.get(at);
                }
            };
        }
    }

    /** Primitive pairs for lifts, grouped terrace links and parcel snapshots. The two
     * arrays grow together. The old buffers remain charged until both copies finish. */
    private static class Pairs implements AutoCloseable {
        final Lease lease;
        final String part;
        long[] keys, values;
        int used;
        long bytes;

        Pairs(Lease lease, String part) {
            this.lease = lease;
            this.part = part;
            bytes = 96;
            lease.reserveRequired(part, bytes);
            lease.allocated(part, bytes);
        }

        void ensure(int size) {
            if (size == 0 || keys != null && size <= keys.length) return;
            int n = keys == null ? Math.max(16, size) : Math.max(size, Math.toIntExact(Math.min(Integer.MAX_VALUE - 8L, 2L * keys.length)));
            long added = 2 * Lease.array(8L * n);
            long old = bytes - 96;
            lease.reserveRequired(part, added);
            keys = keys == null ? new long[n] : Arrays.copyOf(keys, n);
            values = values == null ? new long[n] : Arrays.copyOf(values, n);
            lease.allocated(part, added);
            if (old != 0) lease.retire(part, old);
            bytes = added + 96;
        }

        int add(long key, long value) {
            ensure(Math.incrementExact(used));
            keys[used] = key;
            values[used] = value;
            return used++;
        }

        long bytes() { return bytes; }

        @Override public void close() {
            if (bytes == 0) return;
            keys = values = null;
            lease.retire(part, bytes);
            bytes = 0;
        }
    }

    private static long pair(long high, int low) {
        return ((long) Math.toIntExact(high) << 32) | Integer.toUnsignedLong(low);
    }

    private static JointBlockComposition.Lift lift(long key, long pair) {
        return new JointBlockComposition.Lift(key, pair >>> 32, (int) pair);
    }

    private static final class Treads extends Pairs {
        private final Ordered groups;

        Treads(Lease lease) {
            super(lease, "treads");
            groups = new Ordered(lease, "tread-groups");
        }

        void append(long group, long key, int top) {
            int i = add(key, pair(top, -1));
            long ends = groups.get(group, -1);
            if (ends == -1) groups.put(group, pair(i, i));
            else {
                values[(int) ends] = pair(values[(int) ends] >> 32, i);
                groups.put(group, pair(ends >>> 32, i));
            }
        }

        int first(int group) { return (int) (groups.value(group) >>> 32); }
        int next(int i) { return (int) values[i]; }
        int top(int i) { return (int) (values[i] >> 32); }
        @Override long bytes() { return super.bytes() + groups.bytes(); }
        @Override public void close() { groups.close(); super.close(); }
    }

    /** One slot per terrace plus a replaceable safety proposal. Reuse the directory
     * across safety retries, preserving the lift order within each group. */
    private static final class Groups extends java.util.AbstractList<JointBlockComposition.Group> implements AutoCloseable {
        private final Lease lease;
        private JointBlockComposition.Group[] groups;
        private int count;
        private long charge, live;

        Groups(Lease lease, int terraces) {
            this.lease = lease;
            int capacity = Math.incrementExact(terraces);
            live = 80 + Lease.array(8L * capacity);
            charge = live + 112L * capacity;
            lease.reserveRequired("lift-groups", charge);
            groups = new JointBlockComposition.Group[capacity];
            lease.allocated("lift-groups", live);
        }

        // Credit the completed list once. The temporary safety slot can be replaced
        // repeatedly and is counted only when retained by the second list.
        void creditBuiltGroups() {
            if (count == 0) return;
            long built = 112L * count;
            lease.allocated("lift-groups", built);
            live += built;
        }

        long bytes() { return charge; }
        @Override public int size() { return count; }
        @Override public JointBlockComposition.Group get(int i) {
            return groups[java.util.Objects.checkIndex(i, count)];
        }
        @Override public boolean add(JointBlockComposition.Group group) {
            groups[count++] = group;
            return true;
        }

        void removeSafety() {
            if (count > 0 && groups[count - 1].phase() == JointBlockComposition.Phase.SAFETY) groups[--count] = null;
        }

        @Override public void close() {
            groups = null;
            if (live != charge) lease.releaseReserved("lift-groups", charge - live);
            lease.retire("lift-groups", live);
            charge = live = 0;
        }
    }

    private static final class Lifts extends Pairs {
        Lifts(Lease lease) { super(lease, "lift-columns"); }

        List<JointBlockComposition.Lift> range(int start) {
            int n = used - start;
            return new java.util.AbstractList<>() {
                @Override public int size() { return n; }
                @Override public JointBlockComposition.Lift get(int i) {
                    int at = start + java.util.Objects.checkIndex(i, n);
                    return lift(keys[at], values[at]);
                }
            };
        }

        List<JointBlockComposition.Lift> snapshot(Ordered map) {
            used = 0;
            ensure(map.size());
            for (int i = map.first(); i >= 0; i = map.next(i)) add(map.key(i), map.value(i));
            return range(0);
        }
    }

    private static final class Parcels extends Pairs {
        Parcels(Lease lease, Ordered allowances) {
            super(lease, "parcels");
            ensure(allowances.size());
            for (int i = allowances.first(); i >= 0; i = allowances.next(i)) add(allowances.key(i), allowances.value(i));
        }

        List<JointBlockComposition.Allowance> view() {
            return new java.util.AbstractList<>() {
                @Override public int size() { return used; }
                @Override public JointBlockComposition.Allowance get(int i) {
                    java.util.Objects.checkIndex(i, used);
                    return new JointBlockComposition.Allowance(keys[i], Double.longBitsToDouble(values[i]));
                }
            };
        }
    }

    /** A debit remains a proposal through material generation and the caller's final validation. */
    private static final class Settlement extends java.util.AbstractList<Reservation> {
        final Lease lease;
        final int[] nodes;
        final float[] original;
        final double[] spent, returned;
        int size;

        Settlement(Lease lease, List<JointBlockComposition.Debit> debits, ErosionState state) {
            this.lease = lease;
            int n = debits.size();
            lease.reserveRequired("block-settlement", bytes(n));
            nodes = new int[n];
            original = new float[n];
            spent = new double[n];
            returned = new double[n];
            lease.allocated("block-settlement", bytes());
            for (var debit : debits) {
                if (debit.allowance() >= state.lattice.size) continue;
                int node = Math.toIntExact(debit.allowance());
                nodes[size] = node;
                original[size] = state.supply.get(node);
                spent[size] = debit.spent();
                returned[size++] = debit.returned();
            }
        }

        static long bytes(int n) { return 80 + 2 * Lease.array(4L * n) + 2 * Lease.array(8L * n); }
        long bytes() { return bytes(nodes.length); }
        @Override public int size() { return size; }
        @Override public Reservation get(int i) {
            java.util.Objects.checkIndex(i, size);
            return new Reservation(nodes[i], original[i], spent[i], returned[i]);
        }
    }

    /** One-based chain links leave the entire signed key space available to block columns. */
    private static final class SurveyCache implements AutoCloseable {
        private static final String PART = "block-survey";
        private static final int SHIFT = 13, SLOTS = 1 << SHIFT, MASK = SLOTS - 1;
        private static final long FIXED = 80;
        private final Lease lease;
        private Page[] pages;
        private int[] heads;
        private int size;
        private long bytes;

        private static final class Page {
            final long[] keys = new long[SLOTS], ground = new long[SLOTS];
            final int[] solid = new int[SLOTS], water = new int[SLOTS], segment = new int[SLOTS];
            final int[] lake = new int[SLOTS], next = new int[SLOTS];
            final byte[] flags = new byte[SLOTS];

            static long bytes() {
                long longs = Math.multiplyExact(2L, Lease.array(8L * SLOTS));
                long ints = Math.multiplyExact(5L, Lease.array(4L * SLOTS));
                return Math.addExact(Math.addExact(96L, Lease.array(SLOTS)), Math.addExact(longs, ints));
            }

            Surveyed read(int i) {
                // WetKind's stable code occupies the low seven bits. The sign bit marks a legacy tread.
                WetKind wet = switch (flags[i] & 127) {
                    case 0 -> WetKind.DRY;
                    case 1 -> WetKind.RIVER;
                    case 2 -> WetKind.LAKE;
                    case 3 -> WetKind.SEA;
                    case 4 -> WetKind.OPEN_BRANCH;
                    case 5 -> WetKind.OXBOW;
                    case 6 -> WetKind.WETLAND;
                    default -> throw new IllegalStateException("Unknown surveyed wet kind");
                };
                return new Surveyed(Double.longBitsToDouble(ground[i]), solid[i], water[i], wet,
                    segment[i], lake[i], flags[i] < 0);
            }
        }

        SurveyCache(Lease lease) {
            this.lease = lease;
            lease.reserveRequired(PART, FIXED);
            bytes = FIXED;
            lease.allocated(PART, FIXED);
        }

        long bytes() { return bytes; }

        Surveyed get(long key) {
            int slot = find(key, hash(key));
            return slot < 0 ? null : pages[slot >>> SHIFT].read(slot & MASK);
        }

        void put(long key, Surveyed measured) {
            int hash = hash(key);
            int slot = find(key, hash);
            byte flags = (byte) (measured.wet().code | (measured.legacyTread() ? 128 : 0));
            if (slot < 0) {
                slot = size;
                int link = Math.incrementExact(size);
                if ((slot & MASK) == 0) appendPage(slot >>> SHIFT);
                int bucket = hash & (heads.length - 1);
                Page page = pages[slot >>> SHIFT];
                page.keys[slot & MASK] = key;
                page.next[slot & MASK] = heads[bucket];
                heads[bucket] = link;
                size = link;
            }
            Page page = pages[slot >>> SHIFT];
            int at = slot & MASK;
            page.ground[at] = Double.doubleToRawLongBits(measured.dryGround());
            page.solid[at] = measured.solid();
            page.water[at] = measured.water();
            page.segment[at] = measured.segment();
            page.lake[at] = measured.lake();
            page.flags[at] = flags;
        }

        private static int hash(long key) {
            long mixed = (key ^ (key >>> 33)) * 0xff51afd7ed558ccdL;
            mixed = (mixed ^ (mixed >>> 33)) * 0xc4ceb9fe1a85ec53L;
            return (int) (mixed ^ (mixed >>> 33));
        }

        private int find(long key, int hash) {
            if (bytes == 0) throw new IllegalStateException("Survey cache closed");
            if (heads == null) return -1;
            int link = heads[hash & (heads.length - 1)];
            while (link != 0) {
                int slot = link - 1;
                Page page = pages[slot >>> SHIFT];
                int at = slot & MASK;
                if (page.keys[at] == key) return slot;
                link = page.next[at];
            }
            return -1;
        }

        private void appendPage(int page) {
            boolean grow = pages == null || page == pages.length;
            int capacity = pages == null ? 1 : grow ? Math.multiplyExact(2, page) : pages.length;
            int buckets = Math.toIntExact(Math.min(1L << 30, Math.multiplyExact((long) capacity, SLOTS)));
            boolean rehash = heads == null || buckets != heads.length;
            long added = Page.bytes(), old = 0;
            if (grow) {
                added = Math.addExact(added, Lease.array(Math.multiplyExact(8L, capacity)));
                if (pages != null) old = Lease.array(Math.multiplyExact(8L, pages.length));
            }
            if (rehash) {
                added = Math.addExact(added, Lease.array(Math.multiplyExact(4L, buckets)));
                if (heads != null) old = Math.addExact(old, Lease.array(Math.multiplyExact(4L, heads.length)));
            }
            long retained = Math.addExact(bytes, Math.subtractExact(added, old));
            lease.reserveRequired(PART, added);
            Page[] directory = pages == null ? new Page[capacity] : grow ? Arrays.copyOf(pages, capacity) : pages;
            directory[page] = new Page();
            if (rehash) {
                // Rebuild only the chains, in place, after all allocations have succeeded.
                int[] replacement = new int[buckets];
                for (int slot = 0; slot < size; slot++) {
                    Page data = directory[slot >>> SHIFT];
                    int at = slot & MASK;
                    int bucket = hash(data.keys[at]) & (buckets - 1);
                    data.next[at] = replacement[bucket];
                    replacement[bucket] = slot + 1;
                }
                heads = replacement;
            }
            pages = directory;
            bytes = retained;
            lease.allocated(PART, added);
            if (old != 0) lease.retire(PART, old);
        }

        @Override public void close() {
            if (bytes == 0) return;
            long retired = bytes;
            pages = null;
            heads = null;
            bytes = 0;
            lease.retire(PART, retired);
        }
    }

    /**
     * Signed column keys with primitive values. AVL rotations preserve slot identity and
     * a separate successor chain gives a linear walk over only the surviving entries.
     */
    static final class Ordered implements AutoCloseable {
        private static final int FIRST_SHIFT = 4, FULL_SHIFT = 10;
        // Three references, two longs and five ints, including alignment and a header allowance.
        private static final long BASE = 96;

        private static final class Page {
            final long[] keys, values;
            final int[] left, right, next;
            final byte[] height;

            Page(int slots) {
                keys = new long[slots];
                values = new long[slots];
                left = new int[slots];
                right = new int[slots];
                next = new int[slots];
                height = new byte[slots];
            }

            int at(int cursor) { return cursor & (keys.length - 1); }

            static long bytes(int slots) {
                long longs = Math.multiplyExact(2L, Lease.array(Math.multiplyExact(8L, slots)));
                long ints = Math.multiplyExact(3L, Lease.array(Math.multiplyExact(4L, slots)));
                return Math.addExact(Math.addExact(80L, Lease.array(slots)), Math.addExact(longs, ints));
            }
        }

        private final Lease lease;
        private final String part;
        private Page[] pages;
        private long retained, previous;
        private int size, used, root = -1, first = -1, free = -1;

        Ordered(Lease lease, String part) {
            this.lease = lease;
            this.part = part;
            lease.reserveRequired(part, BASE);
            retained = BASE;
            lease.allocated(part, BASE);
        }

        long bytes() { return retained; }
        int size() { return size; }
        void clear() {
            size = used = 0;
            root = first = free = -1;
        }

        int first() { return first; }
        int next(int cursor) { Page p = page(cursor); return p.next[p.at(cursor)]; }
        long key(int cursor) { Page p = page(cursor); return p.keys[p.at(cursor)]; }
        long value(int cursor) { Page p = page(cursor); return p.values[p.at(cursor)]; }

        // Start at 16, 16, 32, 64, ... then use 1024-slot pages. Every page is naturally
        // aligned to its own length, so growing the directory never moves a live entry.
        private static int index(int cursor) {
            return cursor < (1 << FULL_SHIFT)
                ? Math.max(0, Integer.SIZE - Integer.numberOfLeadingZeros(cursor) - FIRST_SHIFT)
                : (cursor >>> FULL_SHIFT) + (FULL_SHIFT - FIRST_SHIFT);
        }

        private Page page(int cursor) { return pages[index(cursor)]; }

        private Page addPage(int index) {
            int slots = 1 << Math.min(FULL_SHIFT, FIRST_SHIFT + Math.max(0, index - 1));
            int prior = pages == null ? 0 : pages.length;
            int capacity = prior == 0 ? 4 : index < prior ? prior : Math.toIntExact(Math.multiplyExact(2L, prior));
            long old = capacity != prior && prior != 0 ? Lease.array(Math.multiplyExact(8L, prior)) : 0;
            long directory = capacity == prior ? 0 : Lease.array(Math.multiplyExact(8L, capacity));
            long grant = Math.addExact(directory, Page.bytes(slots));
            long peak = Math.addExact(retained, grant);
            lease.reserveRequired(part, grant);
            Page page = new Page(slots);
            if (prior == 0) pages = new Page[capacity];
            else if (capacity != prior) pages = java.util.Arrays.copyOf(pages, capacity);
            pages[index] = page;
            retained = peak;
            lease.allocated(part, grant);
            if (old != 0) {
                retained = Math.subtractExact(retained, old);
                lease.retire(part, old);
            }
            return page;
        }

        private int allocate(long key, long value, int before, int after) {
            int cursor;
            Page p;
            if (free >= 0) {
                cursor = free;
                p = page(cursor);
                free = p.left[p.at(cursor)];
            } else {
                int limit = Math.toIntExact(Math.addExact((long) used, 1L));
                cursor = used;
                int i = index(cursor);
                p = pages == null || i >= pages.length || pages[i] == null ? addPage(i) : pages[i];
                used = limit;
            }
            int at = p.at(cursor);
            p.keys[at] = key;
            p.values[at] = value;
            p.left[at] = p.right[at] = -1;
            p.height[at] = 1;
            p.next[at] = after;
            link(before, cursor);
            size = Math.incrementExact(size);
            return cursor;
        }

        private void link(int before, int after) {
            if (before < 0) first = after;
            else {
                Page p = page(before);
                p.next[p.at(before)] = after;
            }
        }

        private int find(long key) {
            int node = root;
            while (node >= 0) {
                Page p = page(node);
                int at = p.at(node);
                if (key == p.keys[at]) return node;
                node = key < p.keys[at] ? p.left[at] : p.right[at];
            }
            return -1;
        }

        boolean contains(long key) { return find(key) >= 0; }

        long get(long key, long fallback) {
            int node = find(key);
            return node < 0 ? fallback : value(node);
        }

        long put(long key, long value) {
            if (retained == 0) throw new IllegalStateException("Closed ordered columns");
            previous = -1;
            root = insert(root, key, value, -1, -1);
            return previous;
        }

        private int insert(int node, long key, long value, int before, int after) {
            if (node < 0) return allocate(key, value, before, after);
            Page p = page(node);
            int at = p.at(node), oldSize = size;
            if (key < p.keys[at]) p.left[at] = insert(p.left[at], key, value, before, node);
            else if (key > p.keys[at]) p.right[at] = insert(p.right[at], key, value, node, after);
            else {
                previous = p.values[at];
                p.values[at] = value;
            }
            return oldSize == size ? node : balance(node);
        }

        long remove(long key) {
            previous = -1;
            root = erase(root, key, -1);
            return previous;
        }

        private int erase(int node, long key, int before) {
            if (node < 0) return -1;
            Page p = page(node);
            int at = p.at(node), oldSize = size;
            if (key < p.keys[at]) p.left[at] = erase(p.left[at], key, before);
            else if (key > p.keys[at]) p.right[at] = erase(p.right[at], key, node);
            else {
                int left = p.left[at], right = p.right[at], after = p.next[at];
                for (int n = left; n >= 0; ) {
                    before = n;
                    Page q = page(n);
                    n = q.right[q.at(n)];
                }
                link(before, after);
                previous = p.values[at];
                // The removed slot's left link becomes the free list. Keep next intact
                // until reuse so that a walk may remove its current entry.
                p.left[at] = free;
                free = node;
                size--;
                if (left < 0) return right;
                if (right < 0) return left;
                // Move the successor itself, preserving every other live cursor.
                Page successor = page(after);
                int slot = successor.at(after);
                int rest = detachFirst(right);
                successor.left[slot] = left;
                successor.right[slot] = rest;
                return balance(after);
            }
            return oldSize == size ? node : balance(node);
        }

        private int detachFirst(int node) {
            Page p = page(node);
            int at = p.at(node);
            if (p.left[at] < 0) return p.right[at];
            p.left[at] = detachFirst(p.left[at]);
            return balance(node);
        }

        private int height(int node) {
            if (node < 0) return 0;
            Page p = page(node);
            return p.height[p.at(node)];
        }

        private void update(Page p, int at) {
            // An AVL tree with at most Integer.MAX_VALUE slots has height below 46.
            p.height[at] = (byte) (1 + Math.max(height(p.left[at]), height(p.right[at])));
        }

        private int balance(int node) {
            Page p = page(node);
            int at = p.at(node), left = p.left[at], right = p.right[at];
            int lh = height(left), rh = height(right);
            if (lh > rh + 1) {
                Page q = page(left);
                int i = q.at(left);
                if (height(q.right[i]) > height(q.left[i])) p.left[at] = rotateLeft(left);
                return rotateRight(node);
            }
            if (rh > lh + 1) {
                Page q = page(right);
                int i = q.at(right);
                if (height(q.left[i]) > height(q.right[i])) p.right[at] = rotateRight(right);
                return rotateLeft(node);
            }
            p.height[at] = (byte) (1 + Math.max(lh, rh));
            return node;
        }

        private int rotateLeft(int node) {
            Page p = page(node);
            int at = p.at(node), promoted = p.right[at];
            Page q = page(promoted);
            int i = q.at(promoted);
            p.right[at] = q.left[i];
            q.left[i] = node;
            update(p, at);
            update(q, i);
            return promoted;
        }

        private int rotateRight(int node) {
            Page p = page(node);
            int at = p.at(node), promoted = p.left[at];
            Page q = page(promoted);
            int i = q.at(promoted);
            p.left[at] = q.right[i];
            q.right[i] = node;
            update(p, at);
            update(q, i);
            return promoted;
        }

        @Override
        public void close() {
            if (retained == 0) return;
            pages = null;
            root = first = free = -1;
            used = size = 0;
            long bytes = retained;
            retained = 0;
            lease.retire(part, bytes);
        }
    }

    private static final class ExactBase implements JointBlockComposition.Ground {
        private final FluvialReader reader;
        private final ErosionState state;
        private final AdaptiveLakeShore.OwnedBase base;
        private final Round6Contracts.Quantizer quantizer;
        private final int seaFloor;
        private final BlockSample sample = new BlockSample(), without = new BlockSample();
        private final Lease lease;
        private final SurveyCache surveyed;
        private final Ordered underlay, retainedJoins, dryUnderlay, allowances, removed;
        private final Pairs pending;

        @Override public Lease lease() { return lease; }

        ExactBase(StoredForm form, ErosionState state, AdaptiveLakeShore.OwnedBase base, Round6Contracts.Quantizer quantizer, Lease lease,
                  FluvialReader reader) {
            this.lease = lease;
            this.surveyed = new SurveyCache(lease);
            this.pending = new Pairs(lease, "safety-queue");
            this.removed = new Ordered(lease, "withdrawn-tops");
            this.underlay = new Ordered(lease, "underlay");
            this.retainedJoins = new Ordered(lease, "retained-joins");
            this.dryUnderlay = new Ordered(lease, "dry-underlay");
            this.allowances = new Ordered(lease, "allowances");
            this.reader = reader;
            this.state = state;
            this.base = base;
            this.quantizer = quantizer;
            this.seaFloor = quantizer.solidTopY(form.header.seaLevel);
            this.sample.pointDetail = true;
        }

        Surveyed survey(long key) {
            var cached = surveyed.get(key);
            if (cached != null) return cached;
            int x = BlockWindow.x(key), z = BlockWindow.z(key);
            double raw = base.height(x, z);
            if (!Double.isFinite(raw)) return null;
            reader.sample(x, z, raw, sample);
            if (!sample.owned) return null;
            var wet = wetKind(sample);
            int water = wet == WetKind.DRY ? NO_Y : quantizer.waterTopY(sample.water);
            var measured = new Surveyed(sample.height, quantizer.solidTopY(sample.height), water, wet,
                sample.geometrySegment, sample.lake, sample.landform == BlockSample.TERRACE);
            surveyed.put(key, measured);
            return measured;
        }

        Underlay surveyUnderlay(long key) {
            int x = BlockWindow.x(key), z = BlockWindow.z(key);
            reader.sampleForSpill(x, z, base.height(x, z), without, false);
            return new Underlay(quantizer.solidTopY(without.height), without.owned && !Double.isFinite(without.water));
        }

        @Override public double at(long key) {
            var column = survey(key);
            return column == null ? Double.NaN : underlay.get(key, column.solid());
        }

        @Override public boolean writeAllowed(long key) { return survey(key) != null; }

        boolean protectedLandAllows(int x, int z) {
            return protectedLandAllows(x, z, -1);
        }

        boolean oxbowLakeAllows(int x, int z, long key) {
            int lake = survey(key).lake();
            return lake >= 0 && protectedLandAllows(x, z, lake);
        }

        private boolean protectedLandAllows(int x, int z, int lake) {
            double u = (x - state.epochOriginX) / state.lattice.spacing;
            double v = (z - state.epochOriginZ) / state.lattice.spacing;
            int left = (int) Math.floor(u), right = (int) Math.ceil(u);
            int top = (int) Math.floor(v), bottom = (int) Math.ceil(v);
            if (left < 0 || right >= state.lattice.width || top < 0 || bottom >= state.lattice.height) return false;
            int protectedFlags = (lake < 0 ? NodeFlags.FIXED : NodeFlags.BASE) | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED;
            for (int row = top; row <= bottom; row++) {
                for (int col = left; col <= right; col++) {
                    int at = row * state.lattice.width + col;
                    if ((state.flags[at] & protectedFlags) != 0
                        || state.lakeId.get(at) >= 0 && state.lakeId.get(at) != lake
                        || state.minElevation != null && Float.isFinite(state.minElevation.get(at))) return false;
                }
            }
            return true;
        }

        private static Double height(LandformFacts.Tread profile, int node) {
            int low = 0, high = profile.size() - 1;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                if (profile.node(mid) == node) return profile.height(mid);
                if (profile.node(mid) < node) low = mid + 1;
                else high = mid - 1;
            }
            return null;
        }

        int treadTop(double riser, LandformFacts.Tread profile, int x, int z, Surveyed ground,
                     int piece, MaterialWitness witness) {
            double u = (x - state.epochOriginX) / state.lattice.spacing;
            double v = (z - state.epochOriginZ) / state.lattice.spacing;
            int left = (int) Math.floor(u), top = (int) Math.floor(v), width = state.lattice.width;
            if (left < 0 || left + 1 >= width || top < 0 || top + 1 >= state.lattice.height) {
                if (witness != null) witness.tread(profile.surface(), piece, x, z, ground.dryGround(), ground.solid(), NO_Y, "OUTSIDE");
                return NO_Y;
            }
            int node = top * width + left;
            Double h00 = height(profile, node), h10 = height(profile, node + 1);
            Double h01 = height(profile, node + width), h11 = height(profile, node + width + 1);
            double fu = u - left, fv = v - top;
            double a = h00 == null ? 0 : 1, b = h10 == null ? 0 : 1;
            double c = h01 == null ? 0 : 1, d = h11 == null ? 0 : 1;
            double w00 = (1 - fu) * (1 - fv), w10 = fu * (1 - fv), w01 = (1 - fu) * fv, w11 = fu * fv;
            double weight = a * w00 + b * w10 + c * w01 + d * w11;
            if (weight < 0.5) {
                if (witness != null) witness.tread(profile.surface(), piece, x, z, ground.dryGround(), ground.solid(), NO_Y, "WEIGHT");
                return NO_Y;
            }
            double tread = ((h00 == null ? 0 : h00 * w00) + (h10 == null ? 0 : h10 * w10)
                + (h01 == null ? 0 : h01 * w01) + (h11 == null ? 0 : h11 * w11)) / weight;
            int height = quantizer.solidTopY(tread);
            if (height < ground.solid()) {
                if (witness != null) witness.tread(profile.surface(), piece, x, z, ground.dryGround(), ground.solid(), height, "LOW");
                return NO_Y;
            }
            double gx = (b - a) * (1 - fv) + (d - c) * fv;
            double gz = (c - a) * (1 - fu) + (d - b) * fu;
            double blend = TerraceRiser.riser(weight, Math.hypot(gx, gz) / state.lattice.spacing, riser);
            return quantizer.solidTopY(TerraceDrainage.blend(ground.dryGround(), tread, blend));
        }

        long allowance(long key, MaterialWitness witness) {
            long x = Math.round((BlockWindow.x(key) - state.epochOriginX) / state.lattice.spacing);
            long z = Math.round((BlockWindow.z(key) - state.epochOriginZ) / state.lattice.spacing);
            long source = state.lattice.size;
            double volume = 0;
            if (state.supply != null && x >= 0 && x < state.lattice.width && z >= 0 && z < state.lattice.height) {
                int node = (int) (z * state.lattice.width + x);
                if (state.active(node) && state.lakeId.get(node) < 0 && state.supply.get(node) > 0) {
                    source = node;
                    volume = state.supply.get(node) * state.lattice.cellArea();
                }
            }
            if (!allowances.contains(source)) allowances.put(source, Double.doubleToRawLongBits(volume));
            if (witness != null) witness.source(BlockWindow.x(key), BlockWindow.z(key), source, volume);
            return source;
        }
    }
}
