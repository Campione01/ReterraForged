package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Stage.*;

class EpochBalanceLiteralTest {
    private static final Round6Contracts.EpochKey START = new Round6Contracts.EpochKey("port", 15, 0);
    private static final Round6Contracts.EpochKey NEXT = new Round6Contracts.EpochKey("port", 15, 1);
    private static final int DONOR = 15, EAST = 16, NORTH = 9, OUTLET = 3;
    private final Lattice lattice = new Lattice(6, 5, 1);
    private final ErosionState state = terrain();
    private final FlowRouting routing = new FlowRouting(lattice);
    private final EpochDrainage flow = new EpochDrainage(state, routing);
    private final SedimentTransport.Report sediment = new SedimentTransport.Report();
    private final ErosionParameters parameters = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15").build();
    private final EpochTransaction proposal = new EpochTransaction(state, flow, parameters, SolveControl.NONE, null);

    @Test
    void incompleteSnapshotDropsBorrowedLayersWithoutRestoringPartialData() {
        state.lastDrop.set(DONOR, -0.0f);
        var before = state.z.clone();
        long empty = proposal.retainedRollbackBytes();
        // Fail at the report read after all layers have been captured, before the mask opens.
        assertThrows(NullPointerException.class, () -> proposal.begin(NEXT, null, true));
        assertEquals(empty, proposal.retainedRollbackBytes());
        assertArrayEquals(before, state.z);
        assertEquals(0x80000000, Float.floatToRawIntBits(state.lastDrop.get(DONOR)));
        proposal.begin(NEXT, sediment, true);
        state.z[DONOR] = -100;
        proposal.rollback();
        assertArrayEquals(before, state.z);
    }

    @Test
    void abortedSettlementCannotPublishThePendingDryHead() throws ReflectiveOperationException {
        var gate = new Q4PlacementGate() {
            @Override public Round6Contracts.Quantizer quantizer() { throw new AssertionError(); }
            @Override public float dryHeadGround(double water) { throw new AssertionError(); }
            @Override public Result verify(TerraceDrainage.BlockBase base, Trial trial, SolveControl control) { throw new AssertionError(); }
        };
        state.q4Placement = new HydrologyInput.Q4Placement(gate, new TerraceDrainage.BlockBase(0, 0, (x, z) -> 0f));
        var transport = new SedimentTransport(lattice);
        var settlement = new EpochSettlement(state, routing, parameters, flow, proposal, transport, null);
        var heads = EpochSettlement.class.getDeclaredField("heads");
        heads.setAccessible(true);
        var field = EpochDryLakeHeads.class.getDeclaredField("pending");
        field.setAccessible(true);
        var pending = field.get(heads.get(settlement));
        // The same settlement boundary is used with list and paged receipt storage.
        var add = pending instanceof java.util.List<?> ? java.util.List.class.getMethod("add", Object.class)
            : pending.getClass().getDeclaredMethod("add", Q4PlacementGate.Admission.class);
        var retained = pending instanceof java.util.List<?> ? java.util.List.class.getMethod("size")
            : pending.getClass().getDeclaredMethod("bytes");
        var published = new java.util.ArrayList<Q4PlacementGate.Admission>();
        var committed = admission(1);
        add.invoke(pending, committed);
        settlement.afterCommit(published);
        long empty = ((Number) retained.invoke(pending)).longValue();

        var account = HeapReservations.shared();
        var denied = account.refusal(0, 8192, 0, account.snapshot());
        try (var serial = new RowParallel(1)) {
            for (var fault : new RuntimeException[]{denied, new CancellationException("after settlement")}) {
                proposal.begin(NEXT, sediment, false);
                proposal.stage(TRANSPORT);
                var rings = new LateralPlanation.RingOffers(java.util.List.of(), bytes -> {}, 0);
                var trial = transport.transportTrial(state, routing, parameters, serial, rings, null);
                proposal.stage(SETTLEMENT);
                add.invoke(pending, admission(2));
                settlement.settle(new EpochSettlement.Work(trial, rings), sediment, new StageTimer());
                assertTrue(((Number) retained.invoke(pending)).longValue() > empty);
                state.z[DONOR] = -100;
                var thrown = assertThrows(RuntimeException.class, () -> {
                    try {
                        proposal.stage(SLOPE_RELAXATION);
                        throw fault;
                    } catch (RuntimeException failure) {
                        throw ErosionSolver.abortEpoch(proposal, settlement, failure, 1, INCISION);
                    }
                });
                if (fault == denied) assertSame(denied, thrown);
                else {
                    var cancelled = assertInstanceOf(ErosionSolver.EpochCancelled.class, thrown);
                    assertSame(fault, cancelled.getCause());
                    assertEquals(SLOPE_RELAXATION, cancelled.stage);
                }
                assertEquals(10f, state.z[DONOR]);
                assertEquals(empty, ((Number) retained.invoke(pending)).longValue());
                if (!(pending instanceof java.util.List<?>)) {
                    var rows = pending.getClass().getDeclaredField("rows");
                    rows.setAccessible(true);
                    for (var row : (Object[]) rows.get(pending)) assertNull(row);
                }
                settlement.afterCommit(published);
                assertEquals(1, published.size());
                assertSame(committed, published.getFirst());
            }
        }
    }

