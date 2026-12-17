package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.JointBlockComposition.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.JointBlockComposition.Phase.*;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

class JointBlockCompositionPackedTest {
    private record Flat(Lease lease) implements Ground {
        @Override public double at(long column) { return 1; }
        @Override public boolean writeAllowed(long column) { return true; }
    }

    @Test
    void jointSettlementPreservesOverwritesAndWithdrawsTheWholeTerrace() {
        var meter = new Meter();
        var ground = new Flat(meter);
        var cuts = List.of(new Cut(-6, -99, false), new Cut(-6, 0.5, true), new Cut(-6, -999, false),
            new Cut(-6, 0.25, true), new Cut(-5, -2, false), new Cut(-5, 2, true),
            new Cut(Long.MAX_VALUE, -0.0, false), new Cut(Long.MAX_VALUE, 0.0, false),
            new Cut(-4, 0.2, false), new Cut(Long.MIN_VALUE, 0.75, false));
        var allowances = List.of(new Allowance(12, -0.0), new Allowance(9, 1), new Allowance(3, 0.8));
        var groups = List.of(
            new Group(TERRACE, 5, List.of(new Lift(4, 9, 1.2), new Lift(-4, 9, 1.5))),
            new Group(DEPOSIT, 42, List.of(new Lift(-4, 9, 1.1), new Lift(-4, 3, 1.2))),
            new Group(TERRACE, 4, List.of(new Lift(5, 9, 1.5), new Lift(-4, 9, 2.3),
                new Lift(3, 9, 1.25), new Lift(-4, 3, 1.8))),
            new Group(SAFETY, 99, List.of(new Lift(-4, 9, 0.9), new Lift(-4, 3, 0.6),
                new Lift(-4, 3, 0.3), new Lift(-4, 9, 0.5))));
        int[] gates = {0};
        try (Plan plan = compile(ground, cuts, allowances, groups, candidate -> {
            gates[0]++;
            assertEquals(candidate.bytes(), meter.live);
            assertIterableEquals(List.of(Long.MIN_VALUE, -6L, -4L, 4L, Long.MAX_VALUE), candidate.changes().keySet());
            assertEquals(1, candidate.withdrawals().size());
            assertThrows(UnsupportedOperationException.class, () -> candidate.changes().put(4L, 2.0));
        }, SolveControl.NONE)) {
            assertEquals(1, gates[0]);
            assertEquals(3, meter.allocations);
            assertEquals(1024 + 2 * (wide(14) + wide(8)) + 3 * wide(3) + 6 * wide(3) + Lease.array(3), plan.bytes());
            assertEquals(plan.bytes() + 112 + Lease.array(14) + 2 * wide(4) + 2 * wide(3), meter.peak);
            assertEquals(0.75, plan.at(Long.MIN_VALUE, ground));
            assertEquals(0.25, plan.at(-6, ground));
            assertEquals(1, plan.at(-5, ground));
            assertEquals(1.5, plan.at(-4, ground));
            assertEquals(1, plan.at(3, ground));
            assertEquals(1.2, plan.at(4, ground));
            assertEquals(1, plan.at(5, ground));
            raw(0x8000000000000000L, plan.at(Long.MAX_VALUE, ground));
            // Legacy sequence of binary64 subtractions. Summing deltas before debiting changes the low bits.
            assertEquals(3, plan.debits().size());
            debit(plan.debits().get(0), 3, 0x3fe6666666666666L, 0x3fb99999999999a4L);
            debit(plan.debits().get(1), 9, 0x3fe999999999999aL, 0x3fc9999999999998L);
            debit(plan.debits().get(2), 12, 0, 0x8000000000000000L);
            Shortfall failure = plan.withdrawals().getFirst();
            assertEquals(TERRACE, failure.phase());
            assertEquals(4, failure.group());
            assertEquals(-4, failure.column());
            assertEquals(3, failure.allowance());
            raw(0x3fe3333333333334L, failure.required());
            raw(0x3fb99999999999a4L, failure.remaining());
            raw(0x3ff0ccccccccccccL, failure.missing());
        }
        meter.empty();
    }

