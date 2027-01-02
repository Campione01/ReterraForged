package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;

@NativeEvolutionFixture
class HydrologyMaterialReleaseTest {
    @Test
    void cancellationAtNetworkOrBeltReturnsAllMaterialBeforePublication() {
        for (String stage : new String[]{"network", "belt planing"}) {
            var owner = new Owner(stage);
            assertSame(owner.cancel, assertThrows(CancellationException.class, () -> HydrologySolver.solveForPublication(input(owner))));
            assertEquals(0, owner.cancel.getSuppressed().length);
            owner.assertEmpty();
        }
    }

    @Test
    void failedStackRetirementKeepsTheCancellationAndDrainsTheProjection() {
        var owner = new Owner("network");
        owner.stackFailure = new IllegalStateException("stack retirement");
        assertSame(owner.cancel, assertThrows(CancellationException.class, () -> HydrologySolver.solveForPublication(input(owner))));
        assertArrayEquals(new Throwable[]{owner.stackFailure}, owner.cancel.getSuppressed());
        owner.assertEmpty();
    }

    @Test
    void aSuccessfulMaterialHandoffLeavesTheFinalReleaseToTheCaller() {
        var owner = new Owner("");
        var solved = HydrologySolver.solveForPreparation(input(owner)).solve;
        owner.assertLive(true);
        solved.releaseMaterial();
        owner.assertEmpty();
    }

    @Test
    void theNetworkIsAdmittedWithoutTheTopologyColumnsThatWentAfterTheLastCommit() {
        var owner = new Owner("");
        var input = input(owner);
        HydrologySolver.solveForPreparation(input).solve.releaseMaterial();
        assertEquals(4L * 69 * 9, owner.networkColumns, "only the basin labels stay");
        assertEquals((4L + 2) * 69 * 9, owner.loopColumns - owner.networkColumns, "the ranks and the link history go");
        assertSame(input.nodeKind, owner.mouthKindsAtNetwork, "the mouth survey borrows the input kinds");
        // Beside what the state and the topology reach there are the pages of the stack and the empty set of the cut nodes.
        assertEquals(owner.heldAtNetwork + owner.stackAtNetwork + Long.BYTES, owner.admittedAtNetwork);
    }

    private static final class Owner implements SolveControl, ErosionSolver.MaterialLease, StagedAdmission {
        final CancellationException cancel;
        IllegalStateException stackFailure;
        boolean cancelling;
        long stack, material;
        ErosionState state;
        EpochDrainage topology;
        float[] inputBase;
        byte[] mouthKindsAtNetwork;
        long resumed, loopColumns, networkColumns, heldAtNetwork, stackAtNetwork, admittedAtNetwork;