    private static Q4PlacementGate.Admission admission(int epoch) {
        var inlet = new Q4PlacementGate.Column(31, 32);
        var paid = new Q4PlacementGate.Column(32, 32);
        var wet = new Q4PlacementGate.Column(33, 32);
        var outlet = new Q4PlacementGate.Column(34, 32);
        var frame = new Q4PlacementGate.Frame(31, 32, 4, 1, new float[4], new float[4], new float[4], new float[4], new float[4]);
        return new Q4PlacementGate.Admission(epoch, 1, inlet, paid, wet, outlet, 1, 1, 1, 21, 1, 0, 0,
            java.util.Set.of(paid), frame, java.util.Set.of(wet), java.util.Map.of(), java.util.Set.of(inlet, paid), 1);
    }

    @Test
    void committedDrainageNeedsNoPendingStorage() {
        var mask = new EpochWriteMask();
        mask.admitDrainage(57_000);
        mask.begin(57_505);
        mask.admitDrainage(57_000);
        assertTrue(mask.containsProposed(57_000));
        assertEquals(0L, mask.pendingDrainageBytes());
        mask.admitDrainage(7);
        mask.admitDrainage(57_504);
        assertEquals(256L, mask.pendingDrainageBytes());
        assertTrue(mask.containsProposed(57_504));
        assertFalse(mask.containsProposed(56_480));
        mask.commit();
        assertTrue(mask.containsCommitted(57_000));
        assertTrue(mask.containsCommitted(7));
        assertTrue(mask.containsCommitted(57_504));
        mask.begin(57_505);
        mask.admitDrainage(57_503);
        mask.endEpoch();
        assertFalse(mask.containsCommitted(57_503));
        mask.finish(new int[0]);
        assertEquals(0L, mask.pendingDrainageBytes());
    }