    @Test
    void mixedFailuresRestoreBothSidesAndSumDeficitsInParcelOrder() {
        var ground = new Flat(Lease.none());
        var funds = List.of(new Allowance(2, 0), new Allowance(0, 0), new Allowance(4, 5), new Allowance(1, 0));
        var groups = List.of(
            new Group(TERRACE, 0, List.of(new Lift(-7, 4, 3.5), new Lift(-6, 0, 2))),
            new Group(DEPOSIT, 2, List.of(new Lift(-7, 4, 2.5))),
            new Group(DEPOSIT, 1, List.of(new Lift(8, 0, 3), new Lift(7, 1, 3),
                new Lift(-5, 2, 0x1.0p54), new Lift(-7, 4, 2))));
        try (Plan plan = compile(ground, List.of(), funds, groups, candidate -> {}, SolveControl.NONE)) {
            assertEquals(Map.of(-7L, 2.5), plan.changes());
            assertEquals(new Debit(4, 1.5, 3.5), plan.debits().getLast());
            assertEquals(List.of(
                new Shortfall(DEPOSIT, 1, -5, 2, 0x1.0p54, 0, 0x1.0000000000001p54),
                new Shortfall(TERRACE, 0, -6, 0, 1, 0, 1)), plan.withdrawals());
        }
    }

    @Test
    void originalFloorAndActiveNoOpSurviveLaterProposalsAndSafetyRefusal() {
        var meter = new Meter();
        var ground = new Flat(meter);
        var first = new Group(SAFETY, 1, List.of(new Lift(-1, 0, 4)));
        var second = new Group(SAFETY, 2, List.of(new Lift(-1, 0, 6)));
        var funds = List.of(new Allowance(0, 10));
        Gate unreachable = candidate -> fail("invalid transaction reached Gate");
        assertThrows(IllegalStateException.class, () -> compile(ground, List.of(), funds,
            List.of(second, first), unreachable, SolveControl.NONE));
        meter.empty();
        assertThrows(IllegalArgumentException.class, () -> compile(ground,
            List.of(new Cut(-1, -2, false), new Cut(-1, 1, true)), funds, List.of(first), unreachable, SolveControl.NONE));
        meter.empty();
        Underfunded failure = assertThrows(Underfunded.class, () -> compile(ground, List.of(),
            List.of(new Allowance(0, 2)), List.of(first), unreachable, SolveControl.NONE));
        assertEquals(new Shortfall(SAFETY, 1, -1, 0, 3, 2, 1), failure.shortfall);
        meter.empty();
    }

    @Test
    void isolatedSafetyShortfallsDeferTerraceKeysAndLeases() {
        int[] reads = {0};
        var groups = new ArrayList<Group>();
        for (int i = 0; i < 32; i++) {
            groups.add(new Group(TERRACE, i, countedLifts(reads, 1000 + i, 1)));
        }
        groups.add(new Group(TERRACE, 32, countedLifts(reads, 1, 257)));
        var funds = List.of(new Allowance(0, 0), new Allowance(1, 1024));
        var repairs = new ArrayList<Lift>();
        for (int i = 5; i > 0; i--) repairs.add(new Lift(-12L * i, 0, 2));
        repairs.add(new Lift(-1, 1, 2));
        // The one funded repair stays in the final transaction. Each refusal drops
        // exactly one isolated column, as retaining its certified join would do.
        for (int n = 6; n > 1; n--) {
            var meter = new Meter();
            groups.add(new Group(SAFETY, 0, List.copyOf(repairs)));
            var refusal = assertThrows(Underfunded.class, () -> compile(new Flat(meter), List.of(), funds, groups,
                candidate -> fail("incomplete repair reached gate"), SolveControl.NONE));
            assertEquals(new Shortfall(SAFETY, 0, repairs.getFirst().column(), 0, 1, 0, n - 1), refusal.shortfall);
            assertEquals(0, reads[0]);
            assertEquals(2, meter.allocations);
            long plan = 1024 + 2 * wide(n) + 3 * wide(2);
            long work = 112 + Lease.array(n) + wide(0) + wide(n) + 2 * wide(2);
            assertEquals(plan + work, meter.peak);
            meter.empty();
            groups.removeLast();
            repairs.removeFirst();
        }
        groups.add(new Group(SAFETY, 0, List.copyOf(repairs)));
        var meter = new Meter();
        try (var plan = compile(new Flat(meter), List.of(), funds, groups, candidate -> {
            assertEquals(candidate.bytes(), meter.live);
            assertEquals(290, candidate.changes().size());
        }, SolveControl.NONE)) {
            assertEquals(4, meter.allocations);
            assertEquals(new Debit(1, 290, 734), plan.debits().getLast());
            assertTrue(plan.withdrawals().isEmpty());
            assertTrue(reads[0] >= 289);
            assertTrue(meter.peak <= nativeBytes(0, 290, 2, groups.size(), 33, 289));
        }
        meter.empty();
    }