        Owner(String stage) { cancel = new CancellationException(stage); }
        @Override public boolean cancelled() { return false; }
        @Override public void progress(String stage, double fraction) {
            if (fraction == 0 && stage.equals(cancel.getMessage())) {
                assertLive(false);
                cancelling = true;
                throw cancel;
            }
            if (fraction == 0 && stage.equals("erosion")) {
                loopColumns = topologyColumns();
                assertNull(state.baseSlope, "the first alluvium is laid");
            }
            if (fraction == 0 && stage.equals("network")) {
                networkColumns = topologyColumns();
                var routing = (FlowRouting) HeldArrays.field(topology, "flow");
                // The input owns the mouth kinds. The separate copy for the cut still counts through epochKinds.
                mouthKindsAtNetwork = state.mouthKinds;
                // ChannelStarts.base borrows the heights already charged to SolverColumns.INPUT.
                heldAtNetwork = new HeldArrays(inputBase, mouthKindsAtNetwork, state.z, state.flags, state.kRock, state.rain,
                    routing.receiver, routing.area, routing.stack, routing.direction).from(state, topology).bytes();
                stackAtNetwork = stack;
                admittedAtNetwork = resumed;
            }
        }
        @Override public void admitStage(long total, long resident, long live, Allocation allocation, long increment, IndexCost index) {
            if (allocation == Allocation.RESUME) resumed = live;
        }
        // The node columns of the topology that no longer belong to the flow, each array once.
        long topologyColumns() {
            var columns = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
            long bytes = 0;
            try {
                for (var field : EpochDrainage.class.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.getName().equals("level")) continue;
                    field.setAccessible(true);
                    var column = field.get(topology);
                    if (column instanceof int[] ints && ints.length == state.lattice.size && columns.add(ints)) bytes += 4L * ints.length;
                    if (column instanceof short[] history && history.length == state.lattice.size) bytes += 2L * history.length;
                    if (column instanceof float[] floats && floats.length == state.lattice.size && columns.add(floats)) bytes += 4L * floats.length;
                }
            } catch (IllegalAccessException failure) {
                throw new AssertionError(failure);
            }
            return bytes;
        }
        @Override public FlowRouting.Lease stackLease() {
            return new FlowRouting.Lease() {
                @Override public void allocated(long bytes) { stack += bytes; }
                @Override public void retire(long bytes) {
                    stack -= bytes;
                    assertTrue(stack >= 0);
                    if (cancelling && stackFailure != null) throw stackFailure;
                }
            };
        }
        @Override public int donorBound(int nodes) { return 1; }
        @Override public void allocated(long bytes) { material += bytes; }
        @Override public void retire(long bytes) {
            material -= bytes;
            assertTrue(material >= 0);
        }
        // A publication has no use for the sediment receipt once the last epoch is committed.
        void assertLive(boolean receipt) {
            assertTrue(stack > 0);
            assertEquals(AdaptiveMaterialRouting.projectionBytes(69 * 9, 1) + (receipt ? AdaptiveMaterialRouting.sedimentBytes(1) : 0L), material);
        }
        void assertEmpty() {
            assertEquals(0, stack);
            assertEquals(0, material);
        }
    }

    // One owned interface on the eastward slope projects onto the coarse lattice at x=32.
    private static HydrologyInput input(Owner owner) {
        var strip = new Source() {
            @Override public Coverage coverage(Bounds box) {
                long sea = (long) Math.max(0, box.x1() - Math.max(64, box.x0())) * (box.z1() - box.z0());
                return new Coverage(box.area() - sea, sea, 0, 0);
            }
            @Override public boolean needsRefinement(Bounds box, int spacing, Coverage coverage) { return spacing > 4; }
            @Override public Site exactSample(int x, int z) {
                if (x >= 64) return new Site(x, z, new Sample(0, 0), Kind.SEA, Round6Contracts.Terminal.SEA, 1);
                return new Site(x, z, new Sample(64 - x, 1), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
            }
            @Override public Crossing crossing(Leaf from, Leaf to) {
                int x = to.bounds().x0();
                return x < from.bounds().x0() ? null : new Crossing(x - 1, 4, x, 4, 0, true);
            }
        };
        var domain = new Domain(new Bounds(0, 4, 68, 8), new Profile(128, 32, 4), strip, 128, owner);
        var adaptive = new AdaptiveEpochInput("lease", domain, (state, topology) -> {
            owner.state = state;
            owner.topology = (EpochDrainage) topology;
            return leaf -> leaf.site().base();
        }, null, 16);
        var parameters = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15").set("beltPlaneMax", "1")
            .set("strength", "0").set("diffusion", "0").set("sediment", "false").set("alluviumMax", "0")
            .set("captureBudget", "0").set("hillslopeRhoMax", "0").build();
        float[] base = new float[69 * 9], driver = new float[base.length];
        owner.inputBase = base;
        byte[] kind = new byte[base.length], owned = new byte[base.length];
        Arrays.fill(driver, 1f);
        for (int z = 1; z < 8; z++) {
            for (int x = 1; x < 68; x++) {
                int node = z * 69 + x;
                base[node] = 69 - x;
                kind[node] = HydrologyInput.LAND;
                owned[node] = 1;
            }
        }
        return new HydrologyInput(0, 0, 1, 69, 9, 0, base, kind, owned, driver, driver, parameters,
            new ChannelNetwork.Parameters(), new ReadParameters(), owner).withAdaptiveEpoch(adaptive);
    }
}