    @Test
    void drainageCommitsOnlyWithTheEpochAndNeverLeaksFromACancelledProposal() {
        var mask = new EpochWriteMask();
        state.epochWriteMask = mask;
        state.admitDrainageWrite(NORTH);
        assertTrue(mask.containsCommitted(NORTH));

        proposal.begin(NEXT, sediment, false);
        state.admitDrainageWrite(DONOR);
        assertFalse(mask.containsCommitted(DONOR));
        assertTrue(mask.containsProposed(DONOR));
        proposal.stage(VALIDATION);
        proposal.commit();
        assertTrue(mask.containsCommitted(DONOR));
        assertFalse(mask.containsCommittedLand(DONOR));

        var control = new SolveControl() {
            boolean cancel;
            @Override public boolean cancelled() { return cancel; }
            @Override public void progress(String stage, double fraction) { }
        };
        var second = new EpochTransaction(state, flow, parameters, control, null);
        var key = new Round6Contracts.EpochKey("port", 15, 2);
        second.begin(key, sediment, false);
        state.admitDrainageWrite(DONOR);
        state.admitDrainageWrite(EAST);
        second.stage(VALIDATION);
        control.cancel = true;
        assertThrows(CancellationException.class, second::commit);
        second.rollback();
        assertFalse(mask.containsProposed(EAST));
        assertFalse(mask.containsCommitted(EAST));
        assertTrue(mask.containsCommitted(DONOR));
        assertTrue(mask.containsCommitted(NORTH));

        control.cancel = false;
        second.begin(key, sediment, false);
        second.stage(VALIDATION);
        second.commit();
        assertFalse(mask.containsCommitted(EAST));
        state.admitDrainageWrite(EAST);
        assertTrue(mask.containsCommitted(EAST));
    }

    @Test
    void rollbackRestoresTheProjectedEdgeAndItsLoadBeforeAndAfterRebuild() {
        try (var workers = new RowParallel(1)) {
            var timer = new StageTimer();
            flow.rebuild(START, workers, SolveControl.NONE, timer, 1.0);
            assertEquals(NORTH, flow.receiver(DONOR));
            var source = new Channel();
            var domain = new Domain(new Bounds(28, 0, 40, 4), new Profile(128, 32, 4), source, 64);
            var snapshot = new AdaptiveDrainage(domain, SolveControl.NONE).solveBase(START);
            flow.applyAdaptive(snapshot, source, workers, SolveControl.NONE, timer);
            var ports = routing.materialPorts;
            assertEquals(1, ports.changed());
            assertEquals(EAST, flow.receiver(DONOR));
            var receivers = routing.receiver.clone();
            var directions = routing.direction.clone();
            var area = routing.area.clone();
            var stack = Arrays.copyOf(routing.stack, routing.stackSize);
            var changes = flow.changes();
            for (boolean rebuild : new boolean[]{false, true}) {
                if (rebuild) ports.transfer(DONOR, EAST, 0.125);
                var transfers = ports.transfers();
                proposal.begin(NEXT, sediment, false);
                proposal.stage(TRANSPORT);
                ports.transfer(DONOR, EAST, 2.0);
                if (rebuild) {
                    proposal.stage(FLOW);
                    flow.rebuild(NEXT, workers, SolveControl.NONE, timer, 1.0);
                    assertNull(routing.materialPorts);
                    assertEquals(NORTH, flow.receiver(DONOR));
                }
                proposal.rollback();
                assertSame(ports, routing.materialPorts);
                assertEquals(transfers, ports.transfers());
                assertEquals(START, flow.key());
                assertEquals(changes, flow.changes());
                assertArrayEquals(receivers, routing.receiver);
                assertArrayEquals(directions, routing.direction);
                assertArrayEquals(area, routing.area);
                assertArrayEquals(stack, Arrays.copyOf(routing.stack, routing.stackSize));
                assertEquals(2.0, flow.geometricArea(EAST));
            }
        }
    }