    private static List<Lift> countedLifts(int[] reads, int start, int count) {
        return new AbstractList<>() {
            @Override public int size() { return count; }
            @Override public Lift get(int index) {
                java.util.Objects.checkIndex(index, count);
                reads[0]++;
                return new Lift(start + count - index - 1, 1, 2);
            }
        };
    }

    @Test
    void deferredWorkspaceAndPlanRefusalsRetireOnlyAdmittedBuffers() {
        var funds = List.of(new Allowance(0, 8));
        var groups = List.of(new Group(SAFETY, 0, List.of(new Lift(-1, 0, 2))),
            new Group(TERRACE, 1, List.of(new Lift(-3, 0, 3), new Lift(7, 0, 4))));
        for (String part : List.of("JOINT_WORK", "JOINT_PLAN")) {
            var meter = new Meter();
            meter.refuse = part;
            meter.refuseAfter = 2;
            var refusal = assertThrows(IllegalStateException.class, () -> compile(new Flat(meter), List.of(), funds,
                groups, candidate -> fail("refused transaction reached gate"), SolveControl.NONE));
            assertEquals("refused", refusal.getMessage());
            assertEquals(part.equals("JOINT_WORK") ? 2 : 3, meter.allocations);
            meter.empty();
        }
    }

    @Test
    void packedSettlementMatchesLegacyTreeMapsAcrossSharedColumns() {
        var cuts = List.of(new Cut(-6, -8, false), new Cut(-6, 1, true), new Cut(-6, -12, false),
            new Cut(-1, 0, false), new Cut(Long.MAX_VALUE, -0.0, false), new Cut(Long.MIN_VALUE, 0.5, false));
        var funds = List.of(new Allowance(4, 0.8), new Allowance(8, 2.5), new Allowance(0, 10), new Allowance(9, -0.0));
        var first = new Group(SAFETY, 1, List.of(new Lift(-1, 4, 0.3), new Lift(-1, 4, 0.2), new Lift(10, 8, 1.5)));
        var second = new Group(SAFETY, 2, List.of(new Lift(-1, 4, 0.55)));
        var deposit = new Group(DEPOSIT, 1, List.of(new Lift(-1, 0, 1.625), new Lift(-4, 8, 2.2),
            new Lift(-4, 8, 1.8), new Lift(-4, 8, 1.8)));
        var unfunded = new Group(TERRACE, 2, List.of(new Lift(-1, 4, 2.9), new Lift(-2, 8, 4), new Lift(8, 0, 2)));
        var funded = new Group(TERRACE, 3, List.of(new Lift(-1, 0, 2), new Lift(-2, 0, 2.25), new Lift(7, 0, 3)));
        for (var groups : List.of(List.of(funded, second, unfunded, deposit, first),
                List.of(deposit, first, unfunded, funded), List.of(first, deposit, unfunded, funded))) {
            var old = new Trace(0);
            var expected = legacy(old, cuts, funds, groups, ignored -> old.events.add("gate"), old);
            var current = new Trace(0);
            try (var plan = compile(current, cuts, funds, groups, candidate -> {
                current.events.add("gate");
                assertIterableEquals(expected.changes.entrySet(), candidate.changes().entrySet());
                assertEquals(expected.debits, candidate.debits());
                assertEquals(expected.withdrawals, candidate.withdrawals());
            }, current)) {
                assertEquals(old.events, current.events);
                assertEquals(expected.changes, plan.changes());
                expected.changes.forEach((key, value) -> raw(Double.doubleToRawLongBits(value), plan.at(key, current)));
                assertEquals(1, plan.withdrawals().size());
            }
            current.meter.empty();
        }
    }

