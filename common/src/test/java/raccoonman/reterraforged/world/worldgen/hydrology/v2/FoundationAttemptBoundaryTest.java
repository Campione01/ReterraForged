package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Package-local solver operations used by the preparation-side witnesses. */
@NativeEvolutionFixture
public class FoundationAttemptBoundaryTest {
    public record Lifted(int top, BlockCompositionAssembly.Reservation debit) {
        public int node() { return debit.node(); }
    }

    public static Lifted lift(int x, int z, int initial, int target) {
        long key = BlockWindow.key(x, z);
        var ground = new JointBlockComposition.Ground() {
            @Override public double at(long point) { return initial; }
            @Override public boolean writeAllowed(long point) { return point == key; }
        };
        var group = new JointBlockComposition.Group(JointBlockComposition.Phase.DEPOSIT, 1,
            List.of(new JointBlockComposition.Lift(key, 4, target)));
        try (var plan = JointBlockComposition.compile(ground, List.of(),
                List.of(new JointBlockComposition.Allowance(4, 4)), List.of(group),
                candidate -> assertEquals(target, candidate.at(key, ground)), SolveControl.NONE)) {
            var debit = plan.debits().getFirst();
            assertEquals(target - initial, debit.spent());
            return new Lifted((int) plan.at(key, ground), new BlockCompositionAssembly.Reservation(
                Math.toIntExact(debit.allowance()), 4, debit.spent(), debit.returned()));
        }
    }

    public static void requireRegisteredOutlets() {
        var station = new int[9];
        var bed = new int[9];
        var kind = new ActiveBankFrontier.Contact[9];
        Arrays.fill(station, -1);
        Arrays.fill(bed, 94);
        Arrays.fill(kind, ActiveBankFrontier.Contact.DRY);
        station[4] = 0;
        kind[4] = ActiveBankFrontier.Contact.ACTIVE;
        bed[4] = bed[5] = 90;
        for (var contact : List.of(ActiveBankFrontier.Contact.LAKE, ActiveBankFrontier.Contact.SEA)) {
            kind[5] = contact;
            var geometry = new ActiveBankFrontier.Geometry(new BlockWindow(0, 0, 3, 3), station, bed, kind, 1);
            assertArrayEquals(new int[]{94}, ActiveBankFrontier.banks(geometry, (a, b) -> a == 4 && b == 5));
            assertThrows(IllegalStateException.class, () -> ActiveBankFrontier.banks(geometry, (a, b) -> false));
        }
    }

    public static HydrologyInput ordinary(HydrologyInput input) { return input.withoutQ4Placement(); }

    public static void verifyPacked(ErosionState state, StoredForm packed, Q4PlacementGate.Admission site,
                                    Q4PlacementGate verifier, Q4PlacementGate.FilteredBaseFactory view,
                                    SolveControl control) {
        var input = state.q4Placement;
        assertNotNull(input);
        var owner = (Q4LakePlacement.WorkspaceGrant) input.gate();
        owner.receipts(Q4LakePlacement.actualEpochReceiptsBytes(1, 1, site.bytes()));
        // Only the final local certification fixture has its own datum and columns.
        // Leave the epoch gate, receipt owner and the solver's retry lease intact.
        var fixture = new HydrologyInput.Q4Placement(verifier, null, view, 0, input.releaseForRetry());
        try (var reader = FluvialReader.open(packed, BlockCompositionAssembly.Lease.none())) {
            Q4LakePlacement.verifyFinal(fixture, List.of(site), reader, control);
        }
    }

    public static boolean hasGate(ErosionState state) { return state.q4Placement != null; }

    // PUBLICATION already retires the stack before composing facts. Exercise
    // the nonempty discard on MATERIAL, at the same solver catch boundary.
    @Test void packedRefusalDiscardsTheLiveStackBeforeReleasingTheAttempt() {
        class Owner implements SolveControl, ErosionSolver.MaterialLease {
            long stack;
            int releases;
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
            @Override public FlowRouting.Lease stackLease() {
                return new FlowRouting.Lease() {
                    @Override public void allocated(long bytes) { stack += bytes; }
                    @Override public void retire(long bytes) { stack -= bytes; assertTrue(stack >= 0); }
                };
            }
        }
        var owner = new Owner();
        class Reject implements Q4PlacementGate, Round6Contracts.Quantizer {
            @Override public Round6Contracts.Quantizer quantizer() { return this; }
            @Override public int solidTopY(double y) { return (int) Math.floor(y); }
            @Override public int waterTopY(double y) { return (int) Math.floor(y); }
            @Override public float dryHeadGround(double water) { return (float) (water + 1); }
            @Override public Result verify(TerraceDrainage.BlockBase base, Trial trial, SolveControl control) {
                throw new AssertionError("no lake trial");
            }
            @Override public void verifyFinalNative(FilteredBase placed, Admission admission, SolveControl control) {
                assertTrue(owner.stack > 0);
                throw new PackedRefusal("live stack");
            }
        }
        var source = ProposalRenewalTest.adaptive((total, resident, material, kind, increment, index) -> {},
            (state, flow) -> {});
        var input = ProposalRenewalTest.input(owner).withAdaptiveEpoch(source).withQ4Placement(new Reject(),
            (reader, trial, control) -> Q4CertificateTest.view(true, null), 0, () -> {
                assertEquals(0, owner.stack);
                owner.releases++;
            });
        var output = HydrologySolver.solveForPreparation(input);
        try {
            assertEquals(1, owner.releases);
            assertTrue(owner.stack > 0);
            assertEquals("live stack", output.result.statistics.get("q4PackedFallback"));
        } finally {
            output.solve.releaseMaterial();
        }
        assertEquals(0, owner.stack);
    }
}