    @Test
    void locallyClosedTransportAndSlopeCannotHideLostOrDuplicatedCarry() {
        try (var workers = new RowParallel(1)) {
            flow.rebuild(START, workers, SolveControl.NONE, new StageTimer(), 1.0);
            state.supply.set(DONOR, 2f);
            state.alluvium[DONOR] = 1f;
            for (float fault : new float[]{-0.25f, 0.25f, 0f}) {
                proposal.begin(NEXT, sediment, false);
                state.z[DONOR] -= 1f;
                state.alluvium[DONOR] = 0f;
                state.supply.add(DONOR, 1f);
                proposal.stage(TRANSPORT);
                sediment.released += 3;
                sediment.exported += 2.5;
                sediment.seaShoal += 0.5;
                sediment.unresolvedCarried += 0.5;
                state.seaFill.set(OUTLET, state.seaFill.get(OUTLET) + 0.5f);
                state.supply.set(DONOR, 0.5f);
                proposal.stage(SETTLEMENT);
                proposal.stage(SLOPE_RELAXATION);
                proposal.beginOptionalShape();
                state.z[DONOR] -= 0.5f;
                state.supply.add(DONOR, 0.5f);
                state.endOptionalShape();
                proposal.captureGround();
                proposal.putLayers(EAST, 5f, 0.75f);
                proposal.adjustMobile(NORTH, 0.25);
                assertEquals(0.0, proposal.pairedResidual());
                proposal.stage(FLOW);
                flow.rebuild(NEXT, workers, SolveControl.NONE, new StageTimer(), 1.0);
                proposal.stage(VALIDATION);
                assertEquals(0.0, proposal.transportResidual(sediment));
                state.supply.add(DONOR, fault);
                proposal.validate(new double[2], workers, null, 1.0);
                if (fault == 0f) {
                    proposal.commit();
                    assertEquals(1f, state.supply.get(DONOR));
                } else {
                    var failure = assertThrows(IllegalStateException.class, proposal::commit);
                    assertTrue(failure.getMessage().contains("epoch material balance"));
                    proposal.rollback();
                    assertEquals(2f, state.supply.get(DONOR));
                    assertEquals(0f, state.seaFill.get(OUTLET));
                    assertEquals(1f, state.alluvium[EAST]);
                }
            }
        }
    }

    @Test
    void lateCutReceiptMustMatchActualClosingSupply() {
        proposal.begin(NEXT, sediment, false);
        proposal.stage(VALIDATION);
        proposal.ledger().transfer(Round6Contracts.MaterialTransfer.COVER_TO_MOBILE, EAST, EAST, 0.25);
        assertThrows(IllegalStateException.class, proposal::commit);
        state.supply.set(EAST, 0.25f);
        proposal.commit();
    }

    private ErosionState terrain() {
        var z = new float[lattice.size];
        var driver = new float[lattice.size];
        var land = new byte[lattice.size];
        Arrays.fill(driver, 1f);
        land[DONOR] = land[EAST] = land[NORTH] = 1;
        z[DONOR] = 10f;
        z[EAST] = 6f;
        z[NORTH] = 3f;
        z[OUTLET] = -5f;
        var result = new ErosionState(lattice, z, land, driver, driver, 0.0);
        result.epochOriginX = 28;
        for (int i = 0; i < lattice.size; i++) if (land[i] == 0 && i != OUTLET) result.makeWall(i);
        result.supply = new SparseColumn(lattice.size, 0f);
        result.seaFill = new SparseColumn(lattice.size, 0f);
        result.alluvium = new float[lattice.size];
        result.alluvium[EAST] = 1f;
        return result;
    }

    /** The x=32 interface directs the donor east before it rejoins the northern outlet. */
    private static final class Channel implements Source {
        @Override public Coverage coverage(Bounds bounds) {
            long sea = (long) Math.max(0, bounds.x1() - Math.max(36, bounds.x0())) * (bounds.z1() - bounds.z0());
            return new Coverage(bounds.area() - sea, sea, 0, 0);
        }

        @Override public boolean needsRefinement(Bounds bounds, int spacing, Coverage coverage) { return spacing > 4; }

        @Override public Site exactSample(int x, int z) {
            if (x >= 36) return new Site(x, z, new Sample(0f, 0.0), Kind.SEA, Round6Contracts.Terminal.SEA, OUTLET);
            return new Site(x, z, new Sample(36 - x, 1.0), Kind.OWNED, Round6Contracts.Terminal.NONE, -1);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            int direction = Integer.compare(to.bounds().x0(), from.bounds().x0());
            int x = direction > 0 ? from.bounds().x1() - 1 : from.bounds().x0();
            return new Crossing(x, 2, x + direction, 2, 0f, to.site().kind() == Kind.SEA);
        }
    }
}