    @Test
    void firstExceptionAndCancellationMatchLegacyTreeMapsBeforeOptionalWork() {
        var safety = new Group(SAFETY, 1, List.of(new Lift(-1, 0, 2)));
        var unknown = new Group(TERRACE, 2, List.of(new Lift(3, 99, 4)));
        var invalidSafety = new Group(SAFETY, 1, List.of(new Lift(-1, 0, 2), new Lift(5, 99, 3)));
        var empty = List.of(new Allowance(0, 0));
        var funded = List.of(new Allowance(0, 4));
        sameFailure(List.of(), empty, List.of(unknown, safety, unknown), 0);
        sameFailure(List.of(), empty, List.of(unknown, safety), 0);
        sameFailure(List.of(), empty, List.of(unknown, invalidSafety), 0);
        sameFailure(List.of(), funded, List.of(unknown, safety), 0);
        sameFailure(List.of(), funded, List.of(unknown, safety), 3);
        sameFailure(List.of(new Cut(3, 2, true)), funded,
            List.of(safety, new Group(TERRACE, 1, List.of(new Lift(3, 0, 3)))), 0);
        sameFailure(List.of(new Cut(2, Double.NaN, true)), List.of(new Allowance(-1, 0)),
            List.of(unknown, safety, unknown), 0);
    }

    private static void sameFailure(List<Cut> cuts, List<Allowance> funds, List<Group> groups, int cancelAt) {
        var old = new Trace(cancelAt);
        var expected = assertThrows(RuntimeException.class, () -> legacy(old, cuts, funds, groups,
            ignored -> fail("legacy invalid transaction reached gate"), old));
        var current = new Trace(cancelAt);
        var actual = assertThrows(RuntimeException.class, () -> compile(current, cuts, funds, groups,
            ignored -> fail("invalid transaction reached gate"), current));
        assertEquals(expected.getClass(), actual.getClass());
        assertEquals(expected.getMessage(), actual.getMessage());
        if (expected instanceof Underfunded e) assertEquals(e.shortfall, ((Underfunded) actual).shortfall);
        assertEquals(old.events, current.events);
        current.meter.empty();
    }

    private static final class Trace implements Ground, SolveControl {
        final Meter meter = new Meter();
        final List<String> events = new ArrayList<>();
        final int cancelAt;
        int checks;

        Trace(int cancelAt) { this.cancelAt = cancelAt; }
        @Override public Lease lease() { return meter; }
        @Override public double at(long column) {
            events.add("read " + column);
            return 1 + (column & 3) * 0.0625;
        }
        @Override public boolean writeAllowed(long column) {
            events.add("check " + column);
            return true;
        }
        @Override public boolean cancelled() {
            events.add("cancel");
            return ++checks == cancelAt;
        }
        @Override public void progress(String stage, double fraction) {}
    }

    @Test
    void pagedCutsChargeUnusedCapacityAndDirectoryOverlapAndCanBeReplayed() {
        var meter = new Meter();
        int page = 1 << 14;
        long pageBytes = 64 + 2 * wide(page) + Lease.array(page);
        try (var cuts = new Cuts(meter)) {
            for (int i = 0; i < page; i++) cuts.add(new Cut(-i, 0.5, false));
            assertEquals(80 + wide(1) + pageBytes, cuts.bytes());
            cuts.add(new Cut(-page, -0.0, true));
            assertEquals(80 + wide(2) + 2 * pageBytes, cuts.bytes());
            assertEquals(cuts.bytes() + wide(1), meter.peak);
            assertEquals(cuts.bytes(), meter.live);
            assertEquals(3, meter.allocations);
            var ground = new Flat(meter);
            for (int attempt = 0; attempt < 2; attempt++) {
                Plan plan = compile(ground, cuts, List.of(), List.of(), candidate -> {
                    assertEquals(cuts.bytes() + candidate.bytes(), meter.live);
                }, SolveControl.NONE);
                var view = plan.changes();
                try (plan) {
                    assertEquals(page + 1, view.size());
                    raw(0x8000000000000000L, view.get((long) -page));
                    assertEquals(0.5, plan.at(1 - page, ground));
                }
                plan.close();
                assertEquals(0, plan.bytes());
                assertThrows(IllegalStateException.class, view::size);
                assertEquals(cuts.bytes(), meter.live);
            }
            assertEquals(7, meter.allocations);
        }
        meter.empty();
    }

    @Test
    void scratchRefusalGateFailureAndCancellationRetireOnlyAdmittedTables() {
        var meter = new Meter();
        var ground = new Flat(meter);
        meter.refuse = "JOINT_WORK";
        assertThrows(IllegalStateException.class, () -> compile(ground, List.of(), List.of(), List.of(),
            candidate -> fail("refused transaction reached Gate"), SolveControl.NONE));
        assertEquals(1, meter.allocations);
        meter.empty();
        meter.refuse = null;
        assertThrows(IllegalArgumentException.class, () -> compile(ground, List.of(), List.of(), List.of(),
            candidate -> { throw new IllegalArgumentException(); }, SolveControl.NONE));
        meter.empty();
        boolean[] verified = {false};
        var control = new SolveControl() {
            @Override public boolean cancelled() { return verified[0]; }
            @Override public void progress(String stage, double fraction) {}
        };
        assertThrows(CancellationException.class, () -> compile(ground, List.of(new Cut(1, 0, true)),
            List.of(), List.of(), candidate -> verified[0] = true, control));
        assertTrue(verified[0]);
        meter.empty();
    }

    // Independent 4762d9fa TreeMap solver. Only the input and result value records
    // are shared with the packed implementation. No packed ordering or ledger helpers.
    private record LegacyPlan(NavigableMap<Long, Double> changes, List<Debit> debits, List<Shortfall> withdrawals) {}

    private static LegacyPlan legacy(Ground base, List<Cut> cuts, List<Allowance> allowances, List<Group> groups,
                                     Consumer<LegacyPlan> gate, SolveControl control) {
        var groupOrder = Comparator.comparing(Group::phase).thenComparingLong(Group::id);
        var lower = new TreeMap<Long, Double>();
        var active = new TreeMap<Long, Double>();
        int n = 0;
        for (Cut cut : cuts) {
            if ((n++ & 8191) == 0) control.check();
            legacyEdit(base, cut.column(), cut.target());
            double raw = base.at(cut.column());
            if (!Double.isFinite(raw)) throw new IllegalArgumentException("Unknown lower envelope base");
            if (cut.activeBed()) active.merge(cut.column(), Math.min(raw, cut.target()), Math::min);
            else if (cut.target() < raw) lower.merge(cut.column(), cut.target(), Math::min);
        }
        // A dry historic groove has no authority over a resolved active bed.
        active.forEach((column, height) -> {
            if (height < base.at(column)) lower.put(column, height);
            else lower.remove(column);
        });

        var remaining = new TreeMap<Long, Double>();
        for (Allowance allowance : allowances) {
            if (allowance.id() < 0 || !Double.isFinite(allowance.available()) || allowance.available() < 0
                    || remaining.putIfAbsent(allowance.id(), allowance.available()) != null) {
                throw new IllegalArgumentException("Invalid or duplicate parcel " + allowance.id());
            }
        }
        var ordered = new ArrayList<>(groups);
        ordered.sort(groupOrder);
        for (int i = 0; i < ordered.size(); i++) {
            if (ordered.get(i).id() < 0 || (i > 0 && groupOrder.compare(ordered.get(i - 1), ordered.get(i)) == 0)) {
                throw new IllegalArgumentException("Invalid or duplicate block proposal");
            }
        }

        var changes = new TreeMap<>(lower);
        var withdrawals = new ArrayList<Shortfall>();
        for (Group group : ordered) {
            control.check();
            Shortfall failed = legacyApply(group, base, lower, active, changes, remaining, control);
            if (failed == null) continue;
            if (group.phase() == Phase.SAFETY) throw new Underfunded(failed);
            withdrawals.add(failed);
        }
        var debits = new ArrayList<Debit>(remaining.size());
        for (Allowance allowance : allowances) {
            double returned = remaining.get(allowance.id());
            debits.add(new Debit(allowance.id(), allowance.available() - returned, returned));
        }
        debits.sort(Comparator.comparingLong(Debit::allowance));
        var plan = new LegacyPlan(changes, debits, withdrawals);
        gate.accept(plan);
        control.check();
        return plan;
    }

    private static Shortfall legacyApply(Group group, Ground base, NavigableMap<Long, Double> lower,
                                         NavigableMap<Long, Double> active,
                                         NavigableMap<Long, Double> changes, NavigableMap<Long, Double> remaining,
                                         SolveControl control) {
        var lifts = new ArrayList<>(group.lifts());
        lifts.sort(Comparator.comparingLong(Lift::column).thenComparingLong(Lift::allowance)
            .thenComparingDouble(Lift::target));
        var localHeight = new TreeMap<Long, Double>();
        var localRemaining = new TreeMap<Long, Double>();
        Lift firstUnfunded = null;
        double firstNeed = 0, firstRoom = 0;
        for (int i = 0; i < lifts.size(); i++) {
            if ((i & 8191) == 0) control.check();
            Lift lift = lifts.get(i);
            legacyEdit(base, lift.column(), lift.target());
            Double global = remaining.get(lift.allowance());
            if (global == null) throw new IllegalArgumentException("Unreserved parcel " + lift.allowance());
            double current = legacyHeight(changes, lift.column(), base);
            double before = localHeight.getOrDefault(lift.column(), current);
            if (!Double.isFinite(before)) throw new IllegalArgumentException("Unknown lift base");
            double needed = lift.target() - before;
            if (needed <= 0) continue;
            if (active.containsKey(lift.column())) throw new IllegalArgumentException("Raise conflicts with active bed");
            if (group.phase() == Phase.SAFETY && lift.target() - legacyHeight(lower, lift.column(), base) > 4) {
                throw new IllegalStateException("Stitched lift exceeds four blocks at column " + lift.column());
            }
            double room = localRemaining.getOrDefault(lift.allowance(), global);
            if (needed > room && firstUnfunded == null) {
                firstUnfunded = lift;
                firstNeed = needed;
                firstRoom = room;
            }
            localHeight.put(lift.column(), lift.target());
            localRemaining.put(lift.allowance(), room - needed);
        }
        if (firstUnfunded != null) {
            double missing = 0;
            for (double room : localRemaining.values()) missing += Math.max(0, -room);
            return new Shortfall(group.phase(), group.id(), firstUnfunded.column(), firstUnfunded.allowance(),
                firstNeed, firstRoom, missing);
        }
        changes.putAll(localHeight);
        remaining.putAll(localRemaining);
        return null;
    }

    private static double legacyHeight(NavigableMap<Long, Double> changes, long column, Ground base) {
        Double value = changes.get(column);
        return value == null ? base.at(column) : value;
    }

    private static void legacyEdit(Ground base, long column, double target) {
        if (!Double.isFinite(target) || !base.writeAllowed(column)) {
            throw new IllegalArgumentException("Unowned or non-finite block edit");
        }
    }

    private static void raw(long expected, double value) {
        assertEquals(expected, Double.doubleToRawLongBits(value));
    }

    private static void debit(Debit debit, long id, long spent, long returned) {
        assertEquals(id, debit.allowance());
        raw(spent, debit.spent());
        raw(returned, debit.returned());
    }

    private static long wide(int n) { return Lease.array(8L * n); }

    private static final class Meter implements Lease {
        final Map<String, Long> parts = new HashMap<>();
        String refuse, reserved;
        long pending, live, peak;
        int allocations, refuseAfter;

        @Override public void reserveRequired(String part, long bytes) {
            assertNull(reserved);
            assertTrue(bytes > 0);
            if (part.equals(refuse) && allocations >= refuseAfter) throw new IllegalStateException("refused");
            reserved = part;
            pending = bytes;
            peak = Math.max(peak, live + bytes);
        }

        @Override public void allocated(String part, long bytes) {
            assertEquals(reserved, part);
            assertEquals(pending, bytes);
            reserved = null;
            allocations++;
            live += bytes;
            parts.merge(part, bytes, Long::sum);
        }

        @Override public void retire(String part, long bytes) {
            long before = parts.getOrDefault(part, 0L);
            assertTrue(bytes > 0 && before >= bytes, part);
            parts.put(part, before - bytes);
            live -= bytes;
        }

        void empty() {
            assertNull(reserved);
            assertEquals(0, live);
        }
    }
}
